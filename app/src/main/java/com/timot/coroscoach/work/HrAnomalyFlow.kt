package com.timot.coroscoach.work

import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.HrAnomaly
import com.timot.coroscoach.data.db.ActivityDetailEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.weather.WeatherPlace
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Anomalie FC d'une sortie ([HrAnomaly]) avec ses conditions réelles : allure ajustée COROS et température
 * relevée par Open-Meteo sur l'heure réelle de départ ([ActivityLogEntity.startEpochSec], ou créneau habituel à
 * défaut, 92 jours au plus). Hors ligne ou hors période, l'évaluation se fait à température supposée et le dit.
 */
object HrAnomalyFlow {
    /** Heures passées demandées : peu de valeurs possibles, pour retomber sur la prévision gardée une heure. */
    private val PAST_WINDOWS = listOf(7, 30, 92)

    /** Au-delà, l'évaluation n'attend plus la météo (hors ligne, la prévision réessaie 30 s). */
    private const val WEATHER_TIMEOUT_MS = 8_000L

    /** Température par sortie évaluable (clé : labelId), lue dans une seule prévision ; absente si non relevée. */
    suspend fun temperatures(
        container: AppContainer,
        activities: List<ActivityLogEntity>,
        today: LocalDate = container.today(),
    ): Map<String, Double> {
        if (!HrAnomaly.isAvailable) return emptyMap()
        return runCatchingCancellable {
            val runs = activities.filter(HrAnomaly::isEligible).filter { age(it, today) in 0..PAST_WINDOWS.last() }
            val oldest = runs.maxOfOrNull { age(it, today) } ?: return@runCatchingCancellable emptyMap()
            val s = container.settings.current()
            val forecast = withTimeoutOrNull(WEATHER_TIMEOUT_MS) {
                container.weatherService.forecast(
                    WeatherPlace(s.weatherPlaceName, s.weatherLatitude, s.weatherLongitude), 1, PAST_WINDOWS.first { oldest <= it },
                )
            } ?: return@runCatchingCancellable emptyMap()
            runs.mapNotNull { run ->
                HrAnomaly.temperature(forecast, run, s.keySlotWeekdayHour, s.keySlotWeekendHour, container.clock.zone)?.let { run.labelId to it }
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    /** Évaluation d'une sortie, [race] étant la course renseignée qui lui correspond (null hors course). */
    suspend fun assess(
        container: AppContainer,
        activity: ActivityLogEntity,
        history: List<ActivityLogEntity>,
        detail: ActivityDetailEntity?,
        race: RaceEntity?,
    ): HrAnomaly.Assessment? {
        if (!HrAnomaly.isAvailable) return null
        return HrAnomaly.assessActivity(
            activity, history, detail,
            isRace = race != null,
            tempC = temperatures(container, listOf(activity))[activity.labelId],
        )
    }

    /** Ancienneté en jours ; -1 si la date est illisible (sortie écartée). */
    private fun age(activity: ActivityLogEntity, today: LocalDate): Int =
        runCatching { ChronoUnit.DAYS.between(LocalDate.parse(activity.date), today).toInt() }.getOrDefault(-1)
}
