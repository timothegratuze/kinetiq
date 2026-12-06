package com.timot.coroscoach.work

import android.content.Context
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.DateWindow
import com.timot.coroscoach.agent.SnapshotSection
import com.timot.coroscoach.data.db.AgendaConflictEntity
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.widget.WidgetUpdater
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit

/**
 * Tâche unique du soir (22 h par défaut), pour un seul réveil du téléphone : séances du jour (RPE), courses du
 * calendrier COROS, briefing à J-2 et bilan de fin de bloc après la course, séance clé non faite, agenda et météo du
 * lendemain (une seule notification « Demain »), widget,
 * recalage des horaires. Une seule lecture du calendrier COROS pour tout ce qui en a besoin.
 */
object EveningFlow {
    /** Jour couvert par la tâche du soir ; [finished] : ses séances non faites peuvent être signalées. */
    data class Day(val date: LocalDate, val finished: Boolean)

    /** Avant cette heure, la tâche du soir tourne en retard (mode avion la nuit, Doze) : elle couvre la veille. */
    private const val LATE_UNTIL_HOUR = 12

    /** Marge avant l'heure réglée : un déclenchement un peu en avance compte comme le passage du soir. */
    private const val EARLY_MINUTES = 30L

    /**
     * Avant midi : passage retardé, la veille, terminée. L'après-midi : le jour même, terminé à partir de l'heure réglée
     * ([scheduledHour], 30 min de marge) ; un lancement plus tôt ne signale aucune séance non faite.
     */
    fun day(now: LocalDateTime, scheduledHour: Int): Day =
        if (now.hour < LATE_UNTIL_HOUR) Day(now.toLocalDate().minusDays(1), finished = true)
        else Day(now.toLocalDate(), finished = !now.toLocalTime().isBefore(LocalTime.of(scheduledHour, 0).minusMinutes(EARLY_MINUTES)))

    /** [beforeLlm] : appelé juste avant un briefing de course (appel long à l'IA), pour passer la tâche en premier plan. */
    suspend fun run(context: Context, container: AppContainer, beforeLlm: suspend () -> Unit = {}): String {
        val settings = container.settings.current()
        val day = day(container.now(), settings.debriefHour)
        runCatchingCancellable { WorkScheduler.realign(context, settings) }
        val parts = mutableListOf<String>()
        if (settings.debriefEnabled) {
            parts += runCatchingCancellable { DebriefFlow.scan(context, container) }
                .fold({ "$it séance(s) notifiée(s)" }, { "détection des séances en échec (${it.message})" })
        }
        if (settings.eveningEnabled) {
            // Un seul appel sur 90 jours : courses lointaines repérées ; agenda, météo et widget n'en lisent que le début.
            // Passage retardé après minuit : il commence au jour couvert (la veille), pour ses séances prévues.
            val lag = ChronoUnit.DAYS.between(day.date, container.today()).toInt().coerceAtLeast(0)
            val schedule = container.snapshot.fetch(SnapshotSection.SCHEDULE, DateWindow(-lag, RaceFlow.DETECT_DAYS))
            if (settings.racePrepEnabled) {
                parts += "${RaceFlow.syncFromCoros(container, schedule)} course(s) ajoutée(s) depuis COROS"
                val failed = RaceFlow.briefDueRaces(context, container, beforeLlm)
                if (failed > 0) parts += "$failed briefing(s) en échec, nouvel essai au prochain passage"
                val (reviewed, reviewFailed) = RaceFlow.reviewDueBlocks(context, container, beforeLlm)
                if (reviewed > 0) parts += "$reviewed bilan(s) de bloc envoyé(s)"
                if (reviewFailed > 0) parts += "$reviewFailed bilan(s) de bloc en échec, nouvel essai au prochain passage"
                runCatchingCancellable { RaceHeatFlow.fill(container, day.date) }
                    .onSuccess { if (it > 0) parts += "chaleur évaluée pour $it course(s)" }
            }
            parts += tomorrow(context, container, schedule, day)
            // Dimanche : brief de la semaine pas envoyé, il part tel quel (Argon, en premier plan).
            if (settings.planningEnabled) {
                runCatchingCancellable { SundayFlow.sendIfPending(context, container, day.date, beforeLlm) }
                    .onSuccess { it?.let(parts::add) }
                    .onFailure { parts += "brief de la semaine : échec (${it.message})" }
            }
            schedule?.let { runCatchingCancellable { WidgetUpdater.updateSchedule(container, it) } }
        }
        runCatchingCancellable { WidgetUpdater.redraw(context) }
        return parts.joinToString(" · ").ifBlank { "rien à faire" }
    }

    /**
     * Séance clé non faite du jour couvert, agenda et météo de son lendemain réunis en une notification ; chaque alerte
     * n'est signalée qu'une fois.
     */
    internal suspend fun tomorrow(context: Context, container: AppContainer, schedule: String?, day: Day): String {
        val settings = container.settings.current()
        // Agenda : lu le dimanche pour le brief de la semaine, plus d'alerte le soir.
        val conflicts = emptyList<com.timot.coroscoach.agent.AgendaConflict>()
        val weather = if (settings.keyWeatherEnabled) runCatchingCancellable { KeyWeatherFlow.check(context, container, schedule, day.date) } else Result.success(emptyList())
        val warnings = weather.getOrDefault(emptyList())
        val checkMissed = settings.missedEnabled && day.finished
        val missed = if (checkMissed) runCatchingCancellable { MissedFlow.check(container, schedule, day.date) } else Result.success(emptyList())
        val taper = if (settings.racePrepEnabled) runCatchingCancellable { TaperFlow.assess(container, schedule, today = day.date)?.takeIf { TaperFlow.due(it, day.date) } }.getOrNull() else null
        // Séance clé de demain sur des jambes chargées : commutation sans IA, sa propre notification (signalée une fois).
        val legs = runCatchingCancellable { LegSwitchFlow.check(container, day.date.plusDays(1), schedule, today = day.date) }
        (legs.getOrNull() as? LegSwitchFlow.Result.Proposed)?.let { Notifier.showLegSwitch(context, it) }
        val known = container.db.agenda().keys().toSet()
        // Seuls les nouveaux événements : ce qui a déjà été signalé (et vu) ne revient pas dans la notification suivante.
        val freshConflicts = conflicts.filter { !it.seenIn(known) }
        val freshWarnings = warnings.filter { it.key !in known }
        val freshMissed = missed.getOrDefault(emptyList()).filter { it.key !in known }
        // Affûtage hors repère : signalé une fois par course (gardé jusqu'à la course).
        val freshTaper = taper?.takeIf { it.key !in known }
        if (freshConflicts.isNotEmpty() || freshWarnings.isNotEmpty() || freshMissed.isNotEmpty() || freshTaper != null) {
            Notifier.showTomorrow(context, freshWarnings, freshConflicts, freshMissed, freshTaper, container.today())
            container.db.agenda().upsert(
                freshConflicts.map { AgendaConflictEntity(it.eventKey, it.date.toString()) } +
                    freshWarnings.map { AgendaConflictEntity(it.key, it.planned.date.toString()) } +
                    freshMissed.map { AgendaConflictEntity(it.key, it.date.toString()) } +
                    listOfNotNull(freshTaper?.let { AgendaConflictEntity(it.key, it.raceDate.toString()) }),
            )
        }
        return buildList {
            if (settings.keyWeatherEnabled) add(weather.fold({ "météo : ${it.size} séance(s) clé(s) gênée(s) demain" }, { "météo indisponible (${it.message})" }))
            if (checkMissed) add(missed.fold({ "${it.size} séance(s) clé(s) non faite(s)" }, { "séance non faite : vérification en échec (${it.message})" }))
            else if (settings.missedEnabled) add("séance non faite : vérifiée à partir de ${settings.debriefHour} h")
            taper?.let { add("affûtage hors repère : ${it.race.name}") }
            legs.fold({ r ->
                when (r) {
                    is LegSwitchFlow.Result.Proposed -> add("jambes chargées : ${r.kind.name.lowercase()} proposé pour « ${r.session} »")
                    is LegSwitchFlow.Result.Refused -> add("jambes chargées : aucune commutation possible (${r.reasons.firstOrNull()})")
                    else -> Unit
                }
            }, { add("jambes chargées : vérification en échec (${it.message})") })
        }.joinToString(" · ")
    }
}
