package com.timot.coroscoach.work

import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationIdsTest {
    @Test
    fun `les plages d'identifiants ne se chevauchent pas`() {
        val fixed = setOf(Notifier.CHECKIN_ID, Notifier.CHECKIN_PROGRESS_ID, Notifier.DEBRIEF_PROGRESS_ID, Notifier.DEEP_PROGRESS_ID, Notifier.AGENDA_ID, Notifier.FAILURE_ID, Notifier.COROS_DISCONNECTED_ID, Notifier.GYM_REST_ID, Notifier.GYM_REST_OVER_ID)
        // Anciennes collisions : course n° 3 (1004 + 3 = agenda), discussion n° 1001 (= check-in).
        val races = (1L..500L).map(Notifier::raceReminderId).toSet()
        val conversations = (1L..5_000L).map(Notifier::conversationNotificationId).toSet()
        val debriefs = listOf("467372819392840", "1", "zzz", "466000000000000").map(Notifier::debriefId).toSet()
        val all = listOf(fixed, races, conversations, debriefs)
        all.forEachIndexed { i, a -> all.drop(i + 1).forEach { b -> assertTrue("$a ∩ $b", a.intersect(b).isEmpty()) } }
    }

    @Test
    fun `la meteo est en tete de la ligne repliee`() {
        val weather = com.timot.coroscoach.weather.MorningWeather("12–22 °C · pas de pluie", "Météo Lyon : 12 à 22 °C.")
        org.junit.Assert.assertEquals("12–22 °C · pas de pluie · VFC 83", Notifier.withWeather(weather, "VFC 83"))
        org.junit.Assert.assertEquals("VFC 83", Notifier.withWeather(null, "VFC 83"))
    }
}
