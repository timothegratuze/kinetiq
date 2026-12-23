package com.timot.coroscoach.work

import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.TestListenableWorkerBuilder
import com.timot.coroscoach.agent.AgentMode
import com.timot.coroscoach.data.AiUsage
import com.timot.coroscoach.data.SecureStore
import com.timot.coroscoach.data.Settings
import com.timot.coroscoach.data.db.AiUsageEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.testutil.TestCoachApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Suivi des jetons et plafond journalier : il coupe les analyses automatiques, jamais les discussions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AiUsageTest {
    private val app = ApplicationProvider.getApplicationContext<TestCoachApp>()
    private val container get() = app.container
    private val dao get() = container.db.aiUsage()

    @After
    fun tearDown() = runBlocking { container.settings.update { Settings() } }

    private suspend fun ready(cap: Long) {
        container.secure.put(SecureStore.LLM_API_KEY, "AIza-test")
        container.settings.update { it.copy(aiConsent = true, autoAi = true, aiDailyCap = cap) }
    }

    @Test
    fun `jetons additionnes par jour et par modele`() = runBlocking {
        dao.add("2026-12-23", "a", prompt = 100, cached = 40, output = 10)
        dao.add("2026-12-23", "a", prompt = 200, cached = 0, output = 20)
        dao.add("2026-12-23", "b", prompt = 5, cached = 0, output = 5)
        dao.add("2026-12-22", "a", prompt = 999, cached = 0, output = 1)
        dao.add("2026-12-23", "a", prompt = 7, cached = 0, output = 3, automatic = true)
        assertEquals(AiUsageEntity("2026-12-23", "a", 3, 307, 40, 33, automaticTokens = 10), dao.observeSince("2026-12-23").first().first { it.model == "a" })
        // Plafond : les seules analyses automatiques.
        assertEquals(10L, dao.automaticOn("2026-12-23"))
        assertEquals(0L, dao.automaticOn("2026-12-24"))
    }

    @Test
    fun `plafond atteint - taches de fond coupees jusqu'au lendemain, discussions intactes`() = runBlocking {
        ready(cap = 1_000)
        val today = container.today()
        dao.add(today.minusDays(1).toString(), "m", prompt = 5_000, cached = 0, output = 0, automatic = true)
        // Discussions du jour : hors plafond.
        dao.add(today.toString(), "m", prompt = 50_000, cached = 0, output = 0)
        assertTrue(container.aiAllowed(background = true))
        dao.add(today.toString(), "m", prompt = 900, cached = 0, output = 100, automatic = true)
        assertFalse(container.aiAllowed(background = true))
        assertTrue(container.aiAllowed(background = false))
        // Sans plafond : jamais coupées.
        container.settings.update { it.copy(aiDailyCap = 0) }
        assertTrue(container.aiAllowed(background = true))
    }

    @Test
    fun `briefing de course - reporte a J-2, simple rappel a partir de la veille`() = runBlocking {
        ready(cap = 1_000)
        val today = container.today()
        dao.add(today.toString(), "m", prompt = 2_000, cached = 0, output = 0, automatic = true)
        val soon = container.db.races().insert(RaceEntity(name = "10 km", date = today.plusDays(2).toString()))
        val now = container.db.races().insert(RaceEntity(name = "Semi", date = today.toString()))
        val eve = container.db.races().insert(RaceEntity(name = "Trail", date = today.plusDays(1).toString()))
        assertEquals(0, RaceFlow.briefDueRaces(app, container))
        // Veille : le soir suivant serait après la course, le rappel part tout de suite.
        assertTrue(container.db.races().get(eve)!!.briefSent)
        assertFalse(container.db.races().get(soon)!!.briefSent)
        // Jour J : le rappel part, il n'y a plus de passage suivant.
        assertTrue(container.db.races().get(now)!!.briefSent)
        assertEquals(0, app.coros.count("llm"))
    }

    @Test
    fun `cout estime au prix du jour, partiel quand un modele est sans prix`() {
        val argon = AiUsageEntity("2026-11-30", "gemini-4-argon", 1, 1_000_000, 0, 100_000)
        assertEquals(3.0, AiUsage.total(listOf(argon)).cost, 1e-9)
        assertEquals(6.0, AiUsage.total(listOf(argon.copy(day = "2026-12-01"))).cost, 1e-9)
        assertEquals("1 appel · 1,1 M jetons · environ 3,00 $", AiUsage.describe(AiUsage.total(listOf(argon))))
        val mixed = AiUsage.total(listOf(argon, AiUsageEntity("2026-12-01", "gemini-flash-latest", 2, 900, 0, 50)))
        assertEquals(listOf("gemini-flash-latest"), mixed.unpriced)
        assertEquals("3 appels · 1,1 M jetons · environ 3,00 $, hors modèles sans prix ou sans décompte", AiUsage.describe(mixed))
        // Alias résolu : le coût est complet.
        val flash = AiUsageEntity("2026-12-23", "gemini-flash-latest", 1, 1_000_000, 0, 0)
        assertEquals("1 appel · 1 M jetons · environ 0,75 $", AiUsage.describe(AiUsage.total(listOf(flash), mapOf("gemini-flash-latest" to "gemini-3.8-flash"))))
        // Fournisseur sans décompte : jamais « 0,00 $ ».
        val silent = AiUsage.total(listOf(AiUsageEntity("2026-12-23", "gemini-4-argon", 4)))
        assertEquals(listOf("gemini-4-argon"), silent.unmeasured)
        assertEquals("4 appels · jetons non communiqués", AiUsage.describe(silent))
        assertEquals("aucun appel", AiUsage.describe(AiUsage.total(emptyList())))
    }

    @Test
    fun `libelles des plafonds`() {
        assertEquals(listOf("500 k", "1 M", "2 M", "5 M", "Sans plafond"), AiUsage.CAPS.map(AiUsage::capLabel))
        assertTrue(Settings().aiDailyCap in AiUsage.CAPS)
    }

    @Test
    fun `bilans empeches par le plafond - reportes au lendemain, pas perdus`() = runBlocking {
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(app)
        ready(cap = 1_000)
        app.connectCoros()
        val today = container.today()
        dao.add(today.toString(), "m", prompt = 2_000, cached = 0, output = 0, automatic = true)
        val wm = androidx.work.WorkManager.getInstance(app)
        suspend fun postponed(mode: AgentMode) = wm.getWorkInfosForUniqueWorkFlow(WorkScheduler.tomorrowName(mode, today.plusDays(1))).first().size
        TestListenableWorkerBuilder<MonthlyReviewWorker>(app).build().doWork()
        assertEquals(1, postponed(AgentMode.MONTHLY))
        TestListenableWorkerBuilder<WeeklyReviewWorker>(app).build().doWork()
        assertEquals(1, postponed(AgentMode.WEEKLY))
        // Au lendemain 9 h ; réglage coupé entre-temps, le report ne part pas.
        val info = wm.getWorkInfosForUniqueWorkFlow(WorkScheduler.tomorrowName(AgentMode.MONTHLY, today.plusDays(1))).first().single()
        val expected = java.time.Duration.between(container.now(), today.plusDays(1).atTime(WorkScheduler.POSTPONED_HOUR, 0)).toMillis()
        assertTrue(kotlin.math.abs(info.initialDelayMillis - expected) < 60_000)
        container.settings.update { it.copy(monthlyEnabled = false, aiDailyCap = 0) }
        TestListenableWorkerBuilder<MonthlyReviewWorker>(app).setInputData(androidx.work.workDataOf(CoachRunWorker.KEY_POSTPONED to true)).build().doWork()
        assertEquals(0, app.coros.count("llm"))
    }

    @Test
    fun `reponse du modele - ligne de consommation, automatique ou non selon l'origine`() = runBlocking {
        ready(cap = 0)
        app.coros.onLlm = { "Bien reçu." }
        app.coros.llmUsage = """{"prompt_tokens":100,"completion_tokens":5,"total_tokens":130}"""
        suspend fun turn(automatic: Boolean) {
            val id = container.runner.newConversation(AgentMode.CHAT, "Salut", hiddenTrigger = false)
            assertTrue(container.runner.run(id, automatic = automatic))
        }
        turn(automatic = false)
        val chat = dao.observeSince(container.today().toString()).first().single()
        // 25 jetons de réflexion, présents dans le seul total.
        assertEquals(listOf(1L, 100L, 30L, 0L), listOf(chat.calls.toLong(), chat.promptTokens, chat.outputTokens, chat.automaticTokens))
        assertEquals("gemini-flash-latest", chat.model)
        turn(automatic = true)
        assertEquals(130L, dao.automaticOn(container.today().toString()))
        // Fournisseur sans `usage` : l'appel est compté, pas ses jetons.
        app.coros.llmUsage = null
        turn(automatic = false)
        val last = dao.observeSince(container.today().toString()).first().single()
        assertEquals(3 to 260L, last.calls to last.tokens)
    }

    @Test
    fun `Keystore indisponible - alias inconnu, sans plantage`() = runBlocking {
        ready(cap = 0)
        app.keystoreDown = true
        try {
            assertEquals(null, container.llm.servedModel("gemini-flash-latest"))
        } finally {
            app.keystoreDown = false
        }
    }

    @Test
    fun `alias resolu une fois par semaine, ancienne valeur gardee en cas d'echec`() = runBlocking {
        var asked = 0
        var answer: String? = "gemini-3.8-flash"
        val aliases = com.timot.coroscoach.data.ModelAliases(app) { asked++; answer }
        val day = java.time.LocalDate.of(2026, 12, 23)
        val models = listOf("gemini-flash-latest", "gemini-4-argon")
        assertEquals(mapOf("gemini-flash-latest" to "gemini-3.8-flash"), aliases.targets(models, day))
        aliases.targets(models, day.plusDays(6))
        assertEquals(1, asked)
        answer = null
        assertEquals("gemini-3.8-flash", aliases.targets(models, day.plusDays(8))["gemini-flash-latest"])
        assertEquals(2, asked)
    }
}
