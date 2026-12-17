package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.DailyMetricEntity

/**
 * Lit, pour chaque jour présent, les métriques des textes COROS (formats constatés le 14/10/2026,
 * robustes aux retours ligne manquants). Les dates sont celles du réveil pour le sommeil et la VFC.
 */
object MetricsParser {
    private val DATE = """(\d{4}-\d{2}-\d{2})"""

    /** Découpe le texte en blocs commençant par l'en-tête [header] (qui capture la date en groupe 1). */
    private fun blocks(text: String, header: Regex): Map<String, String> {
        val matches = header.findAll(text).toList()
        return matches.mapIndexed { i, m ->
            val end = if (i + 1 < matches.size) matches[i + 1].range.first else text.length
            m.groupValues[1] to text.substring(m.range.first, end)
        }.toMap()
    }

    private fun Regex.int(block: String): Int? = find(block)?.groupValues?.get(1)?.toIntOrNull()

    fun parse(sections: Map<SnapshotSection, String>): Map<String, DailyMetricEntity> {
        val byDate = sortedMapOf<String, DailyMetricEntity>()
        fun update(date: String, change: (DailyMetricEntity) -> DailyMetricEntity) {
            byDate[date] = change(byDate[date] ?: DailyMetricEntity(date = date))
        }

        sections[SnapshotSection.HRV]?.let { text ->
            blocks(text, Regex("""$DATE:\s*HRV Avg:""")).forEach { (date, block) ->
                val range = Regex("""Normal Range:\s*(\d+)\s*-\s*(\d+)""").find(block)
                update(date) {
                    it.copy(
                        hrv = Regex("""HRV Avg:\s*(\d+)""").int(block),
                        hrvLow = range?.groupValues?.get(1)?.toInt(),
                        hrvHigh = range?.groupValues?.get(2)?.toInt(),
                        hrvBaseline = Regex("""Baseline:\s*(\d+)""").int(block),
                    )
                }
            }
        }

        sections[SnapshotSection.SLEEP]?.let { text ->
            blocks(text, Regex("""$DATE\s*Sleep Score:""")).forEach { (date, block) ->
                val duration = Regex("""Main Sleep \(asleep\):\s*(\d+)h(?:\s*(\d+)\s*min)?""").find(block)
                    ?: Regex("""Daily Sleep:\s*(\d+)h(?:\s*(\d+)\s*min)?""").find(block)
                update(date) {
                    it.copy(
                        sleepScore = Regex("""Sleep Score:\s*(\d+)""").int(block),
                        sleepMinutes = duration?.let { m -> m.groupValues[1].toInt() * 60 + (m.groupValues[2].toIntOrNull() ?: 0) },
                        sleepStart = Regex("""Main Sleep Window:\s*\d{4}-\d{2}-\d{2}\s+(\d{2}:\d{2})""").find(block)?.groupValues?.get(1),
                    )
                }
            }
        }

        // Santé du jour : « --- 20261015 --- » puis pas, stress moyen, FC de repos et FC pendant le sommeil (date du
        // réveil). Stress : « Stress: Avg 30 » jusqu'au 16/12/2026, « Average Stress: 30 » depuis.
        sections[SnapshotSection.DAILY_HEALTH]?.let { text ->
            healthDays(text).forEach { (date, block) ->
                val sleepHr = Regex("""Sleep HR:\s*Avg\s*(\d+)\s*bpm\s*\|\s*Min\s*(\d+)""").find(block)
                update(date) {
                    it.copy(
                        steps = Regex("""Steps:\s*([\d,]+)""").find(block)?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull(),
                        stressAvg = Regex("""Stress:\s*(?:Avg\s*)?(\d+)""").int(block),
                        restingHr = restingHr(block),
                        sleepHrAvg = sleepHr?.groupValues?.get(1)?.toInt(),
                        sleepHrMin = sleepHr?.groupValues?.get(2)?.toInt(),
                    )
                }
            }
        }

        sections[SnapshotSection.RESTING_HR]?.let { text ->
            Regex("""$DATE:\s*(\d+)\s*bpm""").findAll(text).forEach { m ->
                update(m.groupValues[1]) { it.copy(restingHr = m.groupValues[2].toInt()) }
            }
            // Depuis le 17/12/2026, la FC de repos est dans la santé du jour : mêmes valeurs, vérifiées sur 6 jours.
            healthDays(text).forEach { (date, block) -> restingHr(block)?.let { hr -> update(date) { it.copy(restingHr = hr) } } }
        }

        sections[SnapshotSection.LOAD]?.let { text ->
            blocks(text, Regex("""$DATE\s*Comment:""")).forEach { (date, block) ->
                update(date) {
                    it.copy(
                        shortLoad = Regex("""Short-Term Load:\s*(\d+)""").int(block),
                        longLoad = Regex("""Long-Term Load:\s*(\d+)""").int(block),
                        loadRatio = Regex("""Load Ratio:\s*([\d.]+)""").find(block)?.groupValues?.get(1)?.toDoubleOrNull(),
                        loadComment = Regex("""Comment:\s*([A-Za-z ]+?)\s*(?:Short-Term|\n|$)""").find(block)?.groupValues?.get(1)?.trim(),
                    )
                }
            }
        }
        return byDate
    }

    /** Blocs « --- 20261015 --- » de `queryDailyHealthData`, par date ISO. */
    private fun healthDays(text: String): List<Pair<String, String>> =
        blocks(text, Regex("""---\s*(\d{8})\s*---""")).map { (day, block) ->
            "${day.substring(0, 4)}-${day.substring(4, 6)}-${day.substring(6, 8)}" to block
        }

    /** FC de repos mesurée ce jour-là (« Test RHR: 46 bpm »). */
    private fun restingHr(block: String): Int? = Regex("""Test RHR:\s*(\d+)""").int(block)

    /** Fusionne de nouvelles valeurs dans l'existant sans effacer un champ connu par un champ absent. */
    fun merge(old: DailyMetricEntity?, new: DailyMetricEntity): DailyMetricEntity {
        if (old == null) return new
        return DailyMetricEntity(
            date = new.date,
            hrv = new.hrv ?: old.hrv,
            hrvLow = new.hrvLow ?: old.hrvLow,
            hrvHigh = new.hrvHigh ?: old.hrvHigh,
            hrvBaseline = new.hrvBaseline ?: old.hrvBaseline,
            restingHr = new.restingHr ?: old.restingHr,
            sleepMinutes = new.sleepMinutes ?: old.sleepMinutes,
            sleepScore = new.sleepScore ?: old.sleepScore,
            shortLoad = new.shortLoad ?: old.shortLoad,
            longLoad = new.longLoad ?: old.longLoad,
            loadRatio = new.loadRatio ?: old.loadRatio,
            loadComment = new.loadComment ?: old.loadComment,
            sleepStart = new.sleepStart ?: old.sleepStart,
            stressAvg = new.stressAvg ?: old.stressAvg,
            steps = new.steps ?: old.steps,
            sleepHrAvg = new.sleepHrAvg ?: old.sleepHrAvg,
            sleepHrMin = new.sleepHrMin ?: old.sleepHrMin,
        )
    }

    fun activities(text: String): List<ActivityLogEntity> = ActivityRecordsParser.parse(text).map {
        ActivityLogEntity(
            labelId = it.labelId,
            date = it.date,
            sport = it.sport,
            title = it.title,
            durationSeconds = it.durationSeconds,
            distanceKm = it.distance?.let { d ->
                val value = d.filter { c -> c.isDigit() || c == '.' || c == ',' }.replace(',', '.').toDoubleOrNull()
                if (d.trim().endsWith("km")) value else value?.div(1000)
            },
            avgHr = it.avgHr,
            sportType = it.sportType.ifBlank { null },
            startEpochSec = it.startEpochSec,
        )
    }
}
