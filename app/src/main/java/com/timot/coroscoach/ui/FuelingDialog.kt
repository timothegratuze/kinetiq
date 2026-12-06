package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.Fueling
import com.timot.coroscoach.agent.Hydration
import com.timot.coroscoach.agent.Backyard
import com.timot.coroscoach.agent.KeyWeather
import com.timot.coroscoach.agent.RaceHistory
import com.timot.coroscoach.agent.RaceResults
import com.timot.coroscoach.agent.Trajectory
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePredictionEntity
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.weather.Forecast
import com.timot.coroscoach.weather.WeatherPlace
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt
import com.timot.coroscoach.agent.PlanRow

/** Séance ou course pour laquelle on prépare le ravitaillement. */
data class FuelingTarget(
    val title: String,
    val sport: Fueling.Sport,
    val minutes: Int,
    val date: LocalDate?,
    val intensity: Hydration.Intensity,
    /** Ultra de nombreuses heures (backyard) : repères de l'ISSN au lieu de ceux d'une sortie longue. */
    val ultra: Boolean = false,
)

object FuelingTargets {
    /** Durée saisie : « 1:32 » (h:mm), « 1:32:00 » (h:mm:ss) ou « 95 » (minutes). */
    fun minutes(text: String): Int? {
        val parts = text.trim().split(':')
        val n = parts.map { it.trim().toIntOrNull() ?: return null }
        return when (n.size) {
            1 -> n[0]
            2 -> n[0] * 60 + n[1]
            3 -> n[0] * 60 + n[1] + if (n[2] >= 30) 1 else 0
            else -> null
        }
    }

    /** Sortie longue ou séance clé course/vélo d'au moins 75 min (durée estimée par COROS). */
    fun of(row: PlanRow): FuelingTarget? {
        val sport = KeyWeather.sport(row.title) ?: return null
        val seconds = KeyWeather.estimatedSeconds(row) ?: return null
        if (seconds < 75 * 60) return null
        val date = row.isoDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val hard = Regex("""\d+\s*[x×]\s*\d+|seuil|tempo|vma|allure|threshold""", RegexOption.IGNORE_CASE).containsMatchIn(row.title)
        return FuelingTarget(row.title, if (sport == KeyWeather.Sport.BIKE) Fueling.Sport.BIKE else Fueling.Sport.RUN, seconds / 60, date, if (hard) Hydration.Intensity.HARD else Hydration.Intensity.MODERATE)
    }

    /** Course : durée d'après l'objectif chiffré, sinon la prédiction COROS, sinon 5:30 /km. */
    fun of(race: RaceEntity, latest: RacePredictionEntity?): FuelingTarget? {
        val km = race.distanceKm ?: return null
        // Backyard : une boucle par heure, à allure d'endurance.
        Backyard.plan(race)?.let { p ->
            return FuelingTarget(race.name, Fueling.Sport.RUN, p.loops * Backyard.LOOP_MIN, runCatching { LocalDate.parse(race.date) }.getOrNull(), Hydration.Intensity.MODERATE, ultra = true)
        }
        val bike = race.sport.contains("bike", true) || race.sport.contains("vélo", true) || race.sport.contains("cycl", true)
        // Trail : durée estimée sur le km-effort (km + D+/100), pas sur la distance seule.
        val trail = RaceHistory.isTrail(race)
        val effort = if (trail) RaceHistory.effortKm(race) ?: km else km
        val seconds = RaceResults.goalSeconds(race.goal, effort)
            ?: RaceResults.Standard.of(km)?.takeIf { !trail }?.let { s -> latest?.let { Trajectory.seconds(it, s) } }
            ?: (effort * if (bike) 120 else 330).roundToInt()
        return FuelingTarget(race.name, if (bike) Fueling.Sport.BIKE else Fueling.Sport.RUN, seconds / 60, runCatching { LocalDate.parse(race.date) }.getOrNull(), Hydration.Intensity.HARD)
    }

    /** Conditions prévues sur le créneau habituel : température moyenne pendant la séance, humidité au départ. */
    data class Conditions(val temperature: Int, val humidity: Int?, val startHour: Int)

    /** Null si la prévision ne couvre pas la date (au-delà de 16 jours) ou le créneau. */
    fun conditions(forecast: Forecast, date: LocalDate, minutes: Int, weekdayHour: Int, weekendHour: Int): Conditions? {
        val start = KeyWeather.usualStart(date, weekdayHour, weekendHour)
        val hours = KeyWeather.hours(forecast, date)
        val temps = (start until start + (minutes / 60 + 1).coerceAtMost(8)).mapNotNull { hours[it]?.temp }
        if (temps.isEmpty()) return null
        val i = forecast.hourly.time.indexOfFirst { it.startsWith("$date") && it.substringAfter('T').startsWith(start.toString().padStart(2, '0')) }
        return Conditions(temps.average().roundToInt(), forecast.hourly.humidity.getOrNull(i), start)
    }

    /** Ravitaillement calculé pour la carte de séance (température par défaut 20 °C hors prévision). */
    fun brief(target: FuelingTarget, conditions: Conditions?): Fueling.Brief {
        val hours = target.minutes / 60.0
        val hydration = Hydration.estimate(hours, conditions?.temperature?.toDouble() ?: DEFAULT_TEMPERATURE, conditions?.humidity, target.intensity, ultra = target.ultra)
        return Fueling.brief(Fueling.plan(target.sport, hours, hydration, target.intensity), hydration)
    }

    const val DEFAULT_TEMPERATURE = 20.0
}

/**
 * Plan de ravitaillement sans IA : hydratation (sudation, sodium) et glucides (gels maison malto + fructose,
 * bidons énergie, bonbons). Température et humidité reprises de la prévision du lieu météo sur le créneau habituel
 * quand la date est à moins de 16 jours.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FuelingDialog(container: AppContainer, target: FuelingTarget, onDismiss: () -> Unit) {
    var sport by remember { mutableStateOf(target.sport) }
    var intensity by remember { mutableStateOf(target.intensity) }
    var duration by remember { mutableStateOf(Fueling.hm(target.minutes)) }
    var temperature by remember { mutableStateOf("20") }
    var humidity by remember { mutableStateOf<Int?>(null) }
    var source by remember { mutableStateOf("température par défaut, sans prévision") }

    LaunchedEffect(target) {
        val date = target.date ?: return@LaunchedEffect
        val ahead = ChronoUnit.DAYS.between(LocalDate.now(), date)
        if (ahead !in 0..15) return@LaunchedEffect
        runCatchingCancellable {
            val s = container.settings.current()
            // 16 jours, comme l'onglet Plan : la même prévision gardée en cache sert aux deux.
            val forecast = container.weatherService.forecast(WeatherPlace(s.weatherPlaceName, s.weatherLatitude, s.weatherLongitude), 16)
            FuelingTargets.conditions(forecast, date, target.minutes, s.keySlotWeekdayHour, s.keySlotWeekendHour)?.let { c ->
                temperature = c.temperature.toString()
                humidity = c.humidity
                source = "prévision ${s.weatherPlaceName} à partir de ${c.startHour} h"
            }
        }
    }

    val minutes = FuelingTargets.minutes(duration)
    val temp = temperature.replace(',', '.').toDoubleOrNull()
    val hoursValue = if (minutes == null || minutes <= 0) null else minutes / 60.0
    val hydration = if (hoursValue == null || temp == null) null else Hydration.estimate(hoursValue, temp, humidity, intensity, ultra = target.ultra)
    val plan = if (hoursValue == null || hydration == null) null else Fueling.plan(sport, hoursValue, hydration, intensity)
    fun oneDecimal(v: Double) = String.format(Locale.FRENCH, "%.1f", v)

    // Feuille du bas à la place de la boîte de dialogue : plus de place pour les tuiles, le clavier ne la masque pas.
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Ravitaillement", style = MaterialTheme.typography.titleLarge)
            Text(target.title, style = MaterialTheme.typography.titleSmall)
            ChoiceChips(Fueling.Sport.entries.map { it to it.label.replaceFirstChar { c -> c.uppercase() } }, sport, { sport = it })
            ChoiceChips(Hydration.Intensity.entries.map { it to it.label }, intensity, { intensity = it })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = duration,
                    onValueChange = { duration = it },
                    label = { Text("Durée (h:mm)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = temperature,
                    onValueChange = { temperature = it; source = "température saisie" },
                    label = { Text("°C") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
            }
            Text(source + (humidity?.let { ", humidité $it %" } ?: ""), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (hydration == null || plan == null || hoursValue == null || temp == null) {
                Text("Durée (ex. 1:45) et température requises.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            } else {
                Text(
                    "Estimation pour ${oneDecimal(hoursValue)} h à ${temp.roundToInt()} °C, intensité ${intensity.label}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // Valeurs distinctes en tuiles (glucides, boisson, sodium) ; le reste en liste.
                TileRow {
                    if (plan.carbsPerHour > 0) {
                        StatTile("Glucides", "${plan.carbsPerHour} g/h", Modifier.weight(1f).fillMaxHeight(), caption = "${plan.totalCarbs} g au total")
                    }
                    StatTile(
                        "Boisson",
                        "${oneDecimal(hydration.drinkLh)} L/h",
                        Modifier.weight(1f).fillMaxHeight(),
                        caption = "${oneDecimal(hydration.totalLiters)} L, ${hydration.bottles} bidon(s)",
                    )
                    if (plan.sodiumMg > 0) {
                        StatTile("Sodium", "${plan.sodiumMg} mg", Modifier.weight(1f).fillMaxHeight(), caption = "sur la sortie")
                    }
                }
                // Détail complet : le texte du calcul lui-même (fourchettes, sodium par heure, bidons), sans reformulation.
                SelectionContainer {
                    SectionCard {
                        Text(
                            Hydration.describe(hydration, hoursValue, temp, intensity) + "\n\n" + Fueling.describe(plan, sport, hoursValue),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Fermer") }
        }
    }
}
