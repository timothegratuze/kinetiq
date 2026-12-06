package com.timot.coroscoach.agent

import com.timot.coroscoach.data.SyncMemo
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.runCatchingCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Courses officielles à retrouver dans l'historique COROS (outil find_past_races du coach). L'app relit les fenêtres
 * de 14 jours pas encore lues pour de bon (gardées ensuite pour le Suivi), puis repère sans IA les activités qui
 * ressemblent à une course ([candidates]) ; le coach trie et ajoute celles qui en sont avec add_race.
 */
class RaceFinder(
    private val db: CoachDatabase,
    /** Activités COROS d'une fenêtre (querySportRecords). */
    private val fetch: suspend (DateWindow) -> String?,
    /** Range les activités lues dans le journal local. */
    private val store: suspend (String) -> Unit,
    /** Fenêtres déjà relues, gardées entre deux lancements. */
    private val memo: SyncMemo,
) {
    suspend fun find(since: LocalDate, today: LocalDate = LocalDate.now()): String {
        val from = maxOf(since, today.minusMonths(MAX_MONTHS))
        val outcomes = windows(from, today).filter { !settled(it, memo.windowRead(it), today) }.chunked(PARALLEL).flatMap { chunk ->
            coroutineScope {
                chunk.map { start ->
                    async {
                        val end = minOf(start.plusDays(WINDOW_DAYS - 1), today)
                        val window = DateWindow(-ChronoUnit.DAYS.between(start, today).toInt(), -ChronoUnit.DAYS.between(end, today).toInt())
                        runCatchingCancellable {
                            fetch(window)?.also {
                                store(it)
                                memo.markWindowRead(start, today)
                            }
                        }.isSuccess
                    }
                }.awaitAll()
            }
        }
        val activities = db.metrics().activitiesBetween(from.toString(), today.toString())
        val found = candidates(activities, db.races().all())
        return describe(found, from, today, activities.size, outcomes.count { it }, outcomes.count { !it })
    }

    companion object {
        const val MAX_MONTHS = 36L
        const val MAX_CANDIDATES = 40
        private const val WINDOW_DAYS = 14L
        private const val PARALLEL = 4

        /**
         * Débuts des fenêtres de 14 jours qui couvrent [from] → [today], calées sur des dates fixes (comptées depuis le
         * 1er janvier 1970) : d'un jour à l'autre ce sont les mêmes, et chaque jour est lu par une seule fenêtre.
         */
        fun windows(from: LocalDate, today: LocalDate): List<LocalDate> {
            val first = from.minusDays(Math.floorMod(from.toEpochDay(), WINDOW_DAYS))
            return generateSequence(first) { it.plusDays(WINDOW_DAYS) }.takeWhile { !it.isAfter(today) }.toList()
        }

        /**
         * Fenêtre de [start] lue le [readOn] au plus tôt 3 jours après sa fin (synchro tardive de la montre comprise) : ses
         * activités sont définitives, inutile de la relire, qu'elle en ait ou non. Les fenêtres récentes sont relues.
         */
        fun settled(start: LocalDate, readOn: LocalDate?, today: LocalDate): Boolean {
            val end = start.plusDays(WINDOW_DAYS - 1)
            return readOn != null && !readOn.isBefore(end.plusDays(SyncMemo.SETTLE_DAYS)) && end.isBefore(today)
        }

        /** Distance de course à 2 % près, courue au moins 8 % plus vite que l'allure médiane des sorties. */
        private const val DISTANCE_TOLERANCE = 0.02
        private const val FAST_SHARE = 0.92
        private const val MIN_KM = 2.5

        private val MULTISPORT = Regex("""triathlon|duathlon|aquathlon|multisport|multi-sport|swimrun""", RegexOption.IGNORE_CASE)

        data class Candidate(val activity: ActivityLogEntity, val reason: String)

        private fun pace(a: ActivityLogEntity): Double? {
            val km = a.distanceKm?.takeIf { it >= MIN_KM } ?: return null
            return a.durationSeconds?.let { it / km }
        }

        /**
         * Activités qui ressemblent à une course, de la plus récente à la plus ancienne : nom de course (hors nom COROS
         * par défaut « Ville Course »), triathlon ou multisport, ou distance de course (5, 10, 21,1, 42,2 km) courue
         * nettement plus vite que d'habitude. Les jours déjà dans les courses de l'app (même ignorées) sont écartés.
         */
        fun candidates(activities: List<ActivityLogEntity>, races: List<RaceEntity>): List<Candidate> {
            val known = races.map { it.date }.toSet()
            val runPaces = activities.filter { DashboardStats.category(it.sport) == DashboardStats.SportCategory.RUN }.mapNotNull(::pace).sorted()
            val usual = runPaces.getOrNull(runPaces.size / 2)
            return activities.filter { it.date !in known }.mapNotNull { a ->
                val category = DashboardStats.category(a.sport)
                val title = KeySession.withoutDefaultName(a.title)
                val reason = when {
                    MULTISPORT.containsMatchIn(a.sport) || MULTISPORT.containsMatchIn(title) -> "multisport"
                    category.runOrBike && RaceDetector.isRace(title) -> "nom de course"
                    category == DashboardStats.SportCategory.RUN -> {
                        val km = a.distanceKm
                        val p = pace(a)
                        val standard = km?.let { d -> RaceResults.Standard.entries.firstOrNull { abs(d - it.km) / it.km <= DISTANCE_TOLERANCE } }
                        if (standard != null && p != null && usual != null && p <= usual * FAST_SHARE) {
                            "distance ${standard.label}, allure ${((1 - p / usual) * 100).toInt()} % plus rapide que d'habitude"
                        } else {
                            null
                        }
                    }
                    else -> null
                }
                reason?.let { Candidate(a, it) }
            }.sortedByDescending { it.activity.date }
        }

        /** « 2025-11-16 · Cursa dels Nassos · Outdoor Run · 10,02 km · 41:12 (4:07 /km) · FC 176 · nom de course ». */
        fun line(c: Candidate): String {
            val a = c.activity
            val p = pace(a)?.takeIf { DashboardStats.category(a.sport) == DashboardStats.SportCategory.RUN }?.roundToInt()
            return listOfNotNull(
                a.date,
                a.title,
                a.sport,
                a.distanceKm?.let { "%.2f km".format(Locale.FRENCH, it) },
                a.durationSeconds?.let { RaceResults.format(it) + (p?.let { s -> " (%d:%02d /km)".format(Locale.FRENCH, s / 60, s % 60) } ?: "") },
                a.avgHr?.let { "FC $it" },
                c.reason,
            ).joinToString(" · ")
        }

        fun describe(found: List<Candidate>, from: LocalDate, today: LocalDate, read: Int, fetched: Int, failed: Int): String = buildString {
            append("Activités du $from au $today : $read dans le journal")
            if (fetched > 0) append(" (COROS relu sur $fetched période(s) de 14 jours)")
            if (failed > 0) append(" ; $failed période(s) illisible(s) (COROS indisponible), à relancer plus tard")
            appendLine(". Jours déjà présents dans les courses de l'app écartés.")
            if (found.isEmpty()) {
                append("Aucune activité ne ressemble à une course officielle sur la période.")
                return@buildString
            }
            appendLine("Candidats (${found.size}) :")
            found.take(MAX_CANDIDATES).forEach { appendLine("- ${line(it)}") }
            if (found.size > MAX_CANDIDATES) appendLine("… et ${found.size - MAX_CANDIDATES} autres : réduis la période.")
            append(
                "Ajoute avec add_race celles qui sont des courses officielles (date, nom, distance_km, sport, watch_time = durée ci-dessus) ; " +
                    "pour un triathlon, tri_format. Demande à l'athlète pour les cas douteux, et sa priorité (A, B ou C) s'il ne l'a pas dite.",
            )
        }
    }
}
