package com.timot.coroscoach.widget

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.timot.coroscoach.agent.PlanRules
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
    /** Muscu prévue aujourd'hui : bouton vers la séance en salle, une fois le ressenti rempli. */
    val gym: Boolean = false,
) {
    /** Lignes à afficher pour une hauteur donnée : ce qui ne tient pas est retiré, jamais coupé. */
    data class Blocks(
        /** Titre et séance à côté du bouton ↻ au lieu de sous lui. */
        val compact: Boolean,
        val workoutLines: Int,
        val action: Boolean,
        val alert: Boolean,
        /** Récup, VFC, sommeil : 0 si le résumé ne tient pas. */
        val summaryLines: Int,
        val race: Boolean,
    )

    /**
     * [widthDp] × [heightDp] : taille donnée par le lanceur ; [fontScale] : taille de police du téléphone. La séance
     * d'abord, entière ; puis le bouton (ressenti, séance en salle), l'alerte, le résumé et la course.
     */
    fun blocks(widthDp: Float, heightDp: Float, fontScale: Float = 1f): Blocks {
        val small = LINE_SMALL * fontScale
        val large = LINE_LARGE * fontScale
        val hasAction = askFeeling || gym
        val room = heightDp - 2 * PADDING
        val width = widthDp - 2 * PADDING_SIDE
        val under = lines(workouts, TEXT_LARGE * fontScale, width)
        val compact = room < ACTION + small + under * large + (if (hasAction) ACTION else 0f)
        // À côté du bouton ↻, la séance a moins de largeur.
        val beside = lines(workouts, TEXT_LARGE * fontScale, width - ACTION)
        val workoutLines = when {
            !compact -> under
            room < small + beside * large -> 1
            else -> beside
        }
        var left = room - if (compact) maxOf(ACTION, small + workoutLines * large) else ACTION + small + workoutLines * large
        fun fits(wanted: Boolean, height: Float): Boolean = (wanted && left >= height).also { if (it) left -= height }
        val action = fits(hasAction, ACTION)
        val alert = fits(alert != null, small)
        val summaryLines = summary?.let { lines(it, TEXT_SMALL * fontScale, width) } ?: 0
        val summary = fits(summaryLines > 0, summaryLines * small)
        return Blocks(compact, workoutLines, action, alert, if (summary) summaryLines else 0, race = fits(race != null, small))
    }

    /** Une ligne ou deux (le maximum affiché) ; largeur d'un caractère comptée large : une ligne de trop plutôt qu'un mot coupé. */
    private fun lines(text: String, size: Float, width: Float): Int = if (text.length * size * CHAR_WIDTH <= width) 1 else 2

    companion object {
        /** Hauteurs en dp, à la taille de police normale : ligne de 12 sp, ligne de 15 sp, cible tactile. */
        private const val LINE_SMALL = 17f
        private const val LINE_LARGE = 21f
        private const val ACTION = 48f
        const val TEXT_SMALL = 12f
        const val TEXT_LARGE = 15f

        /** Largeur moyenne d'un caractère, en part de la taille du texte. */
        private const val CHAR_WIDTH = 0.6f

        /** Marges du widget, en haut et en bas, puis sur les côtés. */
        const val PADDING = 6f
        const val PADDING_SIDE = 12f

        private val DAYS = listOf("lun.", "mar.", "mer.", "jeu.", "ven.", "sam.", "dim.")

        fun from(
            state: WidgetState,
            nextRace: RaceEntity?,
            feelingFilled: Boolean,
            /** Muscu déjà enregistrée aujourd'hui : plus rien à démarrer. */
            strengthDone: Boolean = false,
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
            val askFeeling = fresh && !evening && !feelingFilled
            return WidgetContent(
                header = "Coach · ${DAYS[today.dayOfWeek.value - 1]} ${"%02d/%02d".format(Locale.FRENCH, today.dayOfMonth, today.monthValue)}",
                workoutLabel = label,
                workouts = workouts,
                summary = state.summary.takeIf { fresh && it.isNotBlank() },
                alert = state.alerts.firstOrNull()?.takeIf { fresh }?.let { "À surveiller : $it" },
                race = raceText,
                askFeeling = askFeeling,
                stale = !fresh,
                // Une seule action affichée : le ressenti d'abord, tant qu'il est demandé.
                gym = fresh && !showTomorrow && !askFeeling && !strengthDone && state.todayWorkouts.any(PlanRules::strengthTitle),
            )
        }
    }
}
