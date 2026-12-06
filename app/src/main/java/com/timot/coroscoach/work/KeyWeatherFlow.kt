package com.timot.coroscoach.work

import com.timot.coroscoach.agent.Wellbeing
import com.timot.coroscoach.agent.MuscleFreshness
import com.timot.coroscoach.agent.KeySession
import com.timot.coroscoach.agent.AthleteStatus
import android.content.Context
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.DateWindow
import com.timot.coroscoach.agent.IntensityMix
import com.timot.coroscoach.agent.KeyWeather
import com.timot.coroscoach.agent.LoadMonitor
import com.timot.coroscoach.agent.MonthlyReview
import com.timot.coroscoach.agent.SnapshotSection
import com.timot.coroscoach.agent.ScheduleParser
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.weather.WeatherPlace
import java.time.LocalDate

/**
 * La veille d'une séance clé course/vélo (tâche du soir) : chaleur, vent ou pluie sur le créneau habituel.
 * Prévision lue seulement s'il y a une séance clé le lendemain ; la tâche du soir notifie (une fois par séance).
 */
object KeyWeatherFlow {
    suspend fun check(
        context: Context,
        container: AppContainer,
        scheduleText: String? = null,
        today: LocalDate = container.today(),
    ): List<KeyWeather.Warning> {
        val s = container.settings.current()
        val text = scheduleText ?: container.snapshot.fetch(SnapshotSection.SCHEDULE, DateWindow(0, 3)) ?: return emptyList()
        val tomorrow = today.plusDays(1)
        val plan = ScheduleParser.parse(text)
        if (KeyWeather.keySessions(plan, tomorrow).isEmpty()) return emptyList()
        val forecast = container.weatherService.forecast(WeatherPlace(s.weatherPlaceName, s.weatherLatitude, s.weatherLongitude), 3)
        // Seuil COROS du moment : repère de la correction de chaleur quand le titre de la séance ne donne pas d'allure.
        val threshold = runCatchingCancellable {
            IntensityMix.threshold(container.db.predictions().since(today.minusDays(60).toString()), today.toString())
        }.getOrNull()
        return KeyWeather.warnings(forecast, plan, tomorrow, s.keySlotWeekdayHour, s.keySlotWeekendHour, threshold)
    }
}

/** Signaux de surcharge du jour, d'après l'historique local (aucun appel réseau). */
object LoadSignals {
    /** Signaux du jour, filtrés selon le statut déclaré (ratios faussés après un arrêt, VFC en voyage…). */
    suspend fun report(container: AppContainer, today: LocalDate = container.today(), guidance: AthleteStatus.Guidance? = null): LoadMonitor.Report {
        val since = today.minusDays(MonthlyReview.HISTORY_DAYS).toString()
        val report = LoadMonitor.compute(
            container.db.metrics().between(since, today.toString()),
            container.db.metrics().activitiesBetween(since, today.toString()),
            container.db.debriefs().all(),
            today,
            container.db.details().between(since, today.toString()),
            container.db.strength().since(since),
        )
        return LoadMonitor.forStatus(report, guidance)
    }

    /**
     * Lignes « Charge » de la notification du matin. [todayWorkouts] : séances prévues ; une séance clé sur des
     * jambes encore chargées par la muscu ajoute un conseil (local, sans IA).
     */
    suspend fun lines(container: AppContainer, today: LocalDate = container.today(), todayWorkouts: List<String> = emptyList()): List<String> =
        runCatchingCancellable {
            val wellbeing = Wellbeing.load(container.db, today, withHabits = false)
            val lines = LoadMonitor.notificationLines(report(container, today, wellbeing.guidance))
            val key = todayWorkouts.any { KeySession.matches(it, null, runOrBike = true) }
            val legs = if (key) MuscleFreshness.keySessionAdvice(wellbeing.freshness, today)?.let { "• $it" } else null
            lines + listOfNotNull(legs)
        }.getOrDefault(emptyList())
}
