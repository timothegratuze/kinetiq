package com.timot.coroscoach.agent

import com.timot.coroscoach.agent.RaceModels.Phase
import com.timot.coroscoach.agent.RaceModels.Slot
import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.PlanFrameEntity
import com.timot.coroscoach.data.db.WeekKind
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Charpente en texte : contexte du coach (borné), résultat de `build_frame`, écran Plan. */
object FrameText {
    const val MAX_CHARS = 800
    private val DAY = DateTimeFormatter.ofPattern("d/MM", Locale.FRENCH)

    private fun km(value: Double) = value.fr(1).removeSuffix(",0")

    fun slots(keys: String): List<Slot> = keys.split(',').mapNotNull { runCatching { Slot.valueOf(it.trim()) }.getOrNull() }

    fun phase(week: FrameWeekEntity): String =
        (runCatching { Phase.valueOf(week.phase).label }.getOrDefault(week.phase)) + if (week.deload) " (allégée)" else ""

    /** Séances attendues selon le type de semaine : chargée, une seule séance clé ; vacances, footings et sortie longue. */
    fun effectiveSlots(week: FrameWeekEntity): List<Slot> {
        val all = slots(week.keys)
        val long = all.filter { it.long }
        val quality = all - long.toSet()
        return when (week.weekKind) {
            WeekKind.BUSY -> quality.take(1) + long
            WeekKind.HOLIDAY -> long.map { Slot.LONG }
            else -> all
        }
    }

    fun kindLabel(kind: String?): String? = when (kind) {
        WeekKind.BUSY -> "semaine chargée (−30 % de volume, une seule séance clé)"
        WeekKind.HOLIDAY -> "vacances (footings seulement)"
        else -> null
    }

    /**
     * « Spécifique · 36 km · sortie longue ≤ 1 h 20 · VMA, seuil, sortie longue ». [withReason] : raison de
     * l'ajustement d'Argon en entier (coach, brief) ; sinon « ajusté par le coach » seul (écrans, notification, où
     * le nom du modèle n'apparaît pas).
     */
    fun line(week: FrameWeekEntity, withReason: Boolean = true): String {
        val slots = effectiveSlots(week)
        return listOfNotNull(
            phase(week),
            "${km(week.effectiveKm)} km" + (week.adjustedKm?.let { " (charpente ${km(week.plannedKm)} km)" } ?: ""),
            week.effectiveLongRunMin.takeIf { slots.any { it.long } }?.let { "sortie longue ≤ ${Durations.short(it)}" },
            slots.joinToString(", ") { it.label }.ifEmpty { "footings" },
            week.adjustedThresholdSec?.let { "seuil ${Pace.format(it)}/km" },
        ).joinToString(" · ") + (week.adjustmentReason?.let { if (withReason) " · ajusté par Argon : ${it.trimEnd('.')}" else " · ajusté par le coach" } ?: "")
    }

    fun title(frame: PlanFrameEntity, weeks: Int): String {
        val model = frame.distance?.let { runCatching { RaceModels.Distance.valueOf(it).label }.getOrNull() }
        return if (frame.raceName != null && frame.raceDate != null) {
            "${model?.let { "Modèle $it" } ?: "Charpente"} : ${frame.raceName} le ${LocalDate.parse(frame.raceDate).format(DAY)}"
        } else {
            "Base de $weeks semaines"
        }
    }

    /** Semaine qui contient [today] ; null avant le début ou après la fin. */
    fun current(weeks: List<FrameWeekEntity>, today: LocalDate): FrameWeekEntity? =
        weeks.lastOrNull { !LocalDate.parse(it.weekStart).isAfter(today) }?.takeIf { LocalDate.parse(it.weekStart).plusDays(7).isAfter(today) }

    /** Contexte du coach : semaine en cours et suivantes, jusqu'à [MAX_CHARS] caractères. */
    fun describe(frame: PlanFrameEntity, weeks: List<FrameWeekEntity>, today: LocalDate): String {
        val head = buildString {
            append("${title(frame, weeks.size)} ; ${frame.runDays} jours de course par semaine ; pic ${frame.peakKm.fr(1).removeSuffix(",0")} km.")
            val now = current(weeks, today)
            if (now != null) {
                append("\nSemaine en cours (du ${LocalDate.parse(now.weekStart).format(DAY)}, ${weeks.indexOf(now) + 1}/${weeks.size}) : ${line(now)}. ${now.why}")
                now.raceNote?.let { append(" $it") }
            } else {
                append("\nCommence le lundi ${LocalDate.parse(weeks.first().weekStart).format(DAY)}.")
            }
        }
        val next = weeks.filter { LocalDate.parse(it.weekStart).isAfter(today) }
        val notes = frame.notes.lines().filter { it.isNotBlank() }
        return buildString {
            append(head)
            var first = true
            for (w in next) {
                val item = "${LocalDate.parse(w.weekStart).format(DAY)} ${line(w)}" + (w.raceNote?.let { " ($it)" } ?: "")
                val add = (if (first) "\nEnsuite : " else " ; ") + item
                if (length + add.length > MAX_CHARS - 60) {
                    append(" ; …")
                    break
                }
                append(add)
                first = false
            }
            notes.firstOrNull()?.let { if (length + it.length + 14 <= MAX_CHARS) append("\nÀ signaler : $it") }
        }.take(MAX_CHARS)
    }

    /** Toutes les semaines, une ligne chacune, avec leur raison. */
    fun table(weeks: List<FrameWeekEntity>, withReason: Boolean = true): String = weeks.joinToString("\n") { w ->
        "- ${LocalDate.parse(w.weekStart).format(DAY)} : ${line(w, withReason)} — ${w.why}" + (w.raceNote?.let { " $it" } ?: "")
    }
}
