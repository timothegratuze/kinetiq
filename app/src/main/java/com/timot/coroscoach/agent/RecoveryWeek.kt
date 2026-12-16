package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.FrameWeekEntity
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * Semaine de récup : semaine allégée de la charpente ([FramePlanner], cycle 3:1), étendue à toutes les disciplines et
 * annoncée à l'athlète (notification et écran du dimanche, bilan hebdo, message de la semaine générée).
 *
 * Règles choisies par l'athlète le 16/12/2026. Aucun essai trouvé sur ce cycle en endurance : pratique d'entraîneurs,
 * chiffres de l'app. En muscu, alléger les semaines 4 et 8 d'un programme de 8 semaines (une séance au lieu de deux, 2
 * séries par exercice au lieu de 6 à 8) n'a rien freiné chez 19 débutants (Pancar 2026, Sci Rep).
 * - Muscu : charges, séries et effort baissent chez la plupart des pratiquants (Rogerson 2024, enquête, 246 athlètes) ;
 *   1 à 2 séances de 1 à 3 séries chez les préparateurs physiques (De Marco 2024, enquête, 204 répondants). Loin de
 *   l'échec : des séries à 60 % poussées loin fatiguent plus que des séries à 80 % arrêtées tôt (Pareja-Blanco 2019).
 *   Pas d'arrêt complet : une semaine d'arrêt a freiné les gains de force des jambes (Coleman 2024, PeerJ).
 * - Vélo : sorties faciles, 1 h 30 au plus (entraîneurs de CTS).
 * - Total : environ 30 % de moins et un jour de repos en plus (entraîneur d'USA Triathlon).
 */
object RecoveryWeek {
    /** Plus longue sortie vélo de la semaine, en minutes. */
    const val BIKE_MAX_MIN = 90

    /** Part du temps d'entraînement habituel, toutes disciplines. */
    const val TOTAL_SHARE = 0.70

    /** Semaines d'avant lues pour le temps habituel. */
    const val WEEKS = 3

    /** Muscu : consigne pour le coach. L'app ne change pas le contenu des séances de la bibliothèque COROS. */
    const val STRENGTH = "charges −10 à −15 %, moitié moins de séries, 3 à 4 répétitions en réserve"

    /** Temps d'entraînement hebdo habituel et visé, en minutes, au quart d'heure. */
    data class Hours(val usual: Int, val target: Int)

    /** [weeklyMinutes] : total de chaque semaine de charge lue ; null avec moins de deux semaines d'entraînement. */
    fun hours(weeklyMinutes: List<Int>): Hours? {
        val done = weeklyMinutes.filter { it > 0 }
        if (done.size < 2) return null
        val usual = done.average()
        return Hours(quarter(usual), quarter(usual * TOTAL_SHARE))
    }

    /**
     * Temps habituel des [WEEKS] semaines avant le lundi [start], semaines déjà allégées à part. Le dimanche du brief, la
     * semaine en cours compte telle quelle : ce qui n'est pas encore synchronisé manque.
     */
    suspend fun hours(db: CoachDatabase, weeks: List<FrameWeekEntity>, start: LocalDate): Hours? {
        val from = start.minusWeeks(WEEKS.toLong())
        val done = db.metrics().activitiesBetween(from.toString(), start.minusDays(1).toString())
        return hours(
            (0 until WEEKS).map { from.plusWeeks(it.toLong()) }
                .filter { monday -> weeks.none { it.weekStart == monday.toString() && it.deload } }
                .map { monday ->
                    done.filter { it.date >= monday.toString() && it.date < monday.plusWeeks(1).toString() }.sumOf { it.durationSeconds ?: 0 } / 60
                },
        )
    }

    /** Ligne du brief : à annoncer, et ce qui ne figure pas dans les lignes muscu, vélo et natation. */
    fun briefLine(hours: Hours?): String =
        "Semaine de récup : annonce-la à l'athlète dès la première phrase de ton message, avec ce qui baisse dans chaque discipline et pourquoi. " +
            "Toutes les disciplines s'allègent, avec au moins un jour de repos complet" +
            (hours?.let { " ; temps total autour de ${text(it.target)}, toutes disciplines (${text(it.usual)} en moyenne les semaines d'avant)" } ?: " et environ 30 % de temps en moins au total") +
            ". La séance de muscu COROS garde son contenu : dis à l'athlète d'alléger lui-même charges et séries."

    /** Annonce courte, en tête de la notification du dimanche (place limitée) ; le détail est dans [notice]. */
    fun headline(hours: Hours?): String =
        "Semaine de récup : toutes les disciplines s'allègent, " +
            (hours?.let { "environ ${text(it.target)} au lieu de ${text(it.usual)}." } ?: "environ 30 % de temps en moins.")

    /** Annonce détaillée (écran « Semaine prochaine ») : ce qui change dans chaque discipline de la semaine type. */
    fun notice(week: FrameWeekEntity, shape: WeekShape, hours: Hours?): String {
        val parts = listOfNotNull(
            "course ${week.effectiveKm.fr(1).removeSuffix(",0")} km",
            "muscu 1 séance ($STRENGTH)",
            "vélo facile, ${text(BIKE_MAX_MIN)} au plus".takeIf { shape.bike > 0 },
            "natation facile".takeIf { shape.swim > 0 },
            "un jour de repos complet",
        )
        return "Semaine de récup : ${parts.joinToString(" ; ")}." +
            (hours?.let { " En tout, environ ${text(it.target)} au lieu de ${text(it.usual)}." } ?: " En tout, environ 30 % de temps en moins.")
    }

    /** Annonces de la semaine [week], courte et détaillée. */
    data class Announcement(val headline: String, val notice: String)

    /** Null si [week] n'est pas une semaine de récup. */
    suspend fun announce(db: CoachDatabase, week: FrameWeekEntity, shape: WeekShape): Announcement? {
        if (!week.deload) return null
        val hours = hours(db, db.frames().weeks(week.frameId), LocalDate.parse(week.weekStart))
        return Announcement(headline(hours), notice(week, shape, hours))
    }

    private fun quarter(minutes: Double): Int = (minutes / 15).roundToInt() * 15

    fun text(minutes: Int): String = Durations.short(minutes, zeroMinutes = false)
}
