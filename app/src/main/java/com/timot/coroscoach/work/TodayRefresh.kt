package com.timot.coroscoach.work

import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.ReadinessParser
import com.timot.coroscoach.agent.SnapshotSection
import com.timot.coroscoach.data.SyncMemo
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.mcp.CorosUnavailableException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.util.Locale

/**
 * Relecture à la demande des valeurs COROS qui bougent dans la journée : récupération (baisse après une séance,
 * remonte ensuite), charge du jour et ratio, et en option forme et prédictions de course. Sans IA, 2 ou 3 appels.
 */
object TodayRefresh {
    /** COROS en panne : pas de nouvel essai automatique à l'ouverture de l'accueil avant ce délai. */
    private const val RETRY_MS = 15 * 60_000L

    private val mutex = Mutex()

    @Volatile
    private var lastAttempt = 0L

    data class Outcome(val recovery: Int?, val loadRatio: Double?)

    /** [fitness] : relit aussi forme et prédictions de course (1 appel de plus). */
    suspend fun run(container: AppContainer, fitness: Boolean = true): Outcome = mutex.withLock {
        lastAttempt = System.currentTimeMillis()
        val wanted = listOfNotNull(SnapshotSection.RECOVERY, SnapshotSection.LOAD, SnapshotSection.FITNESS.takeIf { fitness })
        val results = coroutineScope {
            wanted.map { section -> async { section to runCatchingCancellable { container.snapshot.fetch(section) } } }.awaitAll()
        }
        val sections = results.mapNotNull { (section, result) -> result.getOrNull()?.let { section to it } }.toMap()
        if (sections.isEmpty()) {
            val cause = results.firstNotNullOfOrNull { it.second.exceptionOrNull() }
            throw CorosUnavailableException(cause?.let { it.message ?: it.javaClass.simpleName } ?: "aucune donnée")
        }

        val today = container.today().toString()
        val before = container.db.metrics().get(today)
        container.dashboardSync.store(sections)
        if (SnapshotSection.FITNESS in sections) container.syncMemo.mark(SyncMemo.Kind.FITNESS)
        val after = container.db.metrics().get(today)
        val recovery = sections[SnapshotSection.RECOVERY]?.let(ReadinessParser::recovery)
        val previous = recovery?.let { container.readings.save(it)?.percent }
        // Valeurs changées (séance, récupération qui remonte) : le coach relira COROS à sa prochaine réponse.
        if ((recovery != null && recovery != previous) || after?.shortLoad != before?.shortLoad || after?.loadRatio != before?.loadRatio) {
            container.snapshot.invalidate()
        }
        Outcome(recovery, after?.loadRatio)
    }

    /** Ouverture de l'accueil : relit récup et charge si la dernière lecture date de plus de 3 h. */
    suspend fun ifStale(container: AppContainer) {
        if (!container.readings.stale() || System.currentTimeMillis() - lastAttempt < RETRY_MS) return
        // Keystore indisponible : pas de relecture cette fois, sans erreur affichée.
        if (!runCatchingCancellable { container.corosAuth.hasSession() }.getOrDefault(false)) return
        runCatchingCancellable { run(container, fitness = !container.syncMemo.fresh(SyncMemo.Kind.FITNESS)) }
    }

    /** « Récup 62 %, charge 1,05. » pour le message du bouton. */
    fun describe(outcome: Outcome): String? = listOfNotNull(
        outcome.recovery?.let { "Récup $it %" },
        outcome.loadRatio?.let { "charge " + String.format(Locale.FRENCH, "%.2f", it) },
    ).takeIf { it.isNotEmpty() }?.joinToString(", ", postfix = ".")?.replaceFirstChar { it.uppercase() }
}
