package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityDetailEntity
import com.timot.coroscoach.data.db.ActivityDebriefEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.DailyMetricEntity
import com.timot.coroscoach.data.db.StrengthSessionEntity
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Alertes de surcharge calculées sur le téléphone, sans IA :
 * - ratio de charge COROS (aiguë / chronique), alerte au-delà de 1,5 (COROS juge « Optimized » jusque-là) ;
 * - méthode de Foster sur la charge de séance (durée en min × RPE) : charge des 7 derniers jours face à la moyenne
 *   hebdo des 28, monotonie (moyenne / écart type des 7 charges quotidiennes, jours de repos compris) et contrainte
 *   (charge × monotonie) comparée aux 3 semaines précédentes ;
 * - tendance de la VFC : moyenne des 7 dernières nuits face à celle des 28 ;
 * - pic d'une séance de course : distance de plus de 10 % au-dessus de la plus longue des 30 jours précédents, le
 *   facteur le mieux associé aux blessures de surmenage dans une cohorte de 5 200 coureurs (Frandsen 2025, BJSM),
 *   où les ratios de charge, eux, ne l'étaient pas. Ces ratios restent des repères de hausse brutale, pas des seuils.
 * RPE inconnu (séances non débriefées : salle, padel…) : estimé d'après la séance ; pour la muscu, déduit des RPE saisis
 * par série, et les séances saisies dans l'app comptent aussi ([StrengthLoad], choix à valider).
 */
object LoadMonitor {
    enum class Level { CAUTION, ALERT }

    /** [short] : quelques mots pour le bilan en tête de l'écran Suivi. */
    /** Nature du signal : un statut (malade, reprise, voyage) en met certains en sourdine. */
    enum class Kind { RATIO, MONOTONY, STRAIN, HRV, SPIKE }

    data class Signal(val level: Level, val text: String, val short: String = text, val kind: Kind = Kind.RATIO)

    data class Report(
        /** Charge de séance cumulée des 7 derniers jours (min × RPE). */
        val weekLoad: Int,
        /** Moyenne hebdo des 28 derniers jours ; null si l'historique couvre moins de 21 jours. */
        val chronicWeekLoad: Int?,
        val monotony: Double?,
        val strain: Int?,
        /** Contrainte moyenne des 3 semaines précédentes. */
        val previousStrain: Int?,
        val hrv7: Double?,
        val hrv28: Double?,
        val corosRatio: Double?,
        val corosComment: String?,
        /** Part de la charge de la semaine calculée avec un RPE estimé. */
        val estimatedShare: Double,
        val signals: List<Signal>,
        /** Somme des charges COROS des séances sur 7 jours, et moyenne hebdo sur 4 semaines (au moins 21 jours de détails). */
        val corosWeekLoad: Int? = null,
        val corosChronicWeekLoad: Int? = null,
        /** Plus longue sortie de course des 30 derniers jours (km) ; null si l'historique ne couvre pas 30 jours. */
        val longestRun30Km: Double? = null,
    ) {
        val acwr: Double? get() = chronicWeekLoad?.takeIf { it > 0 }?.let { weekLoad.toDouble() / it }
    }

    const val MONOTONY_ALERT = 2.0
    const val STRAIN_RISE = 1.5

    /** Pic de séance : vigilance au-delà de +10 % de la plus longue sortie des 30 jours précédents, alerte au double. */
    const val SPIKE_CAUTION = 1.10
    const val SPIKE_ALERT = 2.0
    const val SPIKE_WINDOW_DAYS = 30L

    private fun isRun(activity: ActivityLogEntity) = DashboardStats.category(activity.sport) == DashboardStats.SportCategory.RUN

    /** Plus longue sortie de course entre [from] et [to] inclus ; null si l'historique commence après [from]. */
    private fun longestRun(runs: List<ActivityLogEntity>, from: LocalDate, to: LocalDate, firstActivity: LocalDate?): Double? {
        if (firstActivity == null || firstActivity.isAfter(from)) return null
        return runs.filter { it.date >= from.toString() && it.date <= to.toString() }.maxOfOrNull { it.distanceKm!! } ?: 0.0
    }

    /** Baisse de VFC retenue : plus d'un demi écart type et au moins 5 % sous la moyenne des 28 nuits. */
    private const val HRV_MIN_DROP = 0.05

    /** RPE retenu pour une séance non débriefée. */
    fun defaultRpe(activity: ActivityLogEntity): Int {
        val category = DashboardStats.category(activity.sport)
        val runOrBike = category.runOrBike
        return when {
            KeySession.matches(activity.title, activity.durationSeconds, runOrBike) -> 7
            runOrBike -> 4
            else -> 5
        }
    }

    data class DayLoad(val date: LocalDate, val load: Double, val estimated: Double)

    /**
     * Charge de séance par jour de [from] à [to] inclus (0 les jours sans séance). [strength] : séances de muscu, pour
     * le RPE déduit des séries et les séances saisies dans l'app ([StrengthLoad]) ; le RPE de [rpe] (débrief) prime.
     */
    fun daily(
        activities: List<ActivityLogEntity>,
        rpe: Map<String, Int>,
        from: LocalDate,
        to: LocalDate,
        strength: List<StrengthSessionEntity> = emptyList(),
    ): List<DayLoad> {
        val known = StrengthLoad.rpeByLabel(strength) + rpe
        val byDate = (activities + StrengthLoad.manualActivities(strength, activities)).groupBy { it.date }
        return generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.map { day ->
            var load = 0.0
            var estimated = 0.0
            byDate[day.toString()].orEmpty().forEach { a ->
                val minutes = (a.durationSeconds ?: return@forEach) / 60.0
                val declared = known[a.labelId]
                val value = minutes * (declared ?: defaultRpe(a))
                load += value
                if (declared == null) estimated += value
            }
            DayLoad(day, load, estimated)
        }.toList()
    }

    private fun monotony(days: List<DayLoad>): Double? {
        if (days.size < 7 || days.none { it.load > 0 }) return null
        val mean = days.map { it.load }.average()
        val sd = sqrt(days.map { (it.load - mean) * (it.load - mean) }.average())
        return if (sd > 0) mean / sd else null
    }

    fun compute(
        metrics: List<DailyMetricEntity>,
        activities: List<ActivityLogEntity>,
        debriefs: List<ActivityDebriefEntity>,
        today: LocalDate,
        /** Détail COROS des séances : charge mesurée par la montre, en complément de Foster (durée × RPE). */
        details: List<ActivityDetailEntity> = emptyList(),
        /** Séances de muscu : RPE déduit des séries et séances saisies dans l'app ([StrengthLoad]). */
        strength: List<StrengthSessionEntity> = emptyList(),
    ): Report {
        val rpe = debriefs.mapNotNull { d -> d.rpe?.let { d.labelId to it } }.toMap()
        // Fenêtres glissantes terminées aujourd'hui : les séances du jour comptent dès qu'elles sont synchronisées.
        val days = daily(activities, rpe, today.minusDays(48), today, strength)
        val week = days.takeLast(7)
        val weekLoad = week.sumOf { it.load }
        val month = days.takeLast(28)
        val firstActivity = (activities.map { it.date } + StrengthLoad.manualActivities(strength, activities).map { it.date }).minOrNull()?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val covered = firstActivity?.let { java.time.temporal.ChronoUnit.DAYS.between(it, today) + 1 } ?: 0
        val chronic = if (covered >= 21) month.sumOf { it.load } / (minOf(covered, 28L) / 7.0) else null
        val monotony = monotony(week)
        val strain = monotony?.let { weekLoad * it }
        val previous = (1..3).mapNotNull { k ->
            val slice = days.subList(days.size - 7 * (k + 1), days.size - 7 * k)
            if (firstActivity == null || slice.first().date.isBefore(firstActivity)) null
            else monotony(slice)?.let { m -> slice.sumOf { it.load } * m }
        }
        val previousStrain = previous.takeIf { it.size >= 2 }?.average()

        val hrvByDate = metrics.associate { it.date to it.hrv }
        fun hrvValues(n: Long) = (0 until n).mapNotNull { hrvByDate[today.minusDays(it).toString()] }
        val last7 = hrvValues(7)
        val last28 = hrvValues(28)
        val hrv7 = last7.takeIf { it.size >= 5 }?.average()
        val hrv28 = last28.takeIf { it.size >= 14 }?.average()

        val latest = metrics.filter { it.loadRatio != null && it.date <= today.toString() }.maxByOrNull { it.date }
            ?.takeIf { it.date >= today.minusDays(2).toString() }
        val estimatedShare = if (weekLoad > 0) week.sumOf { it.estimated } / weekLoad else 0.0
        // Charge COROS par séance : mesurée (FC), sans RPE estimé pour la salle ou le padel.
        val loaded = details.filter { it.corosLoad != null && it.date <= today.toString() }
        val corosWeek = loaded.filter { it.date >= today.minusDays(6).toString() }.sumOf { it.corosLoad!! }.takeIf { loaded.isNotEmpty() }
        val firstDetail = loaded.minOfOrNull { it.date }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val detailDays = firstDetail?.let { java.time.temporal.ChronoUnit.DAYS.between(it, today) + 1 } ?: 0
        val corosChronic = if (detailDays >= 21) {
            loaded.filter { it.date >= today.minusDays(27).toString() }.sumOf { it.corosLoad!! } / (minOf(detailDays, 28L) / 7.0)
        } else null

        // Pic de séance : chaque course des 7 derniers jours face à la plus longue des 30 jours qui la précèdent.
        val runs = activities.filter { isRun(it) && (it.distanceKm ?: 0.0) > 0 }
        val spike = runs.filter { it.date >= today.minusDays(6).toString() && it.date <= today.toString() }.mapNotNull { run ->
            val day = runCatching { LocalDate.parse(run.date) }.getOrNull() ?: return@mapNotNull null
            val reference = longestRun(runs, day.minusDays(SPIKE_WINDOW_DAYS), day.minusDays(1), firstActivity)
                ?.takeIf { it > 0 } ?: return@mapNotNull null
            (run to reference).takeIf { run.distanceKm!! > reference * SPIKE_CAUTION }
        }.maxByOrNull { (run, reference) -> run.distanceKm!! / reference }
        val longest30 = longestRun(runs, today.minusDays(SPIKE_WINDOW_DAYS - 1), today, firstActivity)?.takeIf { it > 0 }

        val signals = buildList {
            spike?.let { (run, reference) ->
                val ratio = run.distanceKm!! / reference
                val day = LocalDate.parse(run.date)
                add(
                    Signal(
                        if (ratio >= SPIKE_ALERT) Level.ALERT else Level.CAUTION,
                        "Sortie de ${run.distanceKm.fr(1)} km le ${day.dayOfMonth}/${day.monthValue} : +${((ratio - 1) * 100).roundToInt()} % " +
                            "au-dessus de ta plus longue des 30 jours précédents (${reference.fr(1)} km)",
                        "pic de séance +${((ratio - 1) * 100).roundToInt()} %",
                        Kind.SPIKE,
                    ),
                )
            }
            latest?.loadRatio?.let { r ->
                if (LoadThresholds.zone(r) == LoadThresholds.Zone.HIGH) add(Signal(Level.ALERT, "Ratio de charge COROS ${r.fr(2)} : charge aiguë très au-dessus de la charge chronique", "ratio de charge ${r.fr(2)}"))
            }
            if (chronic != null && chronic > 0) {
                val acwr = weekLoad / chronic
                when (LoadThresholds.acwr(acwr)) {
                    LoadThresholds.Acwr.ALERT -> add(Signal(Level.ALERT, "Charge des 7 derniers jours à ${acwr.pct()} de ta moyenne sur 4 semaines", "charge +${((acwr - 1) * 100).roundToInt()} %"))
                    LoadThresholds.Acwr.CAUTION -> add(Signal(Level.CAUTION, "Charge des 7 derniers jours à ${acwr.pct()} de ta moyenne sur 4 semaines", "charge +${((acwr - 1) * 100).roundToInt()} %"))
                    else -> Unit
                }
            }
            if (corosWeek != null && corosChronic != null && corosChronic > 0) {
                val r = corosWeek / corosChronic
                val text = "Charge COROS des séances des 7 derniers jours à ${r.pct()} de ta moyenne sur 4 semaines"
                when (LoadThresholds.acwr(r)) {
                    LoadThresholds.Acwr.ALERT -> add(Signal(Level.ALERT, text, "charge COROS +${((r - 1) * 100).roundToInt()} %"))
                    LoadThresholds.Acwr.CAUTION -> add(Signal(Level.CAUTION, text, "charge COROS +${((r - 1) * 100).roundToInt()} %"))
                    else -> Unit
                }
            }
            if (monotony != null && monotony >= MONOTONY_ALERT && week.count { it.load > 0 } >= 4) {
                add(Signal(Level.CAUTION, "Monotonie ${monotony.fr(1)} (Foster) : peu d'écart entre jours durs et faciles", "monotonie ${monotony.fr(1)}", Kind.MONOTONY))
            }
            if (strain != null && previousStrain != null && previousStrain > 0 && strain >= STRAIN_RISE * previousStrain) {
                add(Signal(Level.CAUTION, "Contrainte (Foster) à ${(strain / previousStrain).pct()} des 3 semaines précédentes", "contrainte en hausse", Kind.STRAIN))
            }
            if (hrv7 != null && hrv28 != null) {
                val sd = sqrt(last28.map { (it - hrv28) * (it - hrv28) }.average())
                val drop = (hrv28 - hrv7) / hrv28
                if (drop >= HRV_MIN_DROP && hrv28 - hrv7 > 0.5 * sd) {
                    add(Signal(Level.CAUTION, "VFC en baisse : ${hrv7.roundToInt()} ms sur 7 nuits contre ${hrv28.roundToInt()} sur 28 (−${(drop * 100).roundToInt()} %)", "VFC en baisse", Kind.HRV))
                }
            }
        }
        return Report(
            weekLoad = weekLoad.roundToInt(),
            chronicWeekLoad = chronic?.roundToInt(),
            monotony = monotony,
            strain = strain?.roundToInt(),
            previousStrain = previousStrain?.roundToInt(),
            hrv7 = hrv7,
            hrv28 = hrv28,
            corosRatio = latest?.loadRatio,
            corosComment = latest?.loadComment,
            estimatedShare = estimatedShare,
            signals = signals,
            corosWeekLoad = corosWeek,
            corosChronicWeekLoad = corosChronic?.roundToInt(),
            longestRun30Km = longest30,
        )
    }

    /** Lignes pour la notification du check-in (vide si rien à signaler). */
    /**
     * Signaux gardés selon le statut : après un arrêt (malade, reprise) la charge de fond a fondu et les ratios
     * dépassent 1,5 même avec une reprise modeste (Impellizzeri 2020) ; malade ou en voyage, la VFC baisse pour une
     * raison connue.
     */
    fun forStatus(report: Report, guidance: AthleteStatus.Guidance?): Report {
        guidance ?: return report
        val kept = report.signals.filter { signal ->
            when (signal.kind) {
                Kind.RATIO, Kind.MONOTONY, Kind.STRAIN -> !guidance.muteLoadSignals
                Kind.HRV -> !guidance.mutePhysioAlerts
                // Une sortie plus longue que d'habitude reste un risque, statut ou pas (surtout en reprise).
                Kind.SPIKE -> true
            }
        }
        return report.copy(signals = kept)
    }

    fun notificationLines(report: Report): List<String> = report.signals.map { (if (it.level == Level.ALERT) "Alerte : " else "• ") + it.text }

    /** Bloc pour le contexte du coach : chiffres et signaux. */
    fun describe(report: Report): String = buildString {
        append("Charge de séance (durée × RPE) sur 7 j : ${report.weekLoad}")
        report.chronicWeekLoad?.let { append(" ; moyenne hebdo sur 4 semaines : $it (rapport ${report.acwr?.fr(2) ?: "—"})") }
        report.monotony?.let { append(" ; monotonie ${it.fr(1)}") }
        report.strain?.let { append(" ; contrainte $it") }
        report.previousStrain?.let { append(" (3 semaines précédentes : $it)") }
        append(".")
        if (report.estimatedShare >= 0.05) append(" RPE estimé pour ${(report.estimatedShare * 100).roundToInt()} % de cette charge (séances sans débrief).")
        report.corosRatio?.let { append(" Ratio COROS ${it.fr(2)}" + (report.corosComment?.let { c -> " ($c)" } ?: "") + ".") }
        report.corosWeekLoad?.let { append(" Charge COROS des séances sur 7 j : $it" + (report.corosChronicWeekLoad?.let { c -> " (moyenne hebdo sur 4 semaines : $c)" } ?: "") + ".") }
        if (report.hrv7 != null && report.hrv28 != null) append(" VFC : ${report.hrv7.roundToInt()} ms sur 7 nuits, ${report.hrv28.roundToInt()} sur 28.")
        report.longestRun30Km?.let {
            append(" Plus longue sortie de course sur 30 jours : ${it.fr(1)} km (au-delà de ${(it * SPIKE_CAUTION).fr(1)} km, une sortie devient un pic de séance).")
        }
        if (report.signals.isEmpty()) append("\nAucun signal de surcharge.")
        report.signals.forEach { append("\n- ${if (it.level == Level.ALERT) "ALERTE" else "Vigilance"} : ${it.text}") }
    }


    private fun Double.pct() = "${(this * 100).roundToInt()} %"
}
