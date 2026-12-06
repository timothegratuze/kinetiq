package com.timot.coroscoach.work

import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.ScheduleParser
import com.timot.coroscoach.agent.Taper
import com.timot.coroscoach.data.db.RaceEntity
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Affûtage de la prochaine course A ou B (voir [Taper]) : calendrier COROS lu par l'appelant, historique en base. */
object TaperFlow {
    /** Signalé le soir quand le calendrier couvre l'affûtage, du début de sa fenêtre (J-7 à J-21 selon la distance) à J-3, s'il sort du repère. */
    private const val NOTIFY_FROM = 3L

    suspend fun assess(container: AppContainer, scheduleText: String?, race: RaceEntity? = null, today: LocalDate = container.today()): Taper.Assessment? {
        val target = race ?: Taper.target(container.db.races().all(), today) ?: return null
        val since = today.minusDays(Taper.HISTORY_DAYS).toString()
        val db = container.db
        return Taper.assess(
            target,
            scheduleText?.let(ScheduleParser::parse).orEmpty(),
            db.metrics().activitiesBetween(since, today.toString()),
            db.details().between(since, today.toString()),
            db.metrics().between(since, today.toString()),
            today,
        )
    }

    fun due(a: Taper.Assessment, today: LocalDate = LocalDate.now()): Boolean =
        a.offTrack && ChronoUnit.DAYS.between(today, a.raceDate) in NOTIFY_FROM..a.days
}
