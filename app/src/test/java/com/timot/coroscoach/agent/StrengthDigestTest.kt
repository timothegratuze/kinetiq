package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.StrengthSessionEntity
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class StrengthDigestTest {
    private val today = LocalDate.of(2026, 12, 1)

    private fun session(id: String, date: LocalDate, vararg labels: StrengthLabel): StrengthSessionEntity =
        StrengthParser.summarize(StrengthEntry.placeholder(id, date), emptyList(), labels.toList())

    @Test
    fun `muscu des 4 semaines - seances recentes, series par groupe, 1RM estime`() {
        val sessions = listOf(
            session("a", today.minusDays(20), StrengthLabel("Squat", 5, reps = 5, weightKg = 95.0, rpe = 8.0)),
            session("manual-2026-11-30-1", today.minusDays(1), StrengthLabel("Squat", 5, reps = 5, weightKg = 100.0, rpe = 9.0), StrengthLabel("Soulevé de terre", 3, reps = 5, weightKg = 140.0)),
            // Hors période : ignorée.
            session("old", today.minusDays(40), StrengthLabel("Squat", 5, reps = 5, weightKg = 80.0)),
        )
        val text = StrengthDigest.describe(sessions, today)!!
        assertTrue(text, text.startsWith("2 séance(s) sur 4 semaines (dont 1 saisie(s) dans l'app)"))
        assertTrue(text, text.contains("- 30/11 : Squat 5 séries, 25 rép. (meilleure série 5 × 100 kg, RPE 9) ; Soulevé de terre 3 séries"))
        assertTrue(text, text.contains("quadriceps 2,5"))
        assertTrue(text, text.contains("ischios / fessiers 0,8"))
        assertTrue(text, text.contains("- Squat : 116,7 kg le 30/11, +5,8 kg depuis le 11/11"))
        // La séance du 11/11 n'est pas détaillée (plus de 7 jours).
        assertTrue(text, !text.contains("- 11/11 :"))
        // Même cible que l'écran « Mes records » : RPE 9 → une répétition de plus ; sans RPE → une répétition de plus.
        assertTrue(text, text.contains("Cible de la prochaine séance (écran « Mes records », règle de l'app) :"))
        assertTrue(text, text.contains("- Squat : 6 × 100 kg (dernière fois 5 × 100 kg à RPE 9)"))
        assertTrue(text, text.contains("- Soulevé de terre : 6 × 140 kg (dernière fois 5 × 140 kg)"))
    }

    @Test
    fun `version courte du check-in - derniere seance et cible`() {
        val sessions = listOf(
            session("a", today.minusDays(8), StrengthLabel("Squat", 5, reps = 5, weightKg = 95.0, rpe = 8.0)),
            session("manual-2026-11-30-1", today.minusDays(1), StrengthLabel("Squat", 5, reps = 5, weightKg = 100.0, rpe = 9.0)),
        )
        val text = StrengthDigest.brief(sessions, today)!!
        assertTrue(text, text.startsWith("Dernière séance (30/11) : Squat 5 séries, 25 rép. (meilleure série 5 × 100 kg, RPE 9). 2 séance(s) sur 4 semaines."))
        assertTrue(text, text.contains("- Squat : 6 × 100 kg (dernière fois 5 × 100 kg à RPE 9)"))
        // Pas de séries par groupe ni de 1RM : la section complète reste hors du check-in.
        assertTrue(text, !text.contains("1RM estimé") && !text.contains("Séries par semaine"))
        assertNull(StrengthDigest.brief(emptyList(), today))
    }

    @Test
    fun `seance libre non detaillee signalee, rien sans muscu`() {
        val free = StrengthSessionEntity("4809", today.toString(), 3000.0, 15, 150, 0)
        val text = StrengthDigest.describe(listOf(free), today)!!
        assertTrue(text, text.contains("15 séries non détaillées"))
        assertTrue(text, text.contains("1 séance(s) libre(s) sans exercices déclarés"))
        assertNull(StrengthDigest.describe(emptyList(), today))
    }
}
