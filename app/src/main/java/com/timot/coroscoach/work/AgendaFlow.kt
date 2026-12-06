package com.timot.coroscoach.work

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.timot.coroscoach.AppContainer
import com.timot.coroscoach.agent.AgendaConflict
import com.timot.coroscoach.agent.AgendaEvent
import com.timot.coroscoach.agent.AgendaRules
import com.timot.coroscoach.agent.DateWindow
import com.timot.coroscoach.agent.SnapshotSection
import com.timot.coroscoach.agent.Unavailability
import com.timot.coroscoach.data.Settings
import com.timot.coroscoach.agent.ScheduleParser
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Agenda du téléphone, en lecture seule et sur option : indisponibilités des 3 prochaines semaines,
 * croisées chaque soir avec les séances COROS. Rien ne quitte le téléphone sauf les indisponibilités
 * retenues (date + titre), données au coach comme contexte.
 */
object AgendaFlow {
    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** Événements visibles de [from] à [from] + [days] (journées entières lues en UTC, comme les stocke Android). */
    fun read(context: Context, from: LocalDate, days: Long = AgendaRules.HORIZON_DAYS): List<AgendaEvent> {
        if (!hasPermission(context)) return emptyList()
        val zone = ZoneId.systemDefault()
        val start = from.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = from.plusDays(days).atStartOfDay(zone).toInstant().toEpochMilli()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, start)
            ContentUris.appendId(it, end)
        }.build()
        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
            CalendarContract.Instances.AVAILABILITY,
        )
        val events = mutableListOf<AgendaEvent>()
        runCatching {
            context.contentResolver.query(uri, projection, "${CalendarContract.Instances.VISIBLE} = 1", null, "${CalendarContract.Instances.BEGIN} ASC")
                ?.use { c ->
                    while (c.moveToNext()) {
                        val allDay = c.getInt(4) == 1
                        val tz: ZoneId = if (allDay) ZoneOffset.UTC else zone
                        events += AgendaEvent(
                            id = c.getLong(0),
                            title = c.getString(1).orEmpty(),
                            calendar = c.getString(5).orEmpty(),
                            start = LocalDateTime.ofInstant(Instant.ofEpochMilli(c.getLong(2)), tz),
                            end = LocalDateTime.ofInstant(Instant.ofEpochMilli(c.getLong(3)), tz),
                            allDay = allDay,
                            busy = c.getInt(6) == CalendarContract.Events.AVAILABILITY_BUSY,
                        )
                    }
                }
        }
        return events
    }

    fun unavailability(context: Context, settings: Settings, today: LocalDate = LocalDate.now()): List<Unavailability> =
        if (!settings.agendaEnabled) emptyList() else AgendaRules.unavailability(read(context, today), today)

    /** Contexte du coach (null si l'option est coupée ou rien à signaler). */
    fun summary(context: Context, settings: Settings): String? = AgendaRules.summary(unavailability(context, settings))

    /**
     * Conflits agenda / séances prévues (la tâche du soir les notifie avec la météo, une fois chacun).
     * [scheduleText] : réponse `queryTrainingSchedule` déjà lue (sinon lue ici).
     */
    suspend fun check(context: Context, container: AppContainer, scheduleText: String? = null, today: LocalDate = container.today()): List<AgendaConflict> {
        val settings = container.settings.current()
        val unavailable = unavailability(context, settings, today)
        if (unavailable.isEmpty()) return emptyList()
        val text = scheduleText ?: container.snapshot.fetch(SnapshotSection.SCHEDULE, DateWindow(0, AgendaRules.HORIZON_DAYS.toInt())) ?: return emptyList()
        val conflicts = AgendaRules.conflicts(unavailable, ScheduleParser.parse(text))
        container.db.agenda().purge(today.toString())
        return conflicts
    }
}
