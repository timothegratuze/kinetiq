package com.timot.coroscoach.work

import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.RaceHeat
import com.timot.coroscoach.weather.WeatherPlace
import java.time.LocalDate

/** Chaleur des courses passées ([RaceHeat]), évaluée le soir une fois par course : une prévision avec 92 jours d'heures passées. */
object RaceHeatFlow {
    /** Nombre de courses évaluées. */
    suspend fun fill(container: AppContainer, today: LocalDate = container.today()): Int {
        val pending = RaceHeat.pending(container.db.races().all(), today)
        if (pending.isEmpty()) return 0
        val s = container.settings.current()
        val forecast = container.weatherService.forecast(WeatherPlace(s.weatherPlaceName, s.weatherLatitude, s.weatherLongitude), 1, RaceHeat.MAX_PAST_DAYS + 2)
        var done = 0
        pending.forEach { race ->
            RaceHeat.pct(race, forecast)?.let {
                container.db.races().setHeat(race.id, it)
                done++
            }
        }
        return done
    }
}
