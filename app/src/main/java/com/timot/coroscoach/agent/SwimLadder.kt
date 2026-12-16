package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.SwimSessionEntity
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlin.math.roundToInt

/**
 * Progression de la natation (complément de la course), calculée par l'app sans IA : six étapes, une par modèle
 * « Natation S1 » à « Natation S6 » de la bibliothèque COROS, deux séances par semaine. L'étape monte quand la semaine
 * passée compte deux séances et que la plus longue distance nagée sans pause atteint la série principale de l'étape ;
 * elle redescend d'un cran après deux semaines sans natation. S6 sert ensuite d'entretien.
 * Rejouée semaine par semaine depuis la première séance : rien à garder.
 */
object SwimLadder {
    data class Step(val n: Int, val main: String, val mainM: Int) {
        val template: String get() = "Natation S$n"
    }

    data class Done(val date: LocalDate, val longestContinuousM: Double, val poolLengthM: Double? = null)

    fun done(s: SwimSessionEntity) = Done(LocalDate.parse(s.date), s.longestContinuousM, s.poolLengthM)

    /**
     * Série principale ramenée au bassin [poolM] : arrondie à la longueur la plus proche (60 m = 3 longueurs de 20 m,
     * 2 de 25 m), une au moins. Bassin inconnu : telle quelle.
     */
    fun mainM(step: Step, poolM: Double?): Int {
        val pool = poolM?.takeIf { it > 0 } ?: return step.mainM
        return (maxOf(1, (step.mainM / pool).roundToInt()) * pool).roundToInt()
    }

    /** Série principale tenue dans la séance [d] (demi-mètre de marge pour les bassins non entiers). */
    fun holds(d: Done, step: Step): Boolean = d.longestContinuousM >= mainM(step, d.poolLengthM) - 0.5

    val STEPS = listOf(
        Step(1, "6 × 60 m", 60),
        Step(2, "8 × 60 m", 60),
        Step(3, "4 × 100 m", 100),
        Step(4, "5 × 100 m", 100),
        Step(5, "2 × 200 m", 200),
        Step(6, "3 × 200 m", 200),
    )

    const val PER_WEEK = 2
    private const val IDLE_WEEKS = 2
    private const val MAX_WEEKS = 26L
    private const val RECENT_DAYS = 28L

    private fun monday(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /** Étape de la semaine du lundi [weekStart], d'après les séances faites avant cette semaine. */
    fun step(sessions: List<Done>, weekStart: LocalDate): Step {
        val before = sessions.filter { it.date < weekStart }
        val first = before.minOfOrNull { it.date } ?: return STEPS.first()
        var week = maxOf(monday(first), weekStart.minusWeeks(MAX_WEEKS))
        var n = 1
        var idle = 0
        while (week < weekStart) {
            val end = week.plusDays(7)
            val inWeek = before.filter { it.date >= week && it.date < end }
            if (inWeek.isEmpty()) {
                idle++
                if (idle >= IDLE_WEEKS) {
                    n = maxOf(1, n - 1)
                    idle = 0
                }
            } else {
                idle = 0
                if (inWeek.size >= PER_WEEK && inWeek.any { holds(it, STEPS[n - 1]) }) n = minOf(STEPS.size, n + 1)
            }
            week = end
        }
        return STEPS[n - 1]
    }

    /** Les deux jours de la semaine où l'athlète nage le plus souvent (4 dernières semaines), du lundi au dimanche. */
    fun habitualDays(sessions: List<Done>, weekStart: LocalDate): List<DayOfWeek> =
        sessions.filter { it.date < weekStart && it.date >= weekStart.minusDays(RECENT_DAYS) }
            .groupingBy { it.date.dayOfWeek }.eachCount()
            .entries.sortedWith(compareByDescending<Map.Entry<DayOfWeek, Int>> { it.value }.thenBy { it.key })
            .take(PER_WEEK).map { it.key }.sorted()

    private val DAY_FR = mapOf(
        DayOfWeek.MONDAY to "lun.", DayOfWeek.TUESDAY to "mar.", DayOfWeek.WEDNESDAY to "mer.", DayOfWeek.THURSDAY to "jeu.",
        DayOfWeek.FRIDAY to "ven.", DayOfWeek.SATURDAY to "sam.", DayOfWeek.SUNDAY to "dim.",
    )

    /**
     * Ligne du brief de la semaine ; null si l'athlète n'a pas nagé depuis 4 semaines (rien à planifier). [recovery] :
     * semaine de récup, on reste à l'étape de la semaine d'avant même si elle vient d'être validée.
     */
    fun briefLine(sessions: List<Done>, weekStart: LocalDate, perWeek: Int? = null, recovery: Boolean = false): String? {
        // Sans réglage : rien à planifier si l'athlète n'a pas nagé depuis 4 semaines. Avec la semaine type : son nombre
        // de séances (0 = pas de natation), même sans natation récente (reprise à l'étape calculée).
        if (perWeek != null && perWeek <= 0) return null
        if (perWeek == null && sessions.none { it.date < weekStart && it.date >= weekStart.minusDays(RECENT_DAYS) }) return null
        val count = perWeek ?: PER_WEEK
        val reached = step(sessions, weekStart)
        val s = if (recovery) minOf(reached, step(sessions, weekStart.minusWeeks(1)), compareBy { it.n }) else reached
        val days = habitualDays(sessions, weekStart).take(count).joinToString(" et ") { DAY_FR.getValue(it) }
        val next = STEPS.getOrNull(s.n)
        return buildString {
            append("Natation (complément, jamais une séance clé) : $count séance${if (count > 1) "s" else ""} cette semaine avec le modèle « ${s.template} » de la bibliothèque COROS ")
            append("(queryWorkoutLibrary, puis scheduleWorkout)")
            if (days.isNotEmpty()) append(", de préférence $days (jours habituels)")
            append(", jamais la veille d'une course A ou B. Course et natation le même jour : autorisé par l'athlète, ne déplace pas une course pour libérer un jour de natation. Une natation déjà au calendrier cette semaine compte : ne la double pas. ")
            append("Modèle absent de la bibliothèque : n'invente pas de séance, dis-le à l'athlète. ")
            append("Étape ${s.n}/${STEPS.size}, série principale ${s.main}")
            append(
                if (recovery) " ; semaine de récup : nage facile, l'étape suivante attendra la semaine d'après."
                else if (next != null) " ; étape suivante après $PER_WEEK séances dans la semaine et ${s.mainM} m nagés sans pause (calcul de l'app)."
                else " ; dernière étape, en entretien.",
            )
        }
    }
}
