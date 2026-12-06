package com.timot.coroscoach.work

import com.timot.coroscoach.agent.AgentRunner
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.runCatchingCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Tour du coach lancé par une tâche de fond (check-in, débrief), marqué « confié au coach » avant l'appel à l'IA.
 * Une tâche arrêtée en cours de route (limite de 10 min, veille, réseau perdu) remet l'élément à traiter ;
 * un processus tué le laisse orphelin, repris au nouvel essai.
 */
internal object BackgroundTurn {
    /** Au-delà, l'analyse n'est plus relancée : chaque tâche arrêtée a déjà coûté un appel à l'IA. */
    const val MAX_ATTEMPTS = 3

    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    /**
     * Statut « confié au coach » sans tour en cours dans ce processus ni réponse visible : tour interrompu, à refaire.
     * Une discussion supprimée par l'athlète n'est pas relancée.
     */
    suspend fun orphaned(runner: AgentRunner, db: CoachDatabase, key: String, conversationId: Long?): Boolean {
        if (key in inFlight) return false
        if (conversationId == null) return true
        if (conversationId in runner.running.value || db.conversations().get(conversationId) == null) return false
        return runner.visibleReply(conversationId) == null
    }

    /**
     * Exécute [block] si aucun tour n'est déjà en cours pour [key] (sinon null). Tâche arrêtée : [release] remet
     * l'élément à traiter, même pendant l'annulation, puis l'arrêt suit son cours.
     */
    suspend fun <T> run(key: String, release: suspend () -> Unit, block: suspend () -> T): T? {
        if (!inFlight.add(key)) return null
        try {
            return block()
        } catch (e: CancellationException) {
            withContext(NonCancellable) { runCatchingCancellable { release() } }
            throw e
        } finally {
            inFlight.remove(key)
        }
    }
}
