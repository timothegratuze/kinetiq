package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.RacePredictionEntity
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Mise à jour des zones et allures du profil quand COROS détecte un nouveau seuil ou une nouvelle VO2max
 * (VMA ≈ VO2max / 3,5 km/h). Allures d'après le seuil, zones de Friel :
 * récupération > 129 % du temps au km au seuil, endurance 114-129 %, tempo 106-113 %, seuil 99-105 %, VMA < 97 %.
 * Le profil garde ses autres repères (FC, FTP…) : seules les lignes « … COROS : » écrites par l'app sont remplacées.
 */
object ZoneUpdate {
    data class Values(val thresholdSec: Int?, val vo2max: Int?)

    data class Proposal(val current: Values, val changes: List<String>, val block: String) {
        val signature: String get() = signature(current)
    }

    /** Écart minimal pour proposer une mise à jour. */
    const val MIN_PACE_CHANGE_SEC = 3
    const val MIN_VO2_CHANGE = 1

    private val OWN_LINE = Regex("""^\s*(Seuil|Allures) COROS\s*:""", RegexOption.IGNORE_CASE)

    fun signature(v: Values) = "${v.thresholdSec ?: ""}|${v.vo2max ?: ""}"

    fun pace(sec: Int): String = Pace.format(sec)

    fun vmaKmh(vo2max: Int): Double = vo2max / 3.5

    /** Repères déjà dans le profil : lignes écrites par l'app d'abord, sinon texte libre (« seuil 4:10 », « VO2max 54 »). */
    fun known(zones: String): Values {
        val threshold = Regex("""(?i)Seuil COROS\s*:\s*(\d{1,2}:\d{2})""").find(zones)?.groupValues?.get(1)
            ?: Regex("""(?i)\bseuil\b[^0-9\n]{0,15}(\d{1,2}:\d{2})""").find(zones)?.groupValues?.get(1)
        val vo2 = Regex("""(?i)VO2\s?max\D{0,4}(\d{2})""").find(zones)?.groupValues?.get(1)?.toIntOrNull()
        return Values(threshold?.let(FitnessParser::seconds), vo2)
    }

    /**
     * Derniers repères connus, chacun le sien : un jour de l'historique COROS peut n'avoir que la VO2max ou que le seuil, et
     * ne doit pas passer pour de nouvelles valeurs. Daté du plus récent des deux.
     */
    fun latest(predictions: List<RacePredictionEntity>): RacePredictionEntity? {
        val sorted = predictions.sortedBy { it.date }
        val last = sorted.lastOrNull { it.thresholdPace != null || it.vo2max != null } ?: return null
        return last.copy(
            thresholdPace = sorted.lastOrNull { it.thresholdPace != null }?.thresholdPace,
            vo2max = sorted.lastOrNull { it.vo2max != null }?.vo2max,
        )
    }

    fun current(latest: RacePredictionEntity?): Values =
        Values(latest?.thresholdPace?.let(FitnessParser::seconds), latest?.vo2max)

    /** Proposition si COROS diffère du profil (et n'a pas déjà été écartée pour ces mêmes valeurs). */
    fun detect(latest: RacePredictionEntity?, zones: String, dismissed: String, date: String): Proposal? {
        val now = current(latest)
        if (now.thresholdSec == null && now.vo2max == null) return null
        if (signature(now) == dismissed) return null
        val before = known(zones)
        val changes = buildList {
            now.thresholdSec?.let { t ->
                val old = before.thresholdSec
                if (old == null) add("Seuil : ${pace(t)} /km (absent du profil)")
                else if (abs(old - t) >= MIN_PACE_CHANGE_SEC) add("Seuil : ${pace(old)} → ${pace(t)} /km")
            }
            now.vo2max?.let { v ->
                val old = before.vo2max
                val vma = "VMA ≈ ${vmaKmh(v).fr(1)} km/h"
                if (old == null) add("VO2max $v, $vma (absente du profil)")
                else if (abs(old - v) >= MIN_VO2_CHANGE) add("VO2max : $old → $v, $vma")
            }
        }
        if (changes.isEmpty()) return null
        return Proposal(now, changes, block(now, date))
    }

    /** Lignes écrites dans le profil. */
    fun block(v: Values, date: String): String = buildString {
        val head = listOfNotNull(
            v.thresholdSec?.let { "${pace(it)}/km" },
            v.vo2max?.let { "VO2max $it, VMA ≈ ${vmaKmh(it).fr(1)} km/h (${pace((3600 / vmaKmh(it)).roundToInt())}/km)" },
        ).joinToString(" · ")
        append("Seuil COROS : $head, relevé le $date")
        v.thresholdSec?.let { append("\nAllures COROS : ${zones(it)}") }
    }

    /** Zones de Friel d'après l'allure au seuil [t] (s/km). */
    fun zones(t: Int): String {
        fun p(f: Double) = pace((t * f).roundToInt())
        return "récup > ${p(1.29)} · endurance ${p(1.14)}–${p(1.29)} · tempo ${p(1.06)}–${p(1.13)} · seuil ${p(0.99)}–${p(1.05)} · VMA < ${p(0.97)} /km"
    }

    /** Ancien seuil ou ancienne VO2max saisis à la main (« seuil 4:15/km », « VO2max: 54 »), remplacés par le bloc. */
    private val OLD_THRESHOLD = Regex("""(?i)(allure\s+)?\bseuil\b[^0-9\n]{0,15}\d{1,2}:\d{2}(\s*/\s*km)?""")
    private val OLD_VO2 = Regex("""(?i)\bVO2\s?max\D{0,4}\d{2}""")
    private val SEPARATORS = Regex("""^[\s·,;|-]+|[\s·,;|-]+$""")

    /** Profil mis à jour : anciennes lignes COROS et anciennes valeurs retirées, nouvelles en tête, le reste conservé. */
    fun apply(zones: String, proposal: Proposal): String {
        val kept = zones.lines().filterNot { OWN_LINE.containsMatchIn(it) }.map { line ->
            var l = line
            if (proposal.current.thresholdSec != null) l = OLD_THRESHOLD.replace(l, "")
            if (proposal.current.vo2max != null) l = OLD_VO2.replace(l, "")
            if (l == line) line else l.replace(Regex("""\s*([·,;|])\s*([·,;|]\s*)+""")) { m ->
                val sep = m.groupValues[1]
                if (sep == "," || sep == ";") "$sep " else " $sep "
            }.replace(SEPARATORS, "")
        }.filter { it.isNotBlank() }.joinToString("\n").trim()
        return if (kept.isEmpty()) proposal.block else proposal.block + "\n" + kept
    }

}
