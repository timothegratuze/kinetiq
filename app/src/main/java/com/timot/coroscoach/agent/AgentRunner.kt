package com.timot.coroscoach.agent

import com.timot.coroscoach.data.AutomaticAi
import com.timot.coroscoach.data.TechLog
import com.timot.coroscoach.data.db.ActionStatus
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.ConversationEntity
import com.timot.coroscoach.data.db.Events
import com.timot.coroscoach.data.db.MessageEntity
import com.timot.coroscoach.data.db.PendingActionEntity
import com.timot.coroscoach.data.db.Role
import com.timot.coroscoach.mcp.ArgumentRepair
import com.timot.coroscoach.mcp.ToolOutcome
import com.timot.coroscoach.mcp.UncertainWriteException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.time.LocalDateTime
import java.time.Clock
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Lance les tours d'agent dans le scope applicatif (ils survivent à la navigation),
 * un seul à la fois par conversation, et exécute les propositions validées.
 */
class AgentRunner(
    private val scope: CoroutineScope,
    private val db: CoachDatabase,
    private val agent: CoachAgent,
    /** Écriture réelle dans COROS (non rejouée automatiquement : une écriture n'est pas idempotente). */
    private val writeCoros: suspend (name: String, arguments: JsonObject) -> ToolOutcome,
    /** Après une écriture réussie : l'instantané et le calendrier en cache sont à relire. */
    private val invalidateCache: suspend () -> Unit,
    /** Appelé après une écriture réussie dans COROS (ex. rafraîchir le widget). */
    private val onCorosChanged: () -> Unit = {},
    /** Tours en échec (discussion comprise, pas seulement les tâches de fond), avec la classe de l'erreur. */
    private val log: TechLog? = null,
    private val clock: Clock = Clock.systemDefaultZone(),
) {
    private val _running = MutableStateFlow<Set<Long>>(emptySet())
    val running: StateFlow<Set<Long>> = _running.asStateFlow()
    private val locks = ConcurrentHashMap<Long, Mutex>()

    /** Tours demandés par l'athlète et encore en cours, par discussion. */
    private val turns = ConcurrentHashMap<Long, Job>()
    private val stopped = ConcurrentHashMap.newKeySet<Long>()
    private val _stoppable = MutableStateFlow<Set<Long>>(emptySet())

    /** Discussions dont l'athlète peut arrêter la réponse ([stop]) : pas les tours d'une tâche de fond, qui les relancerait. */
    val stoppable: StateFlow<Set<Long>> = _stoppable.asStateFlow()

    /** Discussions dont un message de l'athlète est en cours d'écriture. */
    private val sending = ConcurrentHashMap.newKeySet<Long>()

    private fun lockFor(conversationId: Long): Mutex = locks.getOrPut(conversationId) { Mutex() }

    /** Les envois pris en main avant la création du runner appartiennent à un processus mort. */
    private val startedAt = System.currentTimeMillis()

    /** [focus] : données de l'écran d'où vient la question, jointes au contexte du coach ; [title] : titre imposé. */
    suspend fun newConversation(
        mode: AgentMode,
        trigger: String? = null,
        hiddenTrigger: Boolean = true,
        title: String? = null,
        focus: String? = null,
    ): Long {
        val now = LocalDateTime.now(clock)
        val defaultTitle = when (mode) {
            AgentMode.CHAT -> "Discussion du " + now.format(DATE)
            AgentMode.CHECKIN -> "Check-in du " + now.format(DATE)
            AgentMode.WEEKLY -> "Bilan hebdo du " + now.format(DATE)
            AgentMode.PLAN -> "Plan d'entraînement"
            AgentMode.DEBRIEF -> "Débrief du " + now.format(DATE)
            AgentMode.RACE -> "Briefing de course"
            AgentMode.MONTHLY -> "Bilan : " + MonthlyReview.periodFor(now.toLocalDate()).title
        }
        val id = db.conversations().insert(ConversationEntity(title = title ?: defaultTitle, kind = mode.kind, focus = focus))
        trigger?.let {
            db.messages().insert(MessageEntity(conversationId = id, role = Role.USER, content = it, hidden = hiddenTrigger))
        }
        return id
    }

    fun send(conversationId: Long, text: String): Job {
        // Noté avant de lancer la coroutine : quitter l'écran juste après l'envoi ne supprime pas la discussion.
        sending.add(conversationId)
        return scope.launch {
            try {
                lockFor(conversationId).withLock {
                    val conversation = db.conversations().get(conversationId)
                    val hasVisibleUser = db.messages().hasVisibleUser(conversationId)
                    if (conversation != null && conversation.kind == AgentMode.CHAT.kind && !hasVisibleUser) {
                        db.conversations().rename(conversationId, text.lineSequence().first().take(48))
                    }
                    db.messages().insert(MessageEntity(conversationId = conversationId, role = Role.USER, content = text))
                }
            } finally {
                sending.remove(conversationId)
            }
            interactive(conversationId)
        }
    }

    /**
     * Discussion quittée sans aucun message (ouverte avec un brouillon puis abandonnée) : supprimée, sauf si un envoi est
     * en cours. Vérifié sous le verrou de la discussion, comme l'écriture du message.
     */
    suspend fun discardIfUnused(conversationId: Long): Boolean {
        if (conversationId in sending || db.messages().exists(conversationId)) return false
        return lockFor(conversationId).withLock {
            if (conversationId in sending || db.messages().exists(conversationId)) return@withLock false
            db.conversations().delete(conversationId)
            true
        }
    }

    fun launch(conversationId: Long, deepBrief: String? = null): Job = scope.launch { interactive(conversationId, deepBrief) }

    /**
     * Arrête la réponse en cours (modèle approfondi compris) : plus aucun appel à l'IA ne part. Les propositions déjà
     * présentées restent à valider, rien n'a été envoyé à COROS. Sans effet sur un tour lancé par une tâche de fond.
     */
    fun stop(conversationId: Long) {
        val turn = turns[conversationId] ?: return
        stopped.add(conversationId)
        turn.cancel()
    }

    /** Tour demandé depuis l'app : arrêtable par l'athlète, l'arrêt est noté dans la discussion. */
    private suspend fun interactive(conversationId: Long, deepBrief: String? = null) {
        val turn = currentCoroutineContext().job
        turns[conversationId] = turn
        stopped.remove(conversationId)
        _stoppable.update { it + conversationId }
        try {
            run(conversationId, deepBrief)
        } catch (e: CancellationException) {
            if (stopped.remove(conversationId)) {
                withContext(NonCancellable) {
                    db.messages().insert(MessageEntity(conversationId = conversationId, role = Role.EVENT, content = Events.STOPPED))
                }
            }
            throw e
        } finally {
            if (turns.remove(conversationId, turn)) _stoppable.update { it - conversationId }
        }
    }

    /**
     * Exécute un tour d'agent complet (suspend jusqu'à la fin). False si le tour a échoué (cause affichée en « Échec : »).
     * [deepBrief] : confié directement au modèle approfondi (semaine du dimanche). [automatic] : lancé par l'app et non
     * par l'athlète, ses jetons comptent dans le plafond du jour.
     */
    suspend fun run(conversationId: Long, deepBrief: String? = null, automatic: Boolean = false): Boolean {
        if (automatic) return withContext(AutomaticAi) { run(conversationId, deepBrief) }
        return lockFor(conversationId).withLock {
            _running.update { it + conversationId }
            try {
                agent.run(conversationId, deepBrief)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                db.messages().insert(
                    MessageEntity(conversationId = conversationId, role = Role.EVENT, content = Events.FAILURE + TechLog.redact(e.message ?: e.javaClass.simpleName)),
                )
                log?.note("Coach", "erreur", "discussion #$conversationId : " + TechLog.describe(e))
                false
            } finally {
                _running.update { it - conversationId }
            }
        }
    }

    /** Dernière réponse visible du coach, ou null (tour échoué ou sans texte). */
    suspend fun visibleReply(conversationId: Long): String? =
        db.messages().lastVisibleReply(conversationId)

    /** Cause du dernier échec affichée dans la discussion, ou null. */
    suspend fun lastError(conversationId: Long): String? =
        db.messages().lastEvent(conversationId, Events.FAILURE, Events.LEGACY_FAILURE)?.let(Events::cause)

    /** Supprime une discussion automatique restée sans réponse ni proposition : pas de fil vide dans la liste. */
    suspend fun discardIfEmpty(conversationId: Long): Boolean {
        if (db.messages().hasVisibleExchange(conversationId) || db.actions().list(conversationId).isNotEmpty()) return false
        db.conversations().delete(conversationId)
        return true
    }

    /**
     * Exécute la proposition dans COROS et confirme localement, sans relancer l'IA : le résultat est noté pour le
     * prochain tour du coach (message [Système]) et affiché dans la discussion.
     */
    fun approve(actionId: Long): Job = scope.launch { execute(actionId) }

    /**
     * Lot validé d'un toucher : [ids] envoyés un par un dans l'ordre, [excluded] refusés. Une issue inconnue arrête
     * l'envoi (COROS a pu changer, l'athlète tranche d'abord) ; les suivants restent à valider. Un refus de COROS
     * n'arrête rien : les séances sont indépendantes.
     */
    fun approveBatch(ids: List<Long>, excluded: Set<Long>): Job = scope.launch {
        excluded.forEach { rejectNow(it) }
        for (id in ids.filterNot { it in excluded }) {
            execute(id)
            if (db.actions().get(id)?.status == ActionStatus.UNKNOWN) break
        }
    }

    fun reject(actionId: Long): Job = scope.launch { rejectNow(actionId) }

    private suspend fun rejectNow(actionId: Long) {
        if (db.actions().claimReject(actionId) == 0) return
        val action = db.actions().get(actionId) ?: return
        db.messages().insert(
            MessageEntity(
                conversationId = action.conversationId,
                role = Role.USER,
                hidden = true,
                content = "[Système] L'athlète a refusé la proposition #${action.id} « ${action.title} ». Rien n'a été modifié dans " +
                    if (action.toolName in LocalTools.NEEDS_APPROVAL) "l'app." else "COROS.",
            ),
        )
    }

    /**
     * Issue inconnue tranchée par l'athlète, qui a regardé dans COROS : [applied] = la modification y est (rien n'est
     * renvoyé), sinon elle est renvoyée.
     */
    fun resolveUnknown(actionId: Long, applied: Boolean): Job = scope.launch {
        if (!applied) {
            if (db.actions().resolveUnknown(actionId, ActionStatus.FAILED) == 1) execute(actionId)
            return@launch
        }
        if (db.actions().resolveUnknown(actionId, ActionStatus.EXECUTED) == 0) return@launch
        val action = db.actions().get(actionId) ?: return@launch
        db.messages().insert(
            MessageEntity(
                conversationId = action.conversationId,
                role = Role.USER,
                hidden = true,
                content = "[Système] L'athlète a constaté dans COROS que la proposition #${action.id} « ${action.title} » a bien été appliquée.",
            ),
        )
        db.messages().insert(MessageEntity(conversationId = action.conversationId, role = Role.EVENT, content = "Constaté dans COROS : « ${action.title} »."))
        invalidateCache()
        onCorosChanged()
    }

    /** Au démarrage : un envoi resté « en cours » (app tuée pendant l'envoi) a pu atteindre COROS, son issue est inconnue. */
    suspend fun recoverInterrupted() {
        db.actions().executingBefore(startedAt).forEach { action ->
            if (db.actions().markUnknown(action.id) == 0) return@forEach
            // Écriture dans l'app (profil, charpente) : rejouable sans risque, un simple échec à réessayer.
            if (action.toolName in LocalTools.NEEDS_APPROVAL) {
                record(action, ActionStatus.FAILED, "app fermée pendant l'application")
            } else {
                record(action, ActionStatus.UNKNOWN, "app fermée pendant l'envoi")
            }
        }
    }

    /**
     * Exécute l'action validée : dans COROS, ou dans l'app pour un outil local à valider ([LocalTools.NEEDS_APPROVAL]).
     * Renvoie l'id de conversation, ou null si rien à faire (déjà prise par un autre tap).
     */
    private suspend fun execute(actionId: Long): Long? {
        // Relue avant d'être prise : app fermée pendant cette lecture, rien n'est parti et la carte reste à valider.
        val seen = db.actions().get(actionId)?.takeIf { it.status == ActionStatus.PENDING || it.status == ActionStatus.FAILED } ?: return null
        val stale = if (seen.toolName in LocalTools.NEEDS_APPROVAL) null else agent.staleReason(seen)
        if (db.actions().claim(actionId) == 0) return null
        val action = db.actions().get(actionId) ?: return null
        val local = action.toolName in LocalTools.NEEDS_APPROVAL
        if (stale != null) {
            recordStale(action, stale)
            return action.conversationId
        }

        val (status, text) = try {
            if (local) {
                // Écriture dans l'app : appliquée ou non, jamais d'issue inconnue ; COROS n'est pas touché.
                val (applied, result) = agent.applyLocal(
                    action.toolName, Json.parseToJsonElement(action.argumentsJson).jsonObject, action.before, action.after,
                )
                (if (applied) ActionStatus.EXECUTED else ActionStatus.FAILED) to result
            } else {
                // Réparation aussi au moment d'exécuter : une proposition créée avant le correctif reste rejouable.
                val outcome = writeCoros(action.toolName, ArgumentRepair.repair(Json.parseToJsonElement(action.argumentsJson).jsonObject))
                (if (outcome.isError) ActionStatus.FAILED else ActionStatus.EXECUTED) to outcome.text
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                if (local) record(action, ActionStatus.FAILED, "application interrompue") else record(action, ActionStatus.UNKNOWN, "envoi interrompu")
            }
            throw e
        } catch (e: UncertainWriteException) {
            // Requête partie sans réponse : COROS a pu l'appliquer, un renvoi pourrait créer un doublon.
            ActionStatus.UNKNOWN to (e.message ?: e.javaClass.simpleName)
        } catch (e: Exception) {
            ActionStatus.FAILED to (e.message ?: e.javaClass.simpleName)
        }
        record(action, status, text)
        // Issue inconnue : COROS a peut-être changé, le cache est relu aussi. Une écriture dans l'app ne change pas COROS.
        if (status != ActionStatus.FAILED && !local) {
            invalidateCache()
            onCorosChanged()
        }
        return action.conversationId
    }

    /** Proposition qui n'est plus valable au moment du tap ([why]) : rien n'est envoyé à COROS. */
    private suspend fun recordStale(action: PendingActionEntity, why: String) {
        db.actions().update(action.copy(status = ActionStatus.FAILED, resultText = "Non envoyée : $why", updatedAt = System.currentTimeMillis()))
        db.messages().insert(
            MessageEntity(
                conversationId = action.conversationId, role = Role.USER, hidden = true,
                content = "[Système] La proposition #${action.id} « ${action.title} » (${action.toolName}), validée après coup, n'a PAS été envoyée à " +
                    "COROS : $why Relis le calendrier et propose une version à jour si elle est encore utile.",
            ),
        )
        db.messages().insert(
            MessageEntity(
                conversationId = action.conversationId, role = Role.EVENT,
                content = Events.FAILURE + "« ${action.title} » non envoyée à COROS. $why Réessaie, ou demande au coach une version à jour.",
            ),
        )
    }

    /** [raw] : réponse ou erreur de COROS, masquée ([TechLog.redact]) avant d'aller en base et au coach. */
    private suspend fun record(action: PendingActionEntity, status: String, raw: String) {
        val text = TechLog.redact(raw)
        db.actions().update(
            action.copy(status = status, resultText = text.take(4_000), updatedAt = System.currentTimeMillis()),
        )
        if (action.toolName in LocalTools.NEEDS_APPROVAL) {
            recordLocal(action, status, text)
            return
        }
        val note = when (status) {
            ActionStatus.EXECUTED ->
                "[Système] L'athlète a validé la proposition #${action.id} « ${action.title} » (${action.toolName}) : exécutée dans COROS. " +
                    "Réponse COROS : ${JsonCompactor.compact(text, 1_500)}. Confirme en une phrase (et signale si la réponse indique un problème)."
            ActionStatus.UNKNOWN ->
                "[Système] La proposition #${action.id} « ${action.title} » (${action.toolName}) est partie vers COROS sans confirmation " +
                    "(${text.take(300)}) : elle a peut-être été appliquée. Ne la repropose pas telle quelle : un renvoi pourrait créer un " +
                    "doublon. Vérifie d'abord dans COROS (outil de lecture) ; l'athlète peut aussi la confirmer ou la renvoyer depuis la carte."
            else ->
                "[Système] La proposition #${action.id} « ${action.title} » (${action.toolName}) a échoué côté COROS : ${text.take(800)}. " +
                    "Explique brièvement et propose une correction si possible."
        }
        db.messages().insert(MessageEntity(conversationId = action.conversationId, role = Role.USER, hidden = true, content = note))
        db.messages().insert(
            MessageEntity(
                conversationId = action.conversationId,
                role = Role.EVENT,
                content = when (status) {
                    ActionStatus.EXECUTED -> "Appliqué dans COROS : « ${action.title} ». Synchronise la montre pour la voir." +
                        (action.replacesLabel?.let { " Supprime l'ancienne séance dans l'app COROS : $it." } ?: "")
                    ActionStatus.UNKNOWN ->
                        "Issue inconnue pour « ${action.title} » : COROS n'a pas confirmé (${text.take(120)}). " +
                            "Regarde dans l'app COROS si la modification y est, puis indique-le sur la carte."
                    else -> Events.FAILURE + "« ${action.title} » refusé par COROS : ${text.take(200)}. Demande au coach de corriger si besoin."
                },
            ),
        )
    }

    /** Suite de [record] pour une écriture dans l'app (profil, charpente) : appliquée ou non, COROS n'est pas concerné. */
    private suspend fun recordLocal(action: PendingActionEntity, status: String, text: String) {
        val applied = status == ActionStatus.EXECUTED
        val note = if (applied) {
            "[Système] L'athlète a validé la proposition #${action.id} « ${action.title} » (${action.toolName}) : appliquée dans l'app. " +
                "Résultat : ${text.take(4_000)}\nConfirme en une phrase, puis reprends là où tu attendais cette validation."
        } else {
            "[Système] La proposition #${action.id} « ${action.title} » (${action.toolName}) n'a pas pu être appliquée dans l'app : " +
                "${text.take(800)}. Explique brièvement et propose une correction si possible."
        }
        db.messages().insert(MessageEntity(conversationId = action.conversationId, role = Role.USER, hidden = true, content = note))
        db.messages().insert(
            MessageEntity(
                conversationId = action.conversationId,
                role = Role.EVENT,
                content = if (applied) "Appliqué : « ${action.title} »." else Events.FAILURE + "« ${action.title} » non appliqué : ${text.take(200)}.",
            ),
        )
    }

    companion object {
        private val DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.FRENCH)
    }
}
