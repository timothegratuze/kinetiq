package com.timot.coroscoach.widget

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.CoachApp
import com.timot.coroscoach.DeepLinks
import com.timot.coroscoach.R
import com.timot.coroscoach.agent.ReadinessParser
import com.timot.coroscoach.agent.SnapshotSection
import com.timot.coroscoach.agent.DateWindow
import com.timot.coroscoach.agent.ScheduleParser
import com.timot.coroscoach.data.SecretUnavailableException
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.work.Notifier
import com.timot.coroscoach.work.RunTracker
import com.timot.coroscoach.ui.theme.KColors
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/** Widget d'écran d'accueil : séance du jour (ou de demain le soir), état de récupération, prochaine course. */
class CoachWidget : GlanceAppWidget() {
    /** Hauteur réelle connue : les lignes qui ne tiennent pas sont retirées ([WidgetContent.blocks]). */
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val container = (context.applicationContext as CoachApp).container
        val today = LocalDate.now().toString()
        val content = WidgetContent.from(
            state = container.widgetStore.load(),
            nextRace = container.db.races().between(today, LocalDate.now().plusDays(14).toString()).firstOrNull(),
            feelingFilled = container.db.wellness().get(today) != null,
            strengthDone = container.db.strength().on(today).isNotEmpty(),
        )
        provideContent { WidgetBody(content) }
    }
}

/** Palette fixe KINÉTIQ (pas de couleur dynamique) : fond noir, texte clair, accent Craie, alerte. */
private object WidgetColors {
    val background = ColorProvider(KColors.Background)
    val onSurface = ColorProvider(KColors.Text)
    val onSurfaceVariant = ColorProvider(KColors.TextMuted)
    val accent = ColorProvider(KColors.Accent)
    val error = ColorProvider(KColors.Alert)
}

@Composable
private fun WidgetBody(content: WidgetContent) {
    val context = LocalContext.current
    val colors = WidgetColors
    val size = LocalSize.current
    val blocks = content.blocks(size.width.value, size.height.value, context.resources.configuration.fontScale)
    Column(
        GlanceModifier
            .fillMaxSize()
            .cornerRadius(16.dp)
            .background(colors.background)
            .padding(horizontal = WidgetContent.PADDING_SIDE.dp, vertical = WidgetContent.PADDING.dp)
            .clickable(actionStartActivity(DeepLinks.intent(context))),
    ) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(GlanceModifier.defaultWeight()) {
                if (blocks.compact) Workouts(content, blocks.workoutLines) else Text(content.header, style = TextStyle(color = colors.onSurfaceVariant, fontSize = 12.sp))
            }
            Image(
                provider = ImageProvider(R.drawable.ic_widget_refresh),
                contentDescription = "Actualiser",
                colorFilter = ColorFilter.tint(colors.onSurfaceVariant),
                // Cible tactile de 48 dp, icône de 24 dp.
                modifier = GlanceModifier.size(48.dp).padding(12.dp).clickable(actionRunCallback<RefreshAction>()),
            )
        }
        if (!blocks.compact) Workouts(content, blocks.workoutLines)
        content.summary?.takeIf { blocks.summaryLines > 0 }?.let { Text(it, maxLines = blocks.summaryLines, style = TextStyle(color = colors.onSurfaceVariant, fontSize = 12.sp)) }
        content.alert?.takeIf { blocks.alert }?.let { Text(it, maxLines = 1, style = TextStyle(color = colors.error, fontSize = 12.sp)) }
        content.race?.takeIf { blocks.race }?.let { Text(it, maxLines = 1, style = TextStyle(color = colors.onSurface, fontSize = 12.sp)) }
        if (blocks.action) {
            // Cible tactile de 48 dp sur toute la largeur. Données de l'intent : deux boutons ne partagent pas le même.
            val (label, extra) = if (content.askFeeling) "Ressenti du jour : à remplir →" to Notifier.EXTRA_OPEN_JOURNAL else "Démarrer la muscu →" to Notifier.EXTRA_OPEN_GYM
            Row(
                GlanceModifier.fillMaxWidth().height(48.dp).clickable(actionStartActivity(DeepLinks.intent(context).setAction(extra).putExtra(extra, true))),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, maxLines = 1, style = TextStyle(color = colors.accent, fontSize = 12.sp))
            }
        }
    }
}

@Composable
private fun Workouts(content: WidgetContent, lines: Int) {
    Text(content.workoutLabel, style = TextStyle(color = WidgetColors.accent, fontSize = 12.sp, fontWeight = FontWeight.Medium))
    Text(
        content.workouts,
        maxLines = lines,
        style = TextStyle(color = WidgetColors.onSurface, fontSize = 15.sp, fontWeight = FontWeight.Medium),
    )
}

class CoachWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = CoachWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        WidgetUpdater.requestRefresh(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WidgetUpdater.cancel(context)
    }
}

/** Bouton ↻ du widget. */
class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        WidgetUpdater.requestRefresh(context)
    }
}

/** Actualisation COROS (5 appels, sans LLM) puis redessin du widget. */
class WidgetRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val log = RunTracker(applicationContext, "Widget")
        val container = (applicationContext as CoachApp).container
        if (!WidgetUpdater.hasWidgets(applicationContext)) return log.skipped("aucun widget posé")
        // Keystore indisponible : erreur retentée, pas « COROS non connecté » (succès sans nouvel essai).
        val connected = try {
            container.corosAuth.hasSession()
        } catch (e: SecretUnavailableException) {
            return log.error(e, runAttemptCount)
        }
        if (!connected) {
            WidgetUpdater.redraw(applicationContext)
            return log.skipped("COROS non connecté")
        }
        try {
            WidgetUpdater.refreshFromCoros(container)
        } catch (e: Exception) {
            WidgetUpdater.redraw(applicationContext)
            return log.error(e, runAttemptCount)
        }
        WidgetUpdater.redraw(applicationContext)
        return log.ok("actualisé")
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = Notifier.foreground(applicationContext, WIDGET_PROGRESS_ID, "Actualisation du widget…")

    private companion object {
        const val WIDGET_PROGRESS_ID = 1005
    }
}

object WidgetUpdater {
    private const val PERIODIC = "widget_refresh"
    private const val NOW = "widget_refresh_now"
    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    suspend fun hasWidgets(context: Context): Boolean =
        GlanceAppWidgetManager(context).getGlanceIds(CoachWidget::class.java).isNotEmpty()

    fun cancel(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
    }

    fun requestRefresh(context: Context) {
        val request = OneTimeWorkRequestBuilder<WidgetRefreshWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setConstraints(network)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, request)
    }

    /** Redessine le widget avec l'état stocké (aucun appel réseau). */
    suspend fun redraw(context: Context) {
        if (hasWidgets(context)) CoachWidget().updateAll(context)
    }

    suspend fun refreshFromCoros(container: AppContainer) {
        val sections = coroutineScope {
            listOf(
                SnapshotSection.RECOVERY to SnapshotSection.RECOVERY.window,
                SnapshotSection.HRV to SnapshotSection.HRV.window,
                SnapshotSection.SLEEP to SnapshotSection.SLEEP.window,
                SnapshotSection.RESTING_HR to SnapshotSection.RESTING_HR.window,
                SnapshotSection.SCHEDULE to DateWindow(0, 1),
            ).map { (section, window) ->
                async { section to runCatchingCancellable { container.snapshot.fetch(section, window) }.getOrNull() }
            }.awaitAll()
        }.mapNotNull { (section, text) -> text?.let { section to it } }.toMap()
        if (sections.isEmpty()) error("COROS indisponible")
        saveFrom(container, sections)
    }

    /** Tâche du soir : séances du jour et du lendemain d'après le calendrier déjà lu (signaux du matin conservés). */
    suspend fun updateSchedule(container: AppContainer, scheduleText: String) {
        val today = LocalDate.now()
        val plan = ScheduleParser.parse(scheduleText)
        val stored = container.widgetStore.load()
        container.widgetStore.save(
            stored.copy(
                todayWorkouts = plan.filter { it.isoDate == today.toString() }.map { it.title },
                tomorrowWorkouts = plan.filter { it.isoDate == today.plusDays(1).toString() }.map { it.title },
            ),
        )
    }

    /** Enregistre l'état du widget à partir de sections COROS déjà récupérées (check-in du matin : gratuit). */
    suspend fun saveFrom(container: AppContainer, sections: Map<SnapshotSection, String>) {
        val today = LocalDate.now()
        val readiness = ReadinessParser.parse(sections, today)
        val tomorrow = sections[SnapshotSection.SCHEDULE]?.let { text ->
            ScheduleParser.parse(text).filter { it.isoDate == today.plusDays(1).toString() }.map { it.title }
        }.orEmpty()
        runCatchingCancellable { container.dashboardSync.store(sections) }
        // Récup relue par le widget : l'accueil affiche aussi cette valeur.
        readiness.recoveryPct?.let(container.readings::save)
        container.widgetStore.save(
            WidgetState(
                date = today.toString(),
                todayWorkouts = readiness.todayWorkouts,
                tomorrowWorkouts = tomorrow,
                summary = readiness.summary(),
                alerts = readiness.alerts(),
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }
}
