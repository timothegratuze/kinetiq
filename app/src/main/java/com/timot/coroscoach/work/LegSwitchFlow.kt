package com.timot.coroscoach.work

import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.AgentMode
import com.timot.coroscoach.agent.DateWindow
import com.timot.coroscoach.agent.FrameFlow
import com.timot.coroscoach.agent.LegSwitch
import com.timot.coroscoach.agent.PlanGuard
import com.timot.coroscoach.agent.PlanRules
import com.timot.coroscoach.agent.ScheduleParser
import com.timot.coroscoach.agent.SnapshotSection
import com.timot.coroscoach.agent.SwapPlanner
import com.timot.coroscoach.agent.Wellbeing
import com.timot.coroscoach.data.db.AgendaConflictEntity
import com.timot.coroscoach.data.db.Feeling
import com.timot.coroscoach.data.db.MessageEntity
import com.timot.coroscoach.data.db.PendingActionEntity
import com.timot.coroscoach.data.db.Role
import com.timot.coroscoach.data.runCatchingCancellable
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Commutation du jour sans IA ([LegSwitch]) : séance clé de course sur des jambes chargées par la muscu. Chaque
 * proposition (déplacement, échange, puis footing) passe par le correcteur ; la première sans règle bloquante devient
 * une carte dans une discussion « Jambes chargées… », l'ancienne séance étant à supprimer dans COROS. Une même séance
 * n'est proposée qu'une fois (table des alertes déjà signalées). Jamais un jour de course : la course n'est ni
 * déplacée ni remplacée sans l'athlète.
 */
object LegSwitchFlow {
    sealed interface Result {
        /** Calendrier COROS illisible. */
        data object NoSchedule : Result

        data object NoConflict : Result

        /** Course prévue ce jour-là (non écartée) : aucune commutation. */
        data object RaceDay : Result

        /** Douleur ou ressenti négatif déclaré aujourd'hui : le coach d'abord, aucune commutation automatique. */
        data object Unwell : Result

        data class AlreadyProposed(val key: String) : Result

        /** [actionId] : écriture unique (« Appliquer » possible), null pour un échange (deux écritures). */
        data class Proposed(
            val conversationId: Long,
            val actionId: Long?,
            val kind: LegSwitch.Kind,
            val session: String,
            val text: String,
        ) : Result

        data class Refused(val reasons: List<String>) : Result
    }

    /**
     * Séance clé du [date] face aux jambes. [scheduleText] : calendrier COROS déjà lu (tâche du soir), sinon lu ici.
     * [force] : ignore le dédoublonnage (bouton de test).
     */
    suspend fun check(
        container: AppContainer,
        date: LocalDate,
        scheduleText: String? = null,
        today: LocalDate = container.today(),
        force: Boolean = false,
    ): Result {
        val db = container.db
        if (db.races().on(date.toString()) != null) return Result.RaceDay
        // Douleur ou ressenti négatif au journal du jour : déplacer la séance ne répond pas à ce signal, le check-in
        // le confie au coach (CheckInDecision).
        if (db.wellness().get(today.toString())?.let { it.pain || it.feeling == Feeling.BAD } == true) return Result.Unwell
        val ahead = ChronoUnit.DAYS.between(today, date).toInt().coerceAtLeast(0)
        val text = scheduleText ?: container.snapshot.fetch(SnapshotSection.SCHEDULE, DateWindow(0, ahead + LegSwitch.WINDOW_DAYS.toInt()))
            ?: return Result.NoSchedule
        val plan = ScheduleParser.parse(text)
        // 1. Dédoublonnage, avant toute lecture COROS : chaque séance clé du jour déjà signalée, rien de plus.
        val keys = LegSwitch.keySessions(plan, date).map { LegSwitch.key(date, it.title) }
        if (keys.isEmpty()) return Result.NoConflict
        val known = db.agenda().keys().toSet()
        if (!force && keys.all { it in known }) return Result.AlreadyProposed(keys.first())
        // 2. Muscu du jour relue dans COROS (exercices détaillés), puis fraîcheur et muscu prévue.
        runCatchingCancellable { container.strengthSync.enrich(today.minusDays(7).toString()) }
        val states = Wellbeing.load(db, today, withHabits = false).freshness
        val upcoming = plan.filter { r -> r.isoDate?.let { it >= today.toString() } == true }
        val planned = PlanRules.plannedLegLoads(upcoming)
        val conflict = LegSwitch.conflict(plan, date, states, planned) ?: return Result.NoConflict
        if (!force && conflict.key in known) return Result.AlreadyProposed(conflict.key)
        // 3. Propositions passées au correcteur : la première sans règle bloquante, sinon le footing.
        val sessions = SwapPlanner.known(plan, db.actions().executedWrites())
        val guard = PlanGuard(db, container.corosTools, today)
        val reasons = mutableListOf<String>()
        for (candidate in LegSwitch.candidates(conflict, plan, sessions, states, planned)) {
            when (val r = propose(container, guard, conflict, candidate)) {
                is Result.Proposed -> return r.also { done(container, conflict) }
                is Result.Refused -> reasons += r.reasons
                else -> Unit
            }
        }
        val threshold = runCatchingCancellable { FrameFlow.paces(db, today)?.thresholdSec }.getOrNull()
        val easy = LegSwitch.easyRun(conflict, sessions[conflict.row], threshold)
        val result = if (easy == null) {
            Result.Refused(reasons + "Durée de « ${conflict.row.title} » inconnue : pas de footing de remplacement.")
        } else {
            when (val r = propose(container, guard, conflict, LegSwitch.Candidate(LegSwitch.Kind.EASY, conflict.date, listOf(easy)))) {
                is Result.Refused -> Result.Refused(reasons + r.reasons)
                else -> r
            }
        }
        // Rien de possible : pas de nouvel essai à chaque passage (le conseil du matin sur les jambes reste).
        done(container, conflict)
        return result
    }

    /** Conflit traité (proposé ou sans issue) : il ne revient plus (gardé jusqu'à sa date). */
    private suspend fun done(container: AppContainer, conflict: LegSwitch.Conflict) {
        container.db.agenda().upsert(listOf(AgendaConflictEntity(conflict.key, conflict.date.toString())))
    }

    /** 4-5. Écritures vérifiées et gardées en carte, message de l'app ; discussion effacée si une règle bloque. */
    private suspend fun propose(container: AppContainer, guard: PlanGuard, conflict: LegSwitch.Conflict, candidate: LegSwitch.Candidate): Result {
        val db = container.db
        val day = LegSwitch.dayLabel(conflict.date)
        val text = LegSwitch.describe(conflict, candidate.kind, candidate.target, candidate.partner)
        val conversationId = container.runner.newConversation(
            AgentMode.CHAT,
            trigger = "[Plan] Jambes chargées le $day : $text Proposé par l'app.",
            title = "Jambes chargées : « ${conflict.row.title} »",
        )
        val batch = System.currentTimeMillis()
        val ids = mutableListOf<Long>()
        for (w in candidate.writes) {
            val violations = guard.review(conversationId, w.tool, w.args, w.replaces)
            val blocking = violations.filter { it.level == PlanRules.Level.HARD }
            if (blocking.isNotEmpty()) {
                db.conversations().delete(conversationId)
                return Result.Refused(blocking.map { "${candidate.kind} : ${it.text}" })
            }
            val sourceDay = w.source.isoDate?.let { LegSwitch.dayLabel(LocalDate.parse(it)) } ?: "?"
            ids += db.actions().insert(
                PendingActionEntity(
                    conversationId = conversationId,
                    toolCallId = "legs-${conflict.date}-${candidate.kind.name.lowercase()}-${w.target}",
                    toolName = w.tool,
                    argumentsJson = w.args.toString(),
                    title = "${LegSwitch.dayLabel(w.target).replaceFirstChar(Char::uppercase)} : ${w.title}",
                    before = "${w.source.title} le $sourceDay",
                    after = if (candidate.kind == LegSwitch.Kind.EASY) "${w.title}, en endurance" else "La même séance le ${LegSwitch.dayLabel(w.target)}",
                    reason = "Jambes chargées : ${LegSwitch.reason(conflict)}. Règle de l'app, sans IA.",
                    warnings = violations.joinToString("\n") { it.text }.ifEmpty { null },
                    batchId = batch.takeIf { candidate.writes.size > 1 },
                    replacesIdInPlan = w.replaces,
                    replacesLabel = "« ${w.source.title} » du $sourceDay" + (w.replaces?.let { " (idInPlan $it)" } ?: ""),
                ),
            )
        }
        db.messages().insert(
            MessageEntity(
                conversationId = conversationId,
                role = Role.EVENT,
                content = "Proposé par l'app, sans IA : $text Valide la carte" +
                    (if (ids.size == 1) " ou touche « Appliquer » sur la notification" else "") +
                    ", puis supprime l'ancienne séance dans l'app COROS. Écris au coach si tu préfères autre chose.",
            ),
        )
        return Result.Proposed(conversationId, ids.singleOrNull(), candidate.kind, conflict.row.title, text)
    }
}
