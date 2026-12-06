package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PlanComplianceTest {
    private val today = LocalDate.parse("2026-10-18") // dimanche

    private fun row(date: String, title: String, time: String? = null) =
        PlanRow(title, null, time?.let { "Estimated Time: $it" }.orEmpty(), isoDate = date)

    private fun done(id: String, date: String, sport: String, seconds: Int?, title: String = sport) =
        ActivityLogEntity(id, date, sport, title, durationSeconds = seconds)

    @Test
    fun `semaine type, chaque seance rapprochee de son activite`() {
        val planned = listOf(
            row("2026-10-10", "EF 50'", "50:00"), // hors fenêtre
            row("2026-10-12", "EF 40'", "40:00"),
            row("2026-10-14", "3 x 2000 m", "55:00"),
            row("2026-10-15", "EF 45'", "45:00"),
            row("2026-10-17", "SL 1h30", "1:30:00"),
            row("2026-10-17", "Renfo haut du corps"),
            row("2026-10-18", "EF 30'", "30:00"),
        )
        val activities = listOf(
            done("1", "2026-10-12", "Outdoor Run", 2520),
            done("2", "2026-10-13", "Padel", 4800),
            done("3", "2026-10-14", "Outdoor Run", 1980),
            done("4", "2026-10-16", "Outdoor Run", 2700),
            done("5", "2026-10-17", "Strength", 2400),
        )
        val report = PlanCompliance.compute(planned, activities, today)!!
        assertEquals(
            listOf(
                PlanCompliance.Status.DONE, PlanCompliance.Status.SHORTER, PlanCompliance.Status.MOVED,
                PlanCompliance.Status.MISSED, PlanCompliance.Status.DONE, PlanCompliance.Status.TODAY,
            ),
            report.items.map { it.status },
        )
        val text = PlanCompliance.describe(report)
        assertTrue(
            text,
            text.startsWith(
                "Du lun. 12 oct. au dim. 18 oct. : 6 séances prévues (2 faites comme prévu, 1 raccourcie, 1 décalée, 1 non faite, " +
                    "1 prévue aujourd'hui) ; 1 activité hors plan.",
            ),
        )
        assertTrue(text, text.contains("- mer. 14 oct. « 3 x 2000 m » (séance clé) : raccourcie (réalisé 33 min, prévu 55 min)"))
        assertTrue(text, text.contains("- jeu. 15 oct. « EF 45' » : décalée au ven. 16 oct. (réalisé 45 min, prévu 45 min)"))
        assertTrue(text, text.contains("- sam. 17 oct. « SL 1h30 » (séance clé) : non faite"))
        assertTrue(text, text.contains("- dim. 18 oct. « EF 30' » : prévue aujourd'hui, pas encore faite"))
        assertTrue(text, text.contains("- mar. 13 oct. hors plan : « Padel » (Padel, 1 h 20)"))
    }

    @Test
    fun `une activite d'un autre sport ne remplace pas la seance prevue`() {
        val report = PlanCompliance.compute(
            listOf(row("2026-10-15", "Seuil 3 x 10'", "1:00:00")),
            listOf(done("1", "2026-10-15", "Road Bike", 3600)),
            today,
        )!!
        assertEquals(PlanCompliance.Status.MISSED, report.items.single().status)
        assertEquals("1", report.unplanned.single().labelId)
    }

    @Test
    fun `seance faite le jour meme prioritaire sur une seance decalee`() {
        // Mardi sauté, mercredi fait : l'activité de mercredi revient à la séance de mercredi, pas à celle de mardi.
        val report = PlanCompliance.compute(
            listOf(row("2026-10-13", "EF 40'", "40:00"), row("2026-10-14", "EF 40'", "40:00")),
            listOf(done("1", "2026-10-14", "Outdoor Run", 2400)),
            today,
        )!!
        assertEquals(listOf(PlanCompliance.Status.MISSED, PlanCompliance.Status.DONE), report.items.map { it.status })
    }

    @Test
    fun `natation comparee sur la distance en metres, sinon sur la duree`() {
        val swim = { id: String, date: String, seconds: Int, km: Double? -> ActivityLogEntity(id, date, "Pool Swim", "Natation", durationSeconds = seconds, distanceKm = km) }
        val report = PlanCompliance.compute(
            listOf(
                PlanRow("Natation S2", null, "Distance: 900 m · Estimated Time: 30:00", isoDate = "2026-10-14"),
                PlanRow("Natation S3 · 1200 m (bassin 20 m)", null, "", isoDate = "2026-10-16"),
                PlanRow("Natation S1", null, "Estimated Time: 30:00", isoDate = "2026-10-17"),
            ),
            // 45 min à la piscine pour 900 m (pauses comprises) : faite comme prévu ; 800 m sur 1200 : raccourcie.
            listOf(swim("1", "2026-10-14", 2700, 0.9), swim("2", "2026-10-16", 1800, 0.8), swim("3", "2026-10-17", 1200, null)),
            today,
        )!!
        assertEquals(
            listOf(PlanCompliance.Status.DONE, PlanCompliance.Status.SHORTER, PlanCompliance.Status.SHORTER),
            report.items.map { it.status },
        )
        val text = PlanCompliance.describe(report)
        assertTrue(text, "« Natation S2 » : faite (réalisé 900 m, prévu 900 m)" in text)
        assertTrue(text, "raccourcie (réalisé 800 m, prévu 1200 m)" in text)
        assertTrue(text, "« Natation S1 » : raccourcie (réalisé 20 min, prévu 30 min)" in text)
    }

    @Test
    fun `sans seance prevue dans la fenetre, pas de rapprochement`() {
        assertNull(PlanCompliance.compute(listOf(row("2026-10-01", "EF")), emptyList(), today))
    }
}
