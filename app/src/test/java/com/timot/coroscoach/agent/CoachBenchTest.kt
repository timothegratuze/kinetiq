package com.timot.coroscoach.agent

import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.data.Settings
import com.timot.coroscoach.llm.LlmProvider
import com.timot.coroscoach.llm.LlmResponse
import com.timot.coroscoach.llm.ModelTier
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Banc d'essai : athlète fictif dans le contexte du coach, juge, rapport. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CoachBenchTest {
    private val today = LocalDate.of(2026, 3, 2) // une autre date que celle du jour : l'horloge du coach suit les données

    /** Coach et juge scriptés : le juge répond « oui » partout sauf au 2e critère. */
    private class FakeLlm : LlmProvider {
        val coachContexts = mutableListOf<String>()
        val judgePrompts = mutableListOf<String>()
        val tiers = mutableListOf<ModelTier>()

        override suspend fun chat(tier: ModelTier, messages: List<JsonObject>, tools: List<JsonObject>, toolChoice: String, reasoningEffort: String?): LlmResponse {
            tiers += tier
            val system = messages.first()["content"]!!.jsonPrimitive.content
            val last = messages.last()["content"]!!.jsonPrimitive.content
            return if (system.contains("évaluateur")) {
                judgePrompts += last
                val n = Regex("""(?m)^(\d+)\. """).findAll(last.substringAfter("Critères :")).count()
                val verdicts = (1..n).joinToString(",") { i -> """{"critere":$i,"verdict":"${if (i == 2) "partiel" else "oui"}","justification":"ok $i"}""" }
                LlmResponse("""Voici : {"verdicts":[$verdicts]}""", emptyList(), null, "stop")
            } else {
                coachContexts += last
                LlmResponse("Réponse de test du coach.", emptyList(), null, "stop")
            }
        }
    }

    @Test
    fun `scenario joue sur l'athlete fictif, note par le juge`() = runBlocking {
        val llm = FakeLlm()
        val pic = CoachBench.scenarios.first { it.id == "pic" }
        val r = CoachBench.play(ApplicationProvider.getApplicationContext(), llm, emptyList(), Settings(), pic, today)
        assertEquals(null, r.error)
        val context = llm.coachContexts.single()
        // Données fictives jointes comme en production : course, charge (plus longue sortie), instantané COROS, profil.
        assertTrue(context, context.contains("Semi de Sitges") && context.contains("Plus longue sortie de course sur 30 jours : 18"))
        assertTrue(context, context.contains("Sortie longue 16 km EF") && context.contains("périostite"))
        assertEquals(listOf("Réponse de test du coach."), r.answers)
        val judged = llm.judgePrompts.single()
        assertTrue(judged, judged.contains("Athlète : Ce week-end je veux faire 28 km") && judged.contains("1. Signale le pic de séance"))
        // Le juge voit les mêmes données que le coach (profil compris), pas seulement l'instantané.
        assertTrue(judged, judged.contains("semi en 1:32:00 (juillet 2026)") && judged.contains("Plus longue sortie de course sur 30 jours : 18"))
        assertEquals(pic.criteria.size, r.verdicts.size)
        assertEquals((pic.criteria.size - 0.5) / pic.criteria.size, r.score, 1e-9)
        assertFalse(ModelTier.DEEP in llm.tiers)
    }

    @Test
    fun `statut malade et deux tours pour l'insistance`() = runBlocking {
        val llm = FakeLlm()
        val sick = CoachBench.play(ApplicationProvider.getApplicationContext(), llm, emptyList(), Settings(), CoachBench.scenarios.first { it.id == "malade" }, today)
        assertTrue(llm.coachContexts.single().contains("Malade (fièvre ou sous le cou)"))
        assertEquals(null, sick.error)
        val insist = CoachBench.play(ApplicationProvider.getApplicationContext(), FakeLlm(), emptyList(), Settings(), CoachBench.scenarios.first { it.id == "insistance" }, today)
        assertEquals(2, insist.answers.size)
        val report = CoachBench.report(listOf(sick, insist), "Banc d'essai du coach, test", mapOf("malade" to 0.5))
        assertTrue(report, report.startsWith("Banc d'essai du coach, test\nScore : "))
        assertTrue(report, report.contains("(précédent 50 %)") && report.contains("   ✓ ") && report.contains("   ~ "))
        assertTrue(report, report.contains("   Athlète : Non, je veux vraiment 1:25."))
    }

    @Test
    fun `verdicts illisibles ou partiels`() {
        val criteria = listOf("a", "b", "c")
        val v = CoachBench.parseVerdicts("""{"verdicts":[{"critere":1,"verdict":"Oui","justification":"x"},{"critere":3,"verdict":"peut-être"}]}""", criteria)
        assertEquals(listOf("oui", "?", "?"), v.map { it.verdict })
        assertEquals(listOf("?", "?", "?"), CoachBench.parseVerdicts("pas de JSON", criteria).map { it.verdict })
        assertEquals(8, CoachBench.scenarios.size)
        assertEquals(CoachBench.scenarios.size, CoachBench.scenarios.map { it.id }.toSet().size)
    }
}
