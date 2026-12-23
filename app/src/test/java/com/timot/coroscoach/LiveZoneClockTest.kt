package com.timot.coroscoach

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.util.TimeZone

class LiveZoneClockTest {
    @Test
    fun `fuseau relu apres un voyage`() {
        val before = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Europe/Paris"))
            assertEquals(ZoneId.of("Europe/Paris"), LiveZoneClock.zone)
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
            assertEquals(ZoneId.of("Asia/Tokyo"), LiveZoneClock.zone)
        } finally {
            TimeZone.setDefault(before)
        }
    }
}
