package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityDetailEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.DailyMetricEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePriority
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Affûtage avant une course A ou B (sans IA), d'après la méta-analyse de Bosquet et al. (2007) : volume réduit de 41 à
 * 60 %, intensité et fréquence gardées. Volume = temps de course à pied par semaine, fait pour les jours passés et prévu
 * ensuite (durée estimée par COROS), face aux 4 semaines d'avant. Jugé seulement quand le calendrier COROS couvre
 * l'affûtage ; sinon, l'app donne la fourchette à viser.
 *
 * Fenêtre et repère suivent le modèle de la distance ([RaceModels], celui de la charpente) : autant de semaines que son
 * affûtage (5 km 7 jours, 10 km et semi 14, marathon 21), et une borne basse à 10 points sous la réduction moyenne du
 * modèle (5 km −30 %, 10 km −23 %, semi −25 %, marathon −27 %), sans dépasser celle de Bosquet : la référence des
 * 4 semaines d'avant compte souvent une semaine allégée, et l'app ne doit pas juger « trop peu réduit » le plan qu'elle
 * a elle-même tracé. Borne haute de Bosquet (−60 %). Course sans distance connue : 14 jours, −41 à −60 %.
 *
 * Fraîcheur du jour J : charge moyenne des 7 derniers jours face à celle des 42 (même idée que le ratio COROS, en
 * moyennes simples), sur la charge COROS des séances faites et celle annoncée pour les séances prévues, les sports
 * hors plan (muscu, padel) gardant leur rythme des 4 dernières semaines. Donnée seulement si le même calcul retrouve
 * aujourd'hui le ratio COROS (à 0,15 près).
 */
object Taper {
    const val DAYS = 14L
    const val REF_DAYS = 28L

    /** Course prise en compte jusqu'à 4 semaines à l'avance. */
    const val HORIZON_DAYS = 28L
    const val CUT_LOW = 41
    const val CUT_HIGH = 60

    /** Marge sous la réduction moyenne du modèle de la distance, en points. */
    const val MODEL_MARGIN = 10

    /** Historique nécessaire : 42 jours de charge, plus la référence de volume. */
    const val HISTORY_DAYS = 56L
    private const val RATIO_TOLERANCE = 0.15
    private const val SHORT = 7
    private const val LONG = 42
    private val LOAD = Regex("""Load:\s*(\d+)""")
    private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.FRENCH)

    data class Assessment(
        val race: RaceEntity,
        val raceDate: LocalDate,
        val start: LocalDate,
        /** Temps de course hebdomadaire des 4 semaines d'avant (s). */
        val refWeeklySec: Double,
        /** Temps de course hebdomadaire pendant l'affûtage (s), null si le calendrier ne le couvre pas encore. */
        val taperWeeklySec: Double?,
        /** Dernier jour prévu dans le calendrier COROS avant la course. */
        val plannedTo: LocalDate?,
        /** Séances clés faites ou prévues pendant l'affûtage (course exclue). */
        val keySessions: Int,
        val refRunsPerWeek: Double,
        val taperRunsPerWeek: Double?,
        val ratioToday: Double?,
        val ratioRace: Double?,
        /** Repère de réduction du volume, en % ([rule]). */
        val cutLow: Int = CUT_LOW,
        val cutHigh: Int = CUT_HIGH,
        /** Distance du modèle qui fixe fenêtre et repère (« 5 km »), null sans distance connue. */
        val model: String? = null,
    ) {
        val cutPct: Int? get() = taperWeeklySec?.takeIf { refWeeklySec > 0 }?.let { ((1 - it / refWeeklySec) * 100).roundToInt() }
        val complete: Boolean get() = cutPct != null

        /** Durée de la fenêtre d'affûtage, en jours (course exclue). */
        val days: Long get() = ChronoUnit.DAYS.between(start, raceDate)

        /** Hors repère : volume trop peu ou trop réduit, ou plus aucune séance d'intensité. */
        val offTrack: Boolean get() = cutPct?.let { it < cutLow || it > cutHigh || keySessions == 0 } ?: false
        val key: String get() = "taper:${race.id}:${race.date}"
    }

    /** Fenêtre (jours avant la course) et repère de réduction (%) d'une course ; [model] null sans distance connue. */
    data class Rule(val days: Long, val cutLow: Int, val cutHigh: Int, val model: String?)

    fun rule(race: RaceEntity): Rule {
        val km = RaceHistory.km(race)?.takeIf { it > 0 } ?: return Rule(DAYS, CUT_LOW, CUT_HIGH, null)
        val model = RaceModels.of(RaceModels.Distance.nearest(km).first)
        // En pour mille d'abord : (1 − 0,675) × 100 donne 32,4999… en virgule flottante, arrondi à 32 au lieu de 33.
        val modelCut = ((1000 - (model.taper.average() * 1000).roundToInt()) / 10.0).roundToInt()
        return Rule(model.taper.size * 7L, minOf(CUT_LOW, modelCut - MODEL_MARGIN), CUT_HIGH, model.distance.label)
    }

    private fun date(iso: String?): LocalDate? = iso?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    private fun isRunRace(race: RaceEntity) = listOf("bike", "vélo", "cycl").none { race.sport.contains(it, true) }

    /** Course A ou B à courir pour le temps, dans les 4 semaines. */
    fun eligible(race: RaceEntity, today: LocalDate): Boolean =
        !race.dismissed && (race.priority == RacePriority.A || race.priority == RacePriority.B) && isRunRace(race) && !GoalSuggestion.isCasual(race) &&
            date(race.date)?.let { it.isAfter(today) && !it.isAfter(today.plusDays(HORIZON_DAYS)) } == true

    fun target(races: List<RaceEntity>, today: LocalDate): RaceEntity? = races.filter { eligible(it, today) }.minByOrNull { it.date }

    private fun isRun(a: ActivityLogEntity) = DashboardStats.category(a.sport) == DashboardStats.SportCategory.RUN

    private fun isRunRow(r: PlanRow) = PlanView.category(r) == DashboardStats.SportCategory.RUN

    private class Day(val seconds: Double, val runs: Int, val keys: Int)

    /** Temps de course d'un jour : fait avant aujourd'hui (et aujourd'hui si déjà couru), prévu ensuite. */
    private fun day(d: LocalDate, today: LocalDate, activities: List<ActivityLogEntity>, plan: List<PlanRow>): Day {
        val done = activities.filter { it.date == d.toString() && isRun(it) }
        if (d.isBefore(today) || (d == today && done.isNotEmpty())) {
            return Day(done.sumOf { (it.durationSeconds ?: 0).toDouble() }, done.size, done.count { KeySession.matches(it.title, it.durationSeconds, runOrBike = true) })
        }
        val rows = plan.filter { it.isoDate == d.toString() && isRunRow(it) }
        return Day(rows.sumOf { (KeyWeather.estimatedSeconds(it) ?: 0).toDouble() }, rows.size, rows.count { PlanView.isKey(it) })
    }

    private fun days(from: LocalDate, to: LocalDate): List<LocalDate> =
        generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.toList()

    /** Chaque semaine qui touche l'avenir a au moins une séance prévue : le calendrier couvre la période. */
    private fun covered(from: LocalDate, to: LocalDate, today: LocalDate, plan: List<PlanRow>): Boolean =
        days(from, to).chunked(7).all { week ->
            val future = week.filter { !it.isBefore(today) }
            future.isEmpty() || plan.any { r -> date(r.isoDate)?.let { it in future } == true }
        }

    fun assess(
        race: RaceEntity,
        plan: List<PlanRow>,
        activities: List<ActivityLogEntity>,
        details: List<ActivityDetailEntity>,
        metrics: List<DailyMetricEntity>,
        today: LocalDate,
    ): Assessment? {
        val raceDate = date(race.date) ?: return null
        val rule = rule(race)
        val start = raceDate.minusDays(rule.days)
        val end = raceDate.minusDays(1)
        val before = plan.filter { r -> date(r.isoDate)?.let { it.isBefore(raceDate) } == true }
        fun sum(from: LocalDate, to: LocalDate) = days(from, to).map { day(it, today, activities, before) }

        // Référence : les 4 semaines avant l'affûtage, sinon (calendrier pas encore rempli) les 4 dernières semaines faites.
        val refFrom = start.minusDays(REF_DAYS)
        val ref = if (covered(refFrom, start.minusDays(1), today, before)) sum(refFrom, start.minusDays(1)) else sum(today.minusDays(REF_DAYS), today.minusDays(1))
        val refWeekly = ref.sumOf { it.seconds } / (REF_DAYS / 7.0)
        if (refWeekly <= 0) return null
        val taper = sum(start, end)
        val complete = covered(start, end, today, before)
        val weeks = rule.days / 7.0
        val ratios = if (complete) ratios(raceDate, today, activities, details, metrics, before) else null
        return Assessment(
            race = race,
            raceDate = raceDate,
            start = start,
            refWeeklySec = refWeekly,
            taperWeeklySec = if (complete) taper.sumOf { it.seconds } / weeks else null,
            plannedTo = before.mapNotNull { date(it.isoDate) }.maxOrNull(),
            keySessions = taper.sumOf { it.keys },
            refRunsPerWeek = ref.sumOf { it.runs } / (REF_DAYS / 7.0),
            taperRunsPerWeek = if (complete) taper.sumOf { it.runs } / weeks else null,
            ratioToday = ratios?.first,
            ratioRace = ratios?.second,
            cutLow = rule.cutLow,
            cutHigh = rule.cutHigh,
            model = rule.model,
        )
    }

    /** Ratio 7 j / 42 j aujourd'hui (fait) et le jour J (fait puis prévu) ; null si le calcul ne retrouve pas COROS. */
    private fun ratios(
        raceDate: LocalDate,
        today: LocalDate,
        activities: List<ActivityLogEntity>,
        details: List<ActivityDetailEntity>,
        metrics: List<DailyMetricEntity>,
        plan: List<PlanRow>,
    ): Pair<Double, Double>? {
        val corosRatio = metrics.filter { it.loadRatio != null && it.date <= today.toString() }.maxByOrNull { it.date }?.loadRatio ?: return null
        if (activities.none { it.date <= today.minusDays(LONG.toLong()).toString() }) return null
        val loads = details.associate { it.labelId to it.corosLoad }
        // Séance sans charge COROS lue : estimée d'après la charge par minute des séances du même sport.
        val rates = activities.mapNotNull { a ->
            val load = loads[a.labelId] ?: return@mapNotNull null
            val s = a.durationSeconds?.takeIf { it > 0 } ?: return@mapNotNull null
            DashboardStats.category(a.sport) to load.toDouble() / s
        }.groupBy({ it.first }, { it.second }).mapValues { (_, v) -> v.sorted()[v.size / 2] }
        val window = activities.filter { it.date >= today.minusDays(LONG.toLong()).toString() && it.date < today.toString() }
        if (window.count { loads[it.labelId] != null } < window.size * 0.8) return null
        fun load(a: ActivityLogEntity): Double =
            loads[a.labelId]?.toDouble() ?: ((a.durationSeconds ?: 0) * (rates[DashboardStats.category(a.sport)] ?: 0.0))
        fun done(d: LocalDate) = activities.filter { it.date == d.toString() }.sumOf { load(it) }

        // Sports hors plan (muscu, padel…) au rythme des 4 dernières semaines, sauf s'ils sont eux aussi au calendrier.
        val future = plan.filter { r -> date(r.isoDate)?.let { !it.isBefore(today) } == true }
        val otherPlanned = future.any { PlanView.category(it) !in setOf(DashboardStats.SportCategory.RUN, DashboardStats.SportCategory.BIKE) }
        val other = if (otherPlanned) 0.0 else activities.filter {
            it.date >= today.minusDays(REF_DAYS).toString() && it.date < today.toString() &&
                DashboardStats.category(it.sport) !in setOf(DashboardStats.SportCategory.RUN, DashboardStats.SportCategory.BIKE)
        }.sumOf { load(it) } / REF_DAYS
        val runRate = rates[DashboardStats.SportCategory.RUN] ?: 0.0
        fun planned(d: LocalDate): Double = future.filter { it.isoDate == d.toString() }.sumOf { r ->
            LOAD.find(r.details)?.groupValues?.get(1)?.toDouble() ?: ((KeyWeather.estimatedSeconds(r) ?: 0) * runRate)
        } + other

        fun share(endExclusive: LocalDate, value: (LocalDate) -> Double): Double? {
            val all = (1..LONG).map { value(endExclusive.minusDays(it.toLong())) }
            val long = all.sum() / LONG
            return if (long <= 0) null else (all.take(SHORT).sum() / SHORT) / long
        }
        val now = share(today) { done(it) } ?: return null
        if (abs(now - corosRatio) > RATIO_TOLERANCE) return null
        val race = share(raceDate) { d -> if (d.isBefore(today)) done(d) else planned(d) } ?: return null
        return now to race
    }

    private fun hm(seconds: Double) = DashboardStats.hm(seconds / 60).replace(" h 00", " h")

    private fun twoDigits(v: Double) = String.format(Locale.FRENCH, "%.2f", v)

    private fun perWeek(v: Double) = String.format(Locale.FRENCH, "%.1f", v)

    /** Variation du volume : « −42 % », ou « +11 % » s'il augmente. */
    fun change(cutPct: Int): String = if (cutPct >= 0) "−$cutPct %" else "+${-cutPct} %"

    fun window(a: Assessment) = "du ${a.start.format(DAY)} au ${a.raceDate.minusDays(1).format(DAY)}"

    fun verdict(a: Assessment): String? {
        val cut = a.cutPct ?: return null
        return when {
            cut < 0 -> "volume en hausse au lieu de baisser"
            cut < a.cutLow -> "moins réduit que le repère"
            cut > a.cutHigh -> "plus réduit que le repère"
            else -> "dans le repère"
        }
    }

    /** « repère −30 à −60 % pour un 5 km », ou celui de Bosquet sans distance connue. */
    fun band(a: Assessment): String = "repère −${a.cutLow} à −${a.cutHigh} %" + (a.model?.let { " pour un $it" } ?: ", Bosquet 2007")

    /** Écran Courses, notification et contexte du coach. */
    fun describe(a: Assessment, today: LocalDate): String = buildString {
        append("Affûtage pour ${a.race.name} (${a.raceDate.format(DAY)}, dans ${ChronoUnit.DAYS.between(today, a.raceDate)} jours), ${window(a)} : ")
        val cut = a.cutPct
        if (cut == null || a.taperWeeklySec == null) {
            append(
                "viser environ ${hm(a.refWeeklySec * (100 - a.cutHigh) / 100)} à ${hm(a.refWeeklySec * (100 - a.cutLow) / 100)} de course par semaine " +
                    "(−${a.cutLow} à −${a.cutHigh} % de tes ${hm(a.refWeeklySec)} habituelles${a.model?.let { ", repère pour un $it" }.orEmpty()}), " +
                    "en gardant l'intensité et le nombre de sorties (Bosquet 2007).",
            )
            append(a.plannedTo?.let { " Calendrier COROS rempli jusqu'au ${it.format(DAY)} : la suite n'est pas encore prévue." } ?: " Rien n'est encore prévu dans le calendrier COROS.")
            return@buildString
        }
        append("${hm(a.taperWeeklySec)} de course par semaine contre ${hm(a.refWeeklySec)} avant, soit ${change(cut)} (${band(a)}) : ${verdict(a)}.")
        append(
            if (a.keySessions == 0) " Aucune séance d'intensité : le repère est de la garder (séances courtes à allure de course)."
            else " Intensité : ${a.keySessions} séance(s) clé(s), à garder.",
        )
        a.taperRunsPerWeek?.let { append(" Sorties : ${perWeek(a.refRunsPerWeek)} → ${perWeek(it)} par semaine.") }
        if (a.ratioRace != null && a.ratioToday != null) {
            append(" Charge estimée le jour J : ratio 7 j / 42 j de ${twoDigits(a.ratioRace)} (aujourd'hui ${twoDigits(a.ratioToday)}) ; sous 1, la fatigue récente est sous ta charge habituelle.")
        }
    }

    /** Message prérempli pour le coach (modifiable ; rien n'est envoyé sans validation). */
    fun draft(a: Assessment, today: LocalDate): String =
        "Mon affûtage sort du repère :\n${describe(a, today)}\n" +
            "Ajuste les séances prévues ${window(a)} : volume réduit de ${a.cutLow} à ${a.cutHigh} % par rapport à avant, intensité et nombre de sorties gardés, " +
            "sans toucher à la course. COROS ne permet pas de supprimer une séance : transforme celles qui sont en trop."
}
