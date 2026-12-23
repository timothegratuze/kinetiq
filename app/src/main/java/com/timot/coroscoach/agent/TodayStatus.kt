package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.DailyCheckEntity
import com.timot.coroscoach.data.db.DailyCheckStatus
import com.timot.coroscoach.data.db.DailyMetricEntity
import com.timot.coroscoach.data.db.Feeling
import com.timot.coroscoach.data.db.WellnessEntity
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Écran Aujourd'hui (inspiré d'Oura) : trois anneaux tirés des valeurs COROS (récupération %, score de sommeil, ratio de
 * charge ; pas de score maison), une phrase d'état, et les contributeurs du jour avec un statut. Sans IA.
 */
object TodayStatus {
    enum class Domain { RECOVERY, SLEEP, LOAD }

    enum class Status(val label: String) { OPTIMAL("Optimal"), FAIR("Correct"), ATTENTION("À surveiller"), UNKNOWN("—") }

    /** [fraction] : remplissage de l'anneau (0 à 1), null si la valeur manque. */
    data class Ring(val label: String, val display: String, val fraction: Float?, val domain: Domain, val caption: String?) {
        /** Lu par TalkBack en une fois : la valeur avec ce qu'elle mesure, jamais un tiret seul. */
        val spoken: String get() = listOfNotNull("$label : ${if (fraction == null) "pas de donnée" else display}", caption).joinToString(", ")
    }

    /** [domain] : domaine déjà montré en tête de l'accueil (tuile), pour ne pas répéter la même valeur dessous. */
    data class Contributor(val label: String, val value: String, val status: Status, val note: String? = null, val domain: Domain? = null)

    data class Today(val rings: List<Ring>, val headline: String, val detail: String?, val workouts: List<String>, val contributors: List<Contributor>)

    private val RECOVERY = Regex("""Récup (\d+) %""")


    fun build(
        check: DailyCheckEntity?,
        wellness: WellnessEntity?,
        metrics: List<DailyMetricEntity>,
        load: LoadMonitor.Report,
        today: LocalDate,
        /** Dernière récup lue aujourd'hui (elle bouge dans la journée) ; sinon celle du check-in. */
        latestRecovery: Int? = null,
    ): Today {
        val sorted = metrics.sortedBy { it.date }
        val night = sorted.lastOrNull { it.date == today.toString() }
        val previous = sorted.filter { it.date < today.toString() && it.date >= today.minusDays(7).toString() }
        val recovery = latestRecovery ?: check?.summary?.let { RECOVERY.find(it)?.groupValues?.get(1)?.toIntOrNull() }
        val ratio = load.corosRatio

        val rings = listOf(
            Ring("Récup", recovery?.toString() ?: "—", recovery?.let { it / 100f }, Domain.RECOVERY, recovery?.let { recoveryWord(it) }),
            night?.sleepScore?.let { Ring("Sommeil", "$it", it / 100f, Domain.SLEEP, night.sleepMinutes?.let { m -> DashboardStats.hm(m.toDouble()) }) }
                ?: night?.sleepMinutes?.let { Ring("Sommeil", DashboardStats.hm(it.toDouble()), (it / 480f).coerceAtMost(1f), Domain.SLEEP, null) }
                ?: Ring("Sommeil", "—", null, Domain.SLEEP, null),
            Ring("Charge", ratio?.fr(2) ?: "—", ratio?.let { (it / 2).toFloat().coerceIn(0f, 1f) }, Domain.LOAD, ratio?.let { ratioWord(it) }),
        )

        val contributors = listOf(hrv(night), restingHr(night, previous), sleep(night), loadContributor(load), feeling(wellness))

        val workouts = check?.todayWorkouts?.lines()?.filter { it.isNotBlank() }.orEmpty()
        val alerts = check?.alerts?.lines()?.filter { it.isNotBlank() }.orEmpty()
        val loadAlert = load.signals.firstOrNull { it.level == LoadMonitor.Level.ALERT }
        val (headline, detail) = when {
            check == null -> "Check-in à venir" to "Les données de la nuit arrivent avec le check-in du matin."
            check.summary.contains(Readiness.NIGHT_MISSING) -> "Nuit pas encore dans COROS" to "Synchronise la montre dans l'app COROS, puis tire l'accueil vers le bas."
            feelingOf(wellness) == Feeling.BAD ->
                "Fatigue ou douleur signalée" to if (check.status == DailyCheckStatus.COACH) "Le coach a regardé ta séance du jour." else "Allège ou demande l'avis du coach."
            alerts.isNotEmpty() -> "Récupération à surveiller" to alerts.first()
            loadAlert != null -> "Charge élevée" to loadAlert.text
            check.status == DailyCheckStatus.AWAITING -> "Comment te sens-tu ?" to "Indique ton ressenti pour le feu vert de la séance."
            workouts.isEmpty() -> "Jour de repos" to "Rien de prévu aujourd'hui : récupère bien."
            feelingOf(wellness) == Feeling.OK -> "Feu vert, reste à l'écoute" to "Échauffement progressif ; lève le pied si les sensations ne viennent pas."
            else -> "Prêt pour ta séance" to null
        }
        return Today(rings, headline, detail, workouts, contributors)
    }

    private fun recoveryWord(pct: Int) = when {
        pct >= 67 -> "élevée"
        pct >= 34 -> "moyenne"
        else -> "basse"
    }

    /** Mot du ratio de charge, le même sur l'accueil et dans Suivi. */
    fun ratioWord(r: Double) = when (LoadThresholds.zone(r)) {
        LoadThresholds.Zone.LOW -> "légère"
        LoadThresholds.Zone.OPTIMAL -> "optimale"
        LoadThresholds.Zone.HIGH -> "élevée"
    }

    private fun hrv(night: DailyMetricEntity?): Contributor {
        val v = night?.hrv ?: return Contributor("VFC (nuit)", "—", Status.UNKNOWN)
        val low = night.hrvLow
        val high = night.hrvHigh
        val status = when {
            low == null || high == null -> Status.UNKNOWN
            v < low -> Status.ATTENTION
            v > high -> Status.FAIR
            else -> Status.OPTIMAL
        }
        return Contributor("VFC (nuit)", "$v ms", status, if (low != null && high != null) "plage $low–$high" else null)
    }

    private fun restingHr(night: DailyMetricEntity?, previous: List<DailyMetricEntity>): Contributor {
        val v = night?.restingHr ?: return Contributor("FC repos", "—", Status.UNKNOWN)
        val avg = previous.mapNotNull { it.restingHr }.takeIf { it.size >= 3 }?.average()
            ?: return Contributor("FC repos", "$v bpm", Status.UNKNOWN)
        val diff = v - avg
        val status = when {
            diff <= 2 -> Status.OPTIMAL
            diff <= 5 -> Status.FAIR
            else -> Status.ATTENTION
        }
        return Contributor("FC repos", "$v bpm", status, "moyenne ${avg.roundToInt()}")
    }

    private fun sleep(night: DailyMetricEntity?): Contributor {
        val m = night?.sleepMinutes ?: return Contributor("Sommeil", "—", Status.UNKNOWN, domain = Domain.SLEEP)
        val score = night.sleepScore
        val status = when {
            m >= 420 && (score == null || score >= 70) -> Status.OPTIMAL
            m >= 390 && (score == null || score >= 60) -> Status.FAIR
            else -> Status.ATTENTION
        }
        return Contributor("Sommeil", DashboardStats.hm(m.toDouble()), status, score?.let { "score $it" }, domain = Domain.SLEEP)
    }

    /** Charge des 7 derniers jours face aux 4 semaines (Foster), sinon ratio COROS. */
    private fun loadContributor(load: LoadMonitor.Report): Contributor {
        val acwr = load.acwr
        if (acwr != null) {
            val pct = ((acwr - 1) * 100).roundToInt()
            val status = when (LoadThresholds.acwr(acwr)) {
                LoadThresholds.Acwr.ALERT -> Status.ATTENTION
                LoadThresholds.Acwr.CAUTION, LoadThresholds.Acwr.LOW -> Status.FAIR
                LoadThresholds.Acwr.OPTIMAL -> Status.OPTIMAL
            }
            // Charge ressentie (durée × RPE), à ne pas confondre avec la charge COROS de l'anneau.
            return Contributor("Charge ressentie 7 j", if (pct >= 0) "+$pct %" else "−${-pct} %", status, "durée × RPE, vs 4 semaines")
        }
        val r = load.corosRatio ?: return Contributor("Charge 7 j", "—", Status.UNKNOWN)
        val status = when (LoadThresholds.zone(r)) {
            LoadThresholds.Zone.HIGH -> Status.ATTENTION
            LoadThresholds.Zone.LOW -> Status.FAIR
            LoadThresholds.Zone.OPTIMAL -> Status.OPTIMAL
        }
        return Contributor("Charge", "ratio ${r.fr(2)}", status, "COROS")
    }

    /**
     * Ressenti global, ou à défaut déduit du détail du journal (fatigue, courbatures, stress de 1 à 5, douleur), avec les
     * mêmes seuils que la décision du check-in : 4 ou plus ou douleur = fatigué, 3 = moyen, sinon en forme. Null sans rien.
     */
    fun feelingOf(w: WellnessEntity?): String? {
        if (w == null) return null
        if (w.pain) return Feeling.BAD
        w.feeling?.let { return it }
        val details = listOfNotNull(w.fatigue, w.soreness, w.stress)
        return when {
            details.isEmpty() -> null
            details.any { it >= 4 } -> Feeling.BAD
            details.any { it == 3 } -> Feeling.OK
            else -> Feeling.GOOD
        }
    }

    private fun feeling(w: WellnessEntity?): Contributor = when (feelingOf(w)) {
        null -> Contributor("Ressenti", "à renseigner", Status.UNKNOWN)
        Feeling.BAD -> Contributor("Ressenti", if (w?.pain == true) "douleur" else "fatigué", Status.ATTENTION)
        Feeling.OK -> Contributor("Ressenti", "moyen", Status.FAIR)
        else -> Contributor("Ressenti", "en forme", Status.OPTIMAL)
    }
}
