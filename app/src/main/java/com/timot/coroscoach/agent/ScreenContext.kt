package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityDebriefEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.DailyMetricEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePredictionEntity
import com.timot.coroscoach.data.db.StrengthSessionEntity
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Données de l'écran d'où l'athlète pose sa question (pastille « Coach ») : ce qu'il a sous les yeux, joint au contexte
 * du coach pour toute la discussion. Calculé sur le téléphone, sans appel réseau.
 */
object ScreenContext {
    private const val MAX_PLAN_ROWS = 40
    private val DAY = DateTimeFormatter.ofPattern("dd/MM")

    /**
     * [swimPace] : durée des natations comme à l'écran ([PlanView.seconds]). [reason] : raison donnée à la proposition de la
     * séance, si elle a été écrite par le coach ou Argon.
     */
    fun plan(rows: List<PlanRow>, swimPace: Int? = null, reason: (PlanRow) -> String? = { null }): String = buildString {
        appendLine("Écran Plan : calendrier COROS des 4 prochaines semaines, lu à l'instant.")
        if (rows.isEmpty()) appendLine("(calendrier vide ou illisible)")
        rows.take(MAX_PLAN_ROWS).forEach { r ->
            append("- ${r.date ?: r.isoDate ?: "?"} · ${r.title}")
            if (r.details.isNotBlank()) append(" · ${r.details}")
            PlanView.swimNote(r, swimPace)?.let { append(" ($it)") }
            reason(r)?.let { append(" · pourquoi : $it") }
            appendLine()
        }
    }.trim()

    fun races(races: List<RaceEntity>, today: LocalDate, check: PredictionCheck.Report? = null): String = buildString {
        appendLine("Écran Courses.")
        val upcoming = races.filter { !it.dismissed && it.date >= today.toString() }
        if (upcoming.isEmpty()) appendLine("Aucune course à venir.")
        upcoming.forEach { appendLine("- ${RaceDetector.describe(it, today)}") }
        check?.let(PredictionCheck::describe)?.let { appendLine("Prédictions face aux résultats : $it") }
    }.trim()

    /** Courses › Passées : records, meilleure performance et courses passées avec leurs équivalences. */
    fun history(races: List<RaceEntity>, today: LocalDate, exponent: Double?): String = buildString {
        appendLine("Écran Courses › Passées (temps officiel, sinon montre ; équivalences sur les autres distances).")
        RaceHistory.describe(races, exponent, today)?.let { appendLine(it) }
        val entries = RaceHistory.entries(races, today)
        if (entries.isEmpty()) appendLine("Aucune course passée enregistrée.")
        entries.take(HISTORY_LINES).forEach { race ->
            val equivalence = RaceHistory.equivalenceText(race, exponent ?: GoalSuggestion.RIEGEL)
            appendLine("- ${RaceDetector.describe(race, today)}" + (equivalence?.let { " · $it" } ?: ""))
        }
        if (entries.size > HISTORY_LINES) appendLine("… et ${entries.size - HISTORY_LINES} plus anciennes.")
    }.trim()

    private const val HISTORY_LINES = 15

    fun profile(): String = "Écran Moi : profil athlète et mémoire du coach (détaillés plus bas dans le contexte)."

    private fun header(tab: String, weeks: Int) = "Écran Suivi, onglet $tab ($weeks semaines), tel que l'athlète le voit :"

    /** [limiter] : carte « Point à travailler » ([Limiter.describe]). */
    fun form(weeks: Int, predictions: List<RacePredictionEntity>, races: List<RaceEntity>, today: LocalDate, limiter: String? = null, year: String? = null): String = buildString {
        appendLine(header("Forme", weeks))
        val trajectory = Trajectory.compute(predictions, races, today)
        trajectory?.let { appendLine("Trajectoire ${it.race.name} : ${Trajectory.describe(it)}") }
        if (trajectory == null && Trajectory.target(races, today) == null) {
            Trajectory.trend(predictions, Trajectory.DEFAULT_STANDARD)?.let { appendLine("Sans course A ou B à venir : ${Trajectory.describe(it)}") }
        }
        limiter?.let { appendLine("Point à travailler : $it") }
        year?.let { appendLine(it) }
    }.trim()

    fun runningForm(forms: List<com.timot.coroscoach.data.db.RunningFormEntity>, today: LocalDate): String =
        header("Foulée", RunningForm.HISTORY_WEEKS.toInt()) + "\n" + RunningForm.describe(forms, today)

    fun load(
        weeks: Int,
        metrics: List<DailyMetricEntity>,
        activities: List<ActivityLogEntity>,
        debriefs: List<ActivityDebriefEntity>,
        today: LocalDate,
        intensity: String? = null,
        strength: List<StrengthSessionEntity> = emptyList(),
    ): String = buildString {
        appendLine(header("Charge", weeks))
        appendLine(DashboardText.loadVerdict(metrics))
        intensity?.let { appendLine("Intensité des courses : $it") }
        appendLine(DashboardText.ratioVerdict(metrics.filter { it.loadRatio != null && it.date <= today.toString() }.maxByOrNull { it.date }?.loadRatio))
        appendLine(LoadMonitor.describe(LoadMonitor.compute(metrics, activities, debriefs, today, strength = strength)))
        appendLine("Charge COROS des 14 derniers jours (court terme / long terme / ratio) :")
        metrics.filter { it.shortLoad != null && it.date > today.minusDays(14).toString() && it.date <= today.toString() }
            .sortedBy { it.date }
            .forEach { m -> appendLine("- ${m.date} : ${m.shortLoad} / ${m.longLoad ?: "—"} / ${m.loadRatio?.let { String.format(Locale.FRENCH, "%.2f", it) } ?: "—"}") }
    }.trim()

    fun recovery(weeks: Int, metrics: List<DailyMetricEntity>, today: LocalDate): String = buildString {
        appendLine(header("Récup", weeks))
        appendLine(DashboardText.hrvVerdict(metrics, today))
        appendLine(DashboardText.sleepVerdict(metrics, today))
        appendLine(DashboardText.restingHrVerdict(metrics, today))
        appendLine("7 dernières nuits :")
        // Un jour repris de l'historique COROS n'a que la charge : rien à dire de sa nuit.
        metrics.filter { it.date > today.minusDays(7).toString() && it.date <= today.toString() }
            .filter { it.hrv != null || it.sleepMinutes != null || it.restingHr != null }.sortedBy { it.date }.forEach { m ->
            appendLine(
                "- ${m.date} : " + listOfNotNull(
                    m.hrv?.let { v -> "VFC $v ms" + if (m.hrvLow != null && m.hrvHigh != null) " (plage ${m.hrvLow}–${m.hrvHigh})" else "" },
                    m.sleepMinutes?.let { "sommeil ${DashboardStats.hm(it.toDouble())}" + (m.sleepScore?.let { s -> " (score $s)" } ?: "") },
                    m.restingHr?.let { "FC repos $it" },
                ).joinToString(", "),
            )
        }
    }.trim()

    fun volume(
        weeks: Int,
        activities: List<ActivityLogEntity>,
        strength: List<StrengthSessionEntity>,
        today: LocalDate,
        swims: List<com.timot.coroscoach.data.db.SwimSessionEntity> = emptyList(),
    ): String = buildString {
        appendLine(header("Volume", weeks))
        val weekly = DashboardStats.weeklyVolume(activities, weeks, today)
        appendLine(DashboardText.volumeVerdict(weekly.map { (start, hours) -> start to hours.values.sum() }))
        weekly.forEach { (start, hours) ->
            val parts = hours.filterValues { it > 0 }.map { (c, h) -> "${c.label.lowercase()} ${DashboardStats.hm(h * 60)}" }
            appendLine("- semaine du ${start.format(DAY)} : " + parts.ifEmpty { listOf("rien") }.joinToString(", "))
        }
        val since = DashboardStats.weekStart(today).minusWeeks((weeks - 1).toLong()).toString()
        val sessions = strength.filter { it.date >= since }
        if (sessions.isNotEmpty()) {
            val split = StrengthParser.byMuscle(sessions)
            appendLine("Muscu : ${sessions.size} séance(s), séries par muscle sur la période : " + split.muscles.joinToString(", ") { "${it.group.label} ${it.sets}" })
        }
        val pool = swims.filter { it.date >= since }
        if (pool.isNotEmpty()) {
            val step = SwimLadder.step(swims.map { SwimLadder.done(it) }, DashboardStats.weekStart(today))
            appendLine("Natation : ${DashboardText.swolfVerdict(SwimStats.swolfSessions(pool).map { it.swolfCrawl!! })} ${DashboardText.continuousVerdict(pool.sortedBy { it.date }.map { it.longestContinuousM }, SwimLadder.mainM(step, pool.maxBy { it.date }.poolLengthM))} Étape ${step.n}/${SwimLadder.STEPS.size} (${step.main}).")
            pool.sortedBy { it.date }.forEach { appendLine("- " + SwimStats.line(it, null)) }
        }
    }.trim()
}
