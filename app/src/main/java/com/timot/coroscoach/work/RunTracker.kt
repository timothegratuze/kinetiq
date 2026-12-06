package com.timot.coroscoach.work

import android.content.Context
import androidx.work.ListenableWorker
import com.timot.coroscoach.CoachApp
import com.timot.coroscoach.data.TechLog
import com.timot.coroscoach.data.db.RunLogEntity
import com.timot.coroscoach.data.runCatchingCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** Enregistre l'issue d'une tâche de fond dans le journal technique (Réglages → Outils). */
class RunTracker(private val context: Context, private val task: String) {
    private val startedAt = System.currentTimeMillis()

    suspend fun ok(detail: String? = null): ListenableWorker.Result {
        record("ok", detail)
        return ListenableWorker.Result.success()
    }

    suspend fun skipped(reason: String): ListenableWorker.Result {
        record("ignoré", reason)
        return ListenableWorker.Result.success()
    }

    suspend fun failed(reason: String): ListenableWorker.Result {
        record("échec", reason)
        return ListenableWorker.Result.failure()
    }

    /**
     * Erreur : nouvel essai tant que [attempt] < [maxAttempts], sinon échec définitif. Tâche arrêtée en cours de route
     * (annulation) : notée, puis l'arrêt suit son cours (WorkManager la relance lui-même).
     */
    suspend fun error(e: Throwable, attempt: Int, maxAttempts: Int = 2): ListenableWorker.Result {
        if (e is CancellationException && !currentCoroutineContext().isActive) {
            withContext(NonCancellable) { record("interrompue", "tâche arrêtée avant la fin (durée maximale, veille ou réseau)") }
            throw e
        }
        val retry = attempt < maxAttempts
        record(if (retry) "erreur (nouvel essai)" else "échec", TechLog.describe(e))
        return if (retry) ListenableWorker.Result.retry() else ListenableWorker.Result.failure()
    }

    private suspend fun record(status: String, detail: String?) {
        runCatchingCancellable {
            val db = (context.applicationContext as CoachApp).container.db
            db.runLog().insert(
                RunLogEntity(task = task, status = status, detail = detail?.let(TechLog::redact)?.take(500), durationMs = System.currentTimeMillis() - startedAt),
            )
            db.runLog().prune(KEEP)
        }
    }

    private companion object {
        const val KEEP = 300
    }
}
