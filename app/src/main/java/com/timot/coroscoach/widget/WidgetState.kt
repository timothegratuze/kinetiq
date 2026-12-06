package com.timot.coroscoach.widget

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.timot.coroscoach.agent.RaceDetector
import com.timot.coroscoach.data.db.RaceEntity
import kotlinx.coroutines.flow.first
import java.time.LocalDateTime
import java.util.Locale

/** Dernières données affichées par le widget (séances du jour et du lendemain, récupération). */
data class WidgetState(
    val date: String = "",
    val todayWorkouts: List<String> = emptyList(),
    val tomorrowWorkouts: List<String> = emptyList(),
    val summary: String = "",
    val alerts: List<String> = emptyList(),
    val updatedAt: Long = 0,
)

class WidgetStore(context: Context) {
    private val dataStore = PreferenceDataStoreFactory.create { context.preferencesDataStoreFile("widget") }

    suspend fun load(): WidgetState {
        val p = dataStore.data.first()
        fun list(key: String) = p[stringPreferencesKey(key)]?.split('\n')?.filter { it.isNotBlank() }.orEmpty()
        return WidgetState(
            date = p[stringPreferencesKey("date")].orEmpty(),
            todayWorkouts = list("today"),
            tomorrowWorkouts = list("tomorrow"),
            summary = p[stringPreferencesKey("summary")].orEmpty(),
            alerts = list("alerts"),
            updatedAt = p[longPreferencesKey("updated_at")] ?: 0,
        )
    }

    suspend fun save(state: WidgetState) {
        dataStore.edit { p ->
            p[stringPreferencesKey("date")] = state.date
            p[stringPreferencesKey("today")] = state.todayWorkouts.joinToString("\n")
            p[stringPreferencesKey("tomorrow")] = state.tomorrowWorkouts.joinToString("\n")
            p[stringPreferencesKey("summary")] = state.summary
            p[stringPreferencesKey("alerts")] = state.alerts.joinToString("\n")
            p[longPreferencesKey("updated_at")] = state.updatedAt
        }
    }
}

/** Ce que le widget affiche, calculé à partir de l'état stocké (pur, testable). */
data class WidgetContent(
    val header: String,
    val workoutLabel: String,
    val workouts: String,
    val summary: String?,
    val alert: String?,
    val race: String?,
    val askFeeling: Boolean,
    val stale: Boolean,
) {
    companion object {
        private val DAYS = listOf("lun.", "mar.", "mer.", "jeu.", "ven.", "sam.", "dim.")

        fun from(
            state: WidgetState,
            nextRace: RaceEntity?,
            feelingFilled: Boolean,
            now: LocalDateTime = LocalDateTime.now(),
        ): WidgetContent {
            val today = now.toLocalDate()
            val fresh = state.date == today.toString()
            val evening = now.hour >= 20
            val showTomorrow = fresh && evening && state.tomorrowWorkouts.isNotEmpty()
            val (label, list) = when {
                !fresh -> "Séance du jour" to emptyList()
                showTomorrow -> "Demain" to state.tomorrowWorkouts
                else -> "Aujourd'hui" to state.todayWorkouts
            }
            val workouts = when {
                !fresh -> "Touche ↻ pour actualiser"
                list.isEmpty() -> if (showTomorrow) "Repos" else "Repos ou séance libre"
                else -> list.joinToString(" + ")
            }
            val raceText = nextRace?.let { race ->
                val days = RaceDetector.daysUntil(race, today) ?: return@let null
                when {
                    days < 0 || days > 14 -> null
                    days == 0L -> "Course : ${race.name} aujourd'hui"
                    else -> "Course : ${race.name} dans $days j"
                }
            }
            return WidgetContent(
                header = "Coach · ${DAYS[today.dayOfWeek.value - 1]} ${"%02d/%02d".format(Locale.FRENCH, today.dayOfMonth, today.monthValue)}",
                workoutLabel = label,
                workouts = workouts,
                summary = state.summary.takeIf { fresh && it.isNotBlank() },
                alert = state.alerts.firstOrNull()?.takeIf { fresh }?.let { "À surveiller : $it" },
                race = raceText,
                askFeeling = fresh && !evening && !feelingFilled,
                stale = !fresh,
            )
        }
    }
}
