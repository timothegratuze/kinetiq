package com.timot.coroscoach.testutil

import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Horloge de l'app des tests : heure réelle par défaut, fixée par [set] (tâche lancée à minuit passé, veille de
 * course…). Les tâches de fond, l'instantané COROS et le coach lisent tous cette horloge.
 */
class TestClock(private val zone: ZoneId = ZoneId.systemDefault()) : Clock() {
    @Volatile
    private var fixed: Instant? = null

    fun set(time: LocalDateTime) {
        fixed = time.atZone(zone).toInstant()
    }

    override fun getZone(): ZoneId = zone

    override fun withZone(zone: ZoneId): Clock = TestClock(zone).also { it.fixed = fixed }

    override fun instant(): Instant = fixed ?: Instant.now()
}
