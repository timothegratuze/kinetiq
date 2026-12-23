package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.AthleteStatusEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class UnderLoadTest {
    /** Lundi 23/11 ; les 3 semaines passées, finies, commencent les 2, 9 et 16/11. */
    private val today = LocalDate.of(2026, 11, 23)
    private val first = LocalDate.of(2026, 11, 2)

    private fun week(start: LocalDate, done: Double, target: Double?) = WeekBrief.Past(start, target, done, runs = 3, longestKm = 10.0, keys = emptyList())

    private fun past(vararg doneTarget: Pair<Double, Double?>) = doneTarget.mapIndexed { k, (done, target) -> week(first.plusWeeks(k.toLong()), done, target) }

    @Test
    fun `le dimanche du brief, la semaine en cours ne fait pas le constat`() {
        val sunday = LocalDate.of(2026, 11, 22)
        // Semaines finies : 26/10, 2/11 et 9/11 ; celle du 16/11 est en cours.
        fun weeks(firstDone: Double, current: Double) = listOf(week(first.minusWeeks(1), firstDone, 35.0)) + past(28.0 to 36.0, 29.0 to 38.0, current to 40.0)
        // Semaine en cours encore basse : le constat porte sur les 3 semaines finies.
        assertEquals(83.0, UnderLoad.detect(weeks(26.0, 20.0), emptyList(), sunday)!!.doneKm, 0.001)
        // Semaine en cours déjà à 85 % : pas d'alerte.
        assertNull(UnderLoad.detect(weeks(26.0, 34.0), emptyList(), sunday))
        // Une semaine finie atteinte : la semaine en cours, incomplète, ne compte pas comme une 3e semaine sous la cible.
        assertNull(UnderLoad.detect(weeks(35.0, 20.0), emptyList(), sunday))
    }

    private fun status(kind: AthleteStatus.Kind, from: String, to: String? = null) = AthleteStatusEntity(kind = kind.key, startDate = from, endDate = to)

    @Test
    fun `trois semaines sous 85 pour cent de la cible - alerte chiffree`() {
        val signal = UnderLoad.detect(past(28.0 to 36.0, 29.0 to 38.0, 27.0 to 40.0), emptyList(), today)!!
        assertEquals(84.0, signal.doneKm, 0.001)
        assertEquals(114.0, signal.targetKm, 0.001)
        assertEquals("Volume sous la cible depuis 3 semaines : 84 km faits pour 114 km visés (74 %).", signal.line())
        assertTrue(signal.notice().startsWith(signal.line()))
        assertTrue(signal.brief().contains("Ne la baisse pas d'office"))
    }

    @Test
    fun `une semaine atteinte, une cible absente ou moins de 3 semaines - rien`() {
        assertNull(UnderLoad.detect(past(28.0 to 36.0, 36.0 to 38.0, 27.0 to 40.0), emptyList(), today))
        assertNull(UnderLoad.detect(past(28.0 to 36.0, 29.0 to null, 27.0 to 40.0), emptyList(), today))
        assertNull(UnderLoad.detect(past(28.0 to 36.0, 29.0 to 38.0), emptyList(), today))
        assertNull(UnderLoad.detect(emptyList(), emptyList(), today))
    }

    @Test
    fun `un statut declare sur l'une des semaines - la baisse est voulue`() {
        val weeks = past(28.0 to 36.0, 29.0 to 38.0, 27.0 to 40.0)
        // Maladie du 10 au 12/11 : recouvre la semaine du 9/11.
        assertNull(UnderLoad.detect(weeks, listOf(status(AthleteStatus.Kind.SICK_BODY, "2026-11-10", "2026-11-12")), today))
        // Voyage en cours, sans date de fin : il recouvre tout depuis le 16/11.
        assertNull(UnderLoad.detect(weeks, listOf(status(AthleteStatus.Kind.TRAVEL, "2026-11-16")), today))
        // Statut terminé avant la première des 3 semaines : sans effet.
        assertNotNull(UnderLoad.detect(weeks, listOf(status(AthleteStatus.Kind.SICK_HEAD, "2026-10-20", "2026-10-25")), today))
    }

    @Test
    fun `une reprise s'arrete d'elle-meme apres 21 jours`() {
        val weeks = past(28.0 to 36.0, 29.0 to 38.0, 27.0 to 40.0)
        // Reprise sans date de fin commencée le 1/10 : finie le 22/10, avant les 3 semaines.
        assertNotNull(UnderLoad.detect(weeks, listOf(status(AthleteStatus.Kind.RETURN, "2026-10-01")), today))
        // Commencée le 20/10 : elle va jusqu'au 10/11 et recouvre les deux premières semaines.
        assertNull(UnderLoad.detect(weeks, listOf(status(AthleteStatus.Kind.RETURN, "2026-10-20")), today))
        assertFalse(UnderLoad.underStatus(LocalDate.of(2026, 11, 16), listOf(status(AthleteStatus.Kind.RETURN, "2026-10-20")), today))
        // Reprise du lundi 19/10 : 21 jours, finie le dimanche 8/11 ; la semaine du 9/11 n'est plus couverte.
        val monday = listOf(status(AthleteStatus.Kind.RETURN, "2026-10-19"))
        assertTrue(UnderLoad.underStatus(LocalDate.of(2026, 11, 2), monday, today))
        assertFalse(UnderLoad.underStatus(LocalDate.of(2026, 11, 9), monday, today))
    }

    @Test
    fun `une semaine notee chargee ou vacances - la baisse est voulue`() {
        val weeks = past(28.0 to 36.0, 29.0 to 38.0, 27.0 to 40.0)
        assertNotNull(UnderLoad.detect(weeks, emptyList(), today))
        assertNull(UnderLoad.detect(weeks.mapIndexed { k, w -> if (k == 1) w.copy(reduced = true) else w }, emptyList(), today))
    }
}
