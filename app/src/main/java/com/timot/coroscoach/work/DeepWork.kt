package com.timot.coroscoach.work

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.timot.coroscoach.CoachApp
import com.timot.coroscoach.R
import com.timot.coroscoach.data.TechLog
import com.timot.coroscoach.data.db.Role
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.llm.RoutingLlmProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Service de premier plan pendant une consultation du modèle approfondi (jusqu'à 30 min) : sans lui,
 * Android coupe le réseau de l'app dès qu'on la quitte. S'arrête quand plus aucune consultation n'est en cours.
 */
class DeepKeepAliveWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as CoachApp).container
        // Sans premier plan, Android coupe le réseau de l'app quittée : à savoir si une consultation échoue.
        runCatchingCancellable { setForeground(getForegroundInfo()) }
            .onFailure { container.techLog.note("Premier plan", "échec", "modèle approfondi : " + TechLog.describe(it)) }
        withTimeoutOrNull(RoutingLlmProvider.DEEP_TIMEOUT_MS + 5 * 60_000L) {
            container.deepRuns.first { it.isEmpty() }
        }
        return Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = Notifier.foreground(
        applicationContext,
        Notifier.DEEP_PROGRESS_ID,
        "Le modèle approfondi réfléchit…",
        text = "Jusqu'à 30 min. Tu peux quitter l'app.",
        silent = true,
        ongoing = true,
    )
}

object DeepWork {
    private const val NAME = "deep-keepalive"

    fun start(context: Context) {
        val request = OneTimeWorkRequestBuilder<DeepKeepAliveWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.KEEP, request)
    }

    /** Réponse prête : notification ouvrant la discussion (même emplacement que celle du briefing automatique). */
    suspend fun notifyDone(context: Context, conversationId: Long) {
        val container = (context.applicationContext as CoachApp).container
        val reply = container.db.messages().list(conversationId).lastOrNull { it.role == Role.ASSISTANT && !it.hidden }?.content ?: return
        val title = container.db.conversations().get(conversationId)?.title ?: "Coach"
        val summary = reply.lineSequence().map { it.trim().trim('*', '#', ' ') }.firstOrNull { it.isNotBlank() } ?: reply
        Notifier.show(context, conversationId, "$title : réponse prête", summary.take(140), reply.take(600))
    }
}
