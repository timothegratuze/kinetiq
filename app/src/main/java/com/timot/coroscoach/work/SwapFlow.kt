package com.timot.coroscoach.work

import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.AgentMode
import com.timot.coroscoach.agent.CorosTools
import com.timot.coroscoach.agent.PlanGuard
import com.timot.coroscoach.agent.PlanRules
import com.timot.coroscoach.agent.SwapPlanner
import com.timot.coroscoach.data.db.ActionStatus
import com.timot.coroscoach.data.db.MessageEntity
import com.timot.coroscoach.data.db.PendingActionEntity
import com.timot.coroscoach.data.db.Role
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Échange de deux jours demandé depuis Plan : deux nouvelles séances vérifiées par le correcteur, en une carte groupée
 * dans une discussion « Échange du … » ; les anciennes sont à supprimer dans COROS. Une règle bloquante annule tout.
 * Menée à bout même si l'onglet Plan est quitté entre-temps : la carte n'a jamais une seule des deux séances. Redemandé,
 * le même échange rouvre sa carte, sauf si tout a été refusé : deux cartes validées créeraient les séances en double
 * dans COROS, y compris quand une seule des deux est partie.
 */
object SwapFlow {
    sealed interface Result {
        data class Proposed(val conversationId: Long) : Result
        data class Refused(val reasons: List<String>) : Result
    }

    private val DAY = DateTimeFormatter.ofPattern("EEE d/MM", Locale.FRENCH)
    private val writing = Mutex()

    suspend fun propose(container: AppContainer, coros: CorosTools, a: SwapPlanner.Session, b: SwapPlanner.Session, today: LocalDate = container.today()): Result =
        withContext(NonCancellable) {
            writing.withLock { known(container, a, b)?.let { Result.Proposed(it) } ?: write(container, coros, a, b, today) }
        }

    private fun callId(session: SwapPlanner.Session) = "swap-${session.row.isoDate}"

    /** Discussion du même échange : à valider, en échec à relancer, ou déjà envoyé (anciennes séances à supprimer). */
    private suspend fun known(container: AppContainer, a: SwapPlanner.Session, b: SwapPlanner.Session): Long? {
        val wanted = setOf(a, b).map { callId(it) to it.row.idInPlan?.toString() }.toSet()
        return container.db.actions().swaps().groupBy { it.conversationId }.entries.firstOrNull { (_, cards) ->
            cards.any { it.status != ActionStatus.REJECTED } && cards.map { it.toolCallId to it.replacesIdInPlan }.toSet() == wanted
        }?.key
    }

    private suspend fun write(container: AppContainer, coros: CorosTools, a: SwapPlanner.Session, b: SwapPlanner.Session, today: LocalDate): Result {
        val db = container.db
        val dayA = LocalDate.parse(a.row.isoDate).format(DAY)
        val dayB = LocalDate.parse(b.row.isoDate).format(DAY)
        val conversationId = container.runner.newConversation(
            AgentMode.CHAT,
            trigger = "[Plan] Échange de « ${a.row.title} » ($dayA) et « ${b.row.title} » ($dayB), proposé par l'app.",
            title = "Échange du $dayA et du $dayB",
        )
        val guard = PlanGuard(db, coros, today)
        val batch = System.currentTimeMillis()
        for ((source, args) in SwapPlanner.swap(a, b)) {
            val replaces = source.row.idInPlan?.toString()
            val violations = guard.review(conversationId, source.tool, args, replaces)
            val blocking = violations.filter { it.level == PlanRules.Level.HARD }
            if (blocking.isNotEmpty()) {
                db.conversations().delete(conversationId)
                return Result.Refused(blocking.map { it.text })
            }
            val target = if (source === a) dayB else dayA
            db.actions().insert(
                PendingActionEntity(
                    conversationId = conversationId,
                    toolCallId = callId(source),
                    toolName = source.tool,
                    argumentsJson = args.toString(),
                    title = "${target.replaceFirstChar(Char::uppercase)} : ${source.row.title}",
                    before = "${source.row.title} le ${LocalDate.parse(source.row.isoDate).format(DAY)}",
                    after = "La même séance le $target",
                    reason = "Échange de jours demandé depuis Plan.",
                    warnings = violations.map { it.text }.joinToString("\n").ifEmpty { null },
                    batchId = batch,
                    replacesIdInPlan = replaces,
                    replacesLabel = "« ${source.row.title} » du ${LocalDate.parse(source.row.isoDate).format(DAY)}" + (replaces?.let { " (idInPlan $it)" } ?: ""),
                ),
            )
        }
        db.messages().insert(
            MessageEntity(
                conversationId = conversationId,
                role = Role.EVENT,
                content = "Échange proposé par l'app, sans IA : valide la carte, puis supprime les deux anciennes séances dans l'app COROS. " +
                    "Si une des deux échoue, supprime aussi celle qui a été créée.",
            ),
        )
        return Result.Proposed(conversationId)
    }
}
