package com.timot.coroscoach.widget

import com.timot.coroscoach.data.db.RaceEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class WidgetContentTest {
    private val state = WidgetState(
        date = "2026-10-14",
        todayWorkouts = listOf("EF 40' + 4 lignes droites"),
        tomorrowWorkouts = listOf("EF 30' (ou repos si fatigue)"),
        summary = "Récup 90 % · VFC 83 ms (72-100) · Sommeil 8h10 (82) · FC repos 50",
        alerts = emptyList(),
    )
    private val vaise = RaceEntity(id = 1, name = "CROS DE VAISE 10 km", date = "2026-10-18")

    @Test
    fun `le matin, seance du jour, recup et rappel du ressenti`() {
        val c = WidgetContent.from(state, vaise, feelingFilled = false, now = LocalDateTime.of(2026, 10, 14, 8, 0))
        assertEquals("Coach · mer. 14/10", c.header)
        assertEquals("Aujourd'hui", c.workoutLabel)
        assertEquals("EF 40' + 4 lignes droites", c.workouts)
        assertEquals("Course : CROS DE VAISE 10 km dans 4 j", c.race)
        assertTrue(c.askFeeling)
        assertFalse(c.stale)
    }

    @Test
    fun `le soir, la seance du lendemain`() {
        val c = WidgetContent.from(state, null, feelingFilled = true, now = LocalDateTime.of(2026, 10, 14, 21, 0))
        assertEquals("Demain", c.workoutLabel)
        assertEquals("EF 30' (ou repos si fatigue)", c.workouts)
        assertFalse(c.askFeeling)
        assertNull(c.race)
    }

    @Test
    fun `donnees d'hier signalees comme a actualiser`() {
        val c = WidgetContent.from(state, vaise, feelingFilled = false, now = LocalDateTime.of(2026, 10, 15, 8, 0))
        assertTrue(c.stale)
        assertEquals("Touche ↻ pour actualiser", c.workouts)
        assertNull(c.summary)
        assertFalse(c.askFeeling)
    }

    @Test
    fun `muscu du jour - bouton vers la salle une fois le ressenti rempli`() {
        val gym = state.copy(todayWorkouts = listOf("Muscu jambes"))
        val morning = LocalDateTime.of(2026, 10, 14, 8, 0)
        assertFalse(WidgetContent.from(gym, null, feelingFilled = false, now = morning).gym)
        assertTrue(WidgetContent.from(gym, null, feelingFilled = true, now = morning).gym)
        assertFalse(WidgetContent.from(state, null, feelingFilled = true, now = morning).gym)
        // Séance déjà enregistrée : plus rien à démarrer.
        assertFalse(WidgetContent.from(gym, null, feelingFilled = true, strengthDone = true, now = morning).gym)
        // Le soir, le widget montre déjà demain.
        assertFalse(WidgetContent.from(gym, null, feelingFilled = true, now = morning.withHour(21)).gym)
        // Rien demain et ressenti jamais rempli : le soir ne le demande plus, la muscu du jour reste à démarrer.
        val evening = WidgetContent.from(gym.copy(tomorrowWorkouts = emptyList()), null, feelingFilled = false, now = morning.withHour(21))
        assertFalse(evening.askFeeling)
        assertTrue(evening.gym)
        // Mêmes noms de séance que la puce « Démarrer » de Plan.
        listOf("Haut du corps", "Full body", "Renfo jambes", "Squat 5 x 5").forEach {
            assertTrue(it, WidgetContent.from(state.copy(todayWorkouts = listOf(it)), null, feelingFilled = true, now = morning).gym)
        }
    }

    @Test
    fun `taille du widget - la seance entiere d'abord, le reste s'efface sans etre coupe`() {
        val morning = LocalDateTime.of(2026, 10, 14, 8, 0)
        val c = WidgetContent.from(state.copy(alerts = listOf("Sommeil court")), vaise, feelingFilled = false, now = morning)
        val blocks = WidgetContent.Blocks(compact = false, workoutLines = 1, action = true, alert = true, summaryLines = 2, race = true)
        // Trois cases sur deux, la taille proposée : tout tient sauf la course.
        assertEquals(blocks.copy(race = false), c.blocks(276f, 210f))
        assertEquals(blocks, c.blocks(276f, 260f))
        // Étroit : le nom de la séance passe sur deux lignes et prend la place du résumé.
        assertEquals(blocks.copy(workoutLines = 2, summaryLines = 0, race = true), c.blocks(180f, 210f))
        // Une case de haut : la séance entière à côté du bouton ↻, sans bouton coupé dessous.
        assertEquals(blocks.copy(compact = true, workoutLines = 2, action = false, summaryLines = 0, race = false), c.blocks(276f, 95f))
        // Grande police : moins de lignes à la même taille.
        assertEquals(0, c.blocks(276f, 210f, fontScale = 1.3f).summaryLines)
        // Hauteur occupée toujours sous la hauteur donnée, à toutes les tailles permises.
        listOf(1f, 1.3f, 1.5f).forEach { scale ->
            listOf(150f, 180f, 276f, 380f).forEach { w ->
                (90..320 step 5).forEach { h ->
                    val b = c.blocks(w, h.toFloat(), scale)
                    val text = 17 * scale + b.workoutLines * 21 * scale
                    val used = 12 + (if (b.compact) maxOf(48f, text) else 48 + text) + (if (b.action) 48 else 0) +
                        17 * scale * ((if (b.alert) 1 else 0) + b.summaryLines + (if (b.race) 1 else 0))
                    assertTrue("$w × $h dp à $scale : $used", used <= h)
                }
            }
        }
    }

    @Test
    fun `alerte et course lointaine`() {
        val alerted = state.copy(alerts = listOf("Sommeil court (5h40)"))
        val far = vaise.copy(date = "2026-12-06")
        val c = WidgetContent.from(alerted, far, feelingFilled = true, now = LocalDateTime.of(2026, 10, 14, 9, 0))
        assertEquals("À surveiller : Sommeil court (5h40)", c.alert)
        assertNull(c.race)
    }
}
