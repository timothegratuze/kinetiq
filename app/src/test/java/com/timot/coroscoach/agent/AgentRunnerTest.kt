package com.timot.coroscoach.agent

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.data.Settings
import com.timot.coroscoach.data.db.ActionStatus
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.ConversationEntity
import com.timot.coroscoach.data.db.Events
import com.timot.coroscoach.data.db.MessageEntity
import com.timot.coroscoach.data.db.PendingActionEntity
import com.timot.coroscoach.data.db.Role
import com.timot.coroscoach.llm.LlmProvider
import com.timot.coroscoach.llm.LlmResponse
import com.timot.coroscoach.llm.ModelTier
import com.timot.coroscoach.mcp.ToolOutcome
import com.timot.coroscoach.mcp.UncertainWriteException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

/** Validation des écritures COROS et issue des tours automatiques (sans IA ni réseau). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AgentRunnerTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), CoachDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    /** IA qui échoue toujours, et compte ses appels (une validation ne doit pas l'appeler). */
    private class FailingLlm : LlmProvider {
        val calls = AtomicInteger()
        override suspend fun chat(
            tier: ModelTier,
            messages: List<JsonObject>,
            tools: List<JsonObject>,
            toolChoice: String,
            reasoningEffort: String?,
        ): LlmResponse {
            calls.incrementAndGet()
            error("quota épuisé (429)")
        }
    }

    private class NoCoros : CorosTools {
        override suspend fun tools() = emptyList<ToolSpec>()
        override suspend fun call(name: String, arguments: JsonObject) = ToolOutcome("{}", isError = false)
        override suspend fun snapshot() = "snap"
    }

    private val llm = FailingLlm()
    private val writes = AtomicInteger()
    private val invalidations = AtomicInteger()

    /** COROS dont le calendrier se lit (vide). */
    private class EmptySchedule : CorosTools {
        override suspend fun tools() = listOf(ToolSpec(SnapshotSection.SCHEDULE.tool, "", JsonObject(emptyMap()), emptyList(), null, true))
        override suspend fun call(name: String, arguments: JsonObject) = ToolOutcome("", isError = false)
        override suspend fun snapshot() = "snap"
    }

    private fun runner(coros: CorosTools = NoCoros(), write: suspend (String, JsonObject) -> ToolOutcome) = AgentRunner(
        scope,
        db,
        CoachAgent(llm, coros, db, { Settings() }, LocalTools(db) { "snap" }),
        writeCoros = { name, args -> writes.incrementAndGet(); write(name, args) },
        invalidateCache = { invalidations.incrementAndGet() },
    )

    private suspend fun proposal(): Pair<Long, Long> {
        val conv = db.conversations().insert(ConversationEntity(title = "Allègement"))
        val id = db.actions().insert(
            PendingActionEntity(conversationId = conv, toolCallId = "c1", toolName = "updateScheduledWorkout", argumentsJson = """{"scheduleId":"42"}""", title = "Footing 40 min"),
        )
        return conv to id
    }

    @Test
    fun `proposition locale validee - appliquee dans l'app, COROS non touche`() = runBlocking {
        db.profile().upsert(com.timot.coroscoach.data.db.AthleteProfileEntity(injuries = "Tendinite d'Achille (2025)"))
        val conv = db.conversations().insert(ConversationEntity(title = "Profil"))
        // Cartes telles que le coach les crée : avant / après calculés par l'app.
        suspend fun card(id: String, args: String, title: String): PendingActionEntity {
            val preview = LocalTools(db) { "snap" }.preview(LocalTools.UPDATE_PROFILE, kotlinx.serialization.json.Json.parseToJsonElement(args) as JsonObject) as LocalTools.Preview.Card
            return PendingActionEntity(
                conversationId = conv, toolCallId = id, toolName = LocalTools.UPDATE_PROFILE, argumentsJson = args, title = title,
                before = preview.before, after = preview.after,
            )
        }
        val ok = db.actions().insert(card("p1", """{"injuries":"RAS"}""", "Profil : Blessures"))
        val refused = db.actions().insert(card("p2", """{"goals":"Sub 40 au 10 km"}""", "Profil : Objectifs"))
        val r = runner { _, _ -> ToolOutcome("ne doit pas partir", isError = false) }

        r.approve(ok).join()
        r.reject(refused).join()

        assertEquals(ActionStatus.EXECUTED, db.actions().get(ok)!!.status)
        assertEquals("RAS", db.profile().get()!!.injuries)
        // Refusée : le profil n'a pas bougé.
        assertEquals(ActionStatus.REJECTED, db.actions().get(refused)!!.status)
        assertEquals("", db.profile().get()!!.goals)
        // Écriture dans l'app : rien n'est envoyé à COROS, le cache COROS n'est pas relu.
        assertEquals(0, writes.get())
        assertEquals(0, invalidations.get())
        val messages = db.messages().list(conv)
        assertTrue(messages.any { it.role == Role.EVENT && it.content == "Appliqué : « Profil : Blessures »." })
        assertTrue(messages.any { it.hidden && it.content!!.contains("appliquée dans l'app") })
        assertTrue(messages.any { it.hidden && it.content!!.endsWith("« Profil : Objectifs ». Rien n'a été modifié dans l'app.") })
    }

    @Test
    fun `lot valide d'un toucher - envoi dans l'ordre, decochees refusees, arret sur issue inconnue`() = runBlocking {
        val conv = db.conversations().insert(ConversationEntity(title = "Semaine"))
        val ids = listOf("Lundi", "Mardi", "Jeudi", "Samedi").map { day ->
            db.actions().insert(PendingActionEntity(conversationId = conv, toolCallId = day, toolName = "createScheduledWorkout", argumentsJson = """{"day":"$day"}""", title = day, batchId = 7))
        }
        val sent = mutableListOf<String>()
        val r = runner { _, args ->
            val day = args["day"].toString().trim('"')
            sent += day
            if (day == "Jeudi") throw UncertainWriteException(java.net.SocketTimeoutException("timeout")) else ToolOutcome("ok", isError = false)
        }
        r.approveBatch(ids, excluded = setOf(ids[1])).join()
        assertEquals(listOf("Lundi", "Jeudi"), sent)
        assertEquals(
            listOf(ActionStatus.EXECUTED, ActionStatus.REJECTED, ActionStatus.UNKNOWN, ActionStatus.PENDING),
            ids.map { db.actions().get(it)!!.status },
        )
        assertTrue(db.messages().list(conv).any { it.hidden && it.content!!.startsWith("[Système] L'athlète a refusé la proposition #${ids[1]} « Mardi »") })
    }

    @Test
    fun `double tap, une seule ecriture COROS, sans appel a l'IA`() = runBlocking {
        val (conv, id) = proposal()
        // Second toucher pendant l'écriture du premier, à coup sûr (sans délai réel).
        val writing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val r = runner { _, _ -> writing.complete(Unit); release.await(); ToolOutcome("""{"result":"ok"}""", isError = false) }
        val first = r.approve(id)
        withTimeout(5_000) { writing.await() }
        withTimeout(5_000) { r.approve(id).join() }
        release.complete(Unit)
        first.join()
        assertEquals(1, writes.get())
        assertEquals(1, invalidations.get())
        assertEquals(0, llm.calls.get())
        assertEquals(ActionStatus.EXECUTED, db.actions().get(id)!!.status)
        val messages = db.messages().list(conv)
        assertTrue(messages.any { it.role == Role.USER && it.hidden && it.content!!.startsWith("[Système] L'athlète a validé") })
        assertTrue(messages.any { it.role == Role.EVENT && it.content!!.startsWith("Appliqué dans COROS : « Footing 40 min »") })
    }

    @Test
    fun `refus de COROS, proposition en echec puis revalidable`() = runBlocking {
        val (conv, id) = proposal()
        var first = true
        val r = runner { _, _ -> if (first) { first = false; ToolOutcome("Editable via MCP: no", isError = true) } else ToolOutcome("ok", isError = false) }
        r.approve(id).join()
        assertEquals(ActionStatus.FAILED, db.actions().get(id)!!.status)
        assertEquals(0, invalidations.get())
        assertTrue(db.messages().list(conv).any { it.role == Role.EVENT && it.content!!.startsWith("Échec : « Footing 40 min » refusé par COROS") })
        r.approve(id).join()
        assertEquals(ActionStatus.EXECUTED, db.actions().get(id)!!.status)
        assertEquals(2, writes.get())
    }

    @Test
    fun `envoi sans reponse, issue inconnue, jamais renvoye d'office`() = runBlocking {
        val (conv, id) = proposal()
        val r = runner { _, _ -> throw UncertainWriteException(java.net.SocketTimeoutException("timeout")) }
        r.approve(id).join()
        assertEquals(ActionStatus.UNKNOWN, db.actions().get(id)!!.status)
        // COROS a pu changer : le cache est relu.
        assertEquals(1, invalidations.get())
        val note = db.messages().list(conv).last { it.role == Role.USER && it.hidden }.content!!
        assertTrue(note, note.contains("Ne la repropose pas telle quelle") && !note.contains("propose une correction"))
        assertTrue(db.messages().list(conv).none { it.role == Role.EVENT && com.timot.coroscoach.data.db.Events.isFailure(it.content) })
        // Un nouveau tap « Valider » ne renvoie rien tant que l'athlète n'a pas tranché.
        r.approve(id).join()
        assertEquals(1, writes.get())
        assertEquals(ActionStatus.UNKNOWN, db.actions().get(id)!!.status)
    }

    @Test
    fun `issue inconnue tranchee par l'athlete`() = runBlocking {
        val (conv, present) = proposal()
        val absent = db.actions().insert(
            PendingActionEntity(conversationId = conv, toolCallId = "c2", toolName = "createScheduledWorkout", argumentsJson = "{}", title = "Seuil", status = ActionStatus.UNKNOWN),
        )
        db.actions().update(db.actions().get(present)!!.copy(status = ActionStatus.UNKNOWN))
        val r = runner { _, _ -> ToolOutcome("ok", isError = false) }
        r.resolveUnknown(present, applied = true).join()
        assertEquals(ActionStatus.EXECUTED, db.actions().get(present)!!.status)
        assertEquals(0, writes.get())
        assertTrue(db.messages().list(conv).any { it.role == Role.EVENT && it.content == "Constaté dans COROS : « Footing 40 min »." })
        r.resolveUnknown(absent, applied = false).join()
        assertEquals(ActionStatus.EXECUTED, db.actions().get(absent)!!.status)
        assertEquals(1, writes.get())
        // Déjà tranchée : un second tap ne fait rien.
        r.resolveUnknown(absent, applied = false).join()
        assertEquals(1, writes.get())
    }

    @Test
    fun `envoi interrompu par la mort du processus repris en issue inconnue`() = runBlocking {
        val (conv, id) = proposal()
        db.actions().update(db.actions().get(id)!!.copy(status = ActionStatus.EXECUTING, updatedAt = System.currentTimeMillis() - 60_000))
        val r = runner { _, _ -> ToolOutcome("ok", isError = false) }
        r.recoverInterrupted()
        assertEquals(ActionStatus.UNKNOWN, db.actions().get(id)!!.status)
        assertTrue(db.messages().list(conv).any { it.role == Role.EVENT && it.content!!.startsWith("Issue inconnue pour « Footing 40 min »") })
        assertEquals(0, writes.get())
    }

    @Test
    fun `refus par l'athlete, rien ne part vers COROS`() = runBlocking {
        val (_, id) = proposal()
        val r = runner { _, _ -> ToolOutcome("ok", isError = false) }
        r.reject(id).join()
        r.approve(id).join()
        assertEquals(ActionStatus.REJECTED, db.actions().get(id)!!.status)
        assertEquals(0, writes.get())
    }

    @Test
    fun `tour en echec, cause affichee et discussion automatique vide supprimee`() = runBlocking {
        val r = runner { _, _ -> ToolOutcome("ok", isError = false) }
        val auto = db.conversations().insert(ConversationEntity(title = "Bilan hebdo"))
        db.messages().insert(MessageEntity(conversationId = auto, role = Role.USER, hidden = true, content = Prompts.WEEKLY_TRIGGER))
        assertFalse(r.run(auto))
        assertNull(r.visibleReply(auto))
        assertTrue(r.lastError(auto)!!, r.lastError(auto)!!.contains("quota"))
        assertTrue(r.discardIfEmpty(auto))
        assertNull(db.conversations().get(auto))

        // Une discussion où l'athlète a écrit est gardée, même sans réponse.
        val chat = db.conversations().insert(ConversationEntity(title = "Question"))
        db.messages().insert(MessageEntity(conversationId = chat, role = Role.USER, content = "Je peux courir demain ?"))
        assertFalse(r.run(chat))
        assertFalse(r.discardIfEmpty(chat))
        assertNotNull(db.conversations().get(chat))
    }

    @Test
    fun `reponse arretee par l'athlete - plus d'appel a l'IA, arret note, relance possible`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val slow = object : LlmProvider {
            override suspend fun chat(tier: ModelTier, messages: List<JsonObject>, tools: List<JsonObject>, toolChoice: String, reasoningEffort: String?): LlmResponse {
                if (calls.incrementAndGet() > 1) return LlmResponse("Oui, 40 min facile.", emptyList(), null, "stop")
                started.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
        }
        val r = AgentRunner(scope, db, CoachAgent(slow, NoCoros(), db, { Settings() }, LocalTools(db) { "snap" }), writeCoros = { _, _ -> ToolOutcome("ok", false) }, invalidateCache = {})
        val conv = db.conversations().insert(ConversationEntity(title = "Discussion"))
        val job = r.send(conv, "Je peux courir demain ?")
        withTimeout(5_000) { started.await() }
        assertEquals(setOf(conv), r.stoppable.value)
        r.stop(conv)
        withTimeout(5_000) { job.join() }
        assertEquals(emptySet<Long>(), r.stoppable.value)
        assertEquals(emptySet<Long>(), r.running.value)
        val last = db.messages().list(conv).last()
        assertEquals(Role.EVENT to Events.STOPPED, last.role to last.content)
        assertNull(r.lastError(conv))
        // Relancé : la réponse arrive, sans retaper la question.
        withTimeout(5_000) { r.launch(conv).join() }
        assertEquals("Oui, 40 min facile.", r.visibleReply(conv))
        assertEquals(1, db.messages().list(conv).count { it.content == Events.STOPPED })
        // Rien en cours : sans effet.
        r.stop(conv)
        assertEquals(1, db.messages().list(conv).count { it.content == Events.STOPPED })
    }

    @Test
    fun `tour d'une tache de fond - pas arretable depuis la discussion`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val slow = object : LlmProvider {
            override suspend fun chat(tier: ModelTier, messages: List<JsonObject>, tools: List<JsonObject>, toolChoice: String, reasoningEffort: String?): LlmResponse {
                started.complete(Unit)
                release.await()
                return LlmResponse("Bilan fait.", emptyList(), null, "stop")
            }
        }
        val r = AgentRunner(scope, db, CoachAgent(slow, NoCoros(), db, { Settings() }, LocalTools(db) { "snap" }), writeCoros = { _, _ -> ToolOutcome("ok", false) }, invalidateCache = {})
        val conv = db.conversations().insert(ConversationEntity(title = "Bilan hebdo"))
        db.messages().insert(MessageEntity(conversationId = conv, role = Role.USER, hidden = true, content = Prompts.WEEKLY_TRIGGER))
        val job = scope.launch { r.run(conv, automatic = true) }
        withTimeout(5_000) { started.await() }
        assertEquals(emptySet<Long>(), r.stoppable.value)
        r.stop(conv)
        release.complete(Unit)
        withTimeout(5_000) { job.join() }
        assertEquals("Bilan fait.", r.visibleReply(conv))
    }

    @Test
    fun `envoi puis ecran quitte aussitot, message et discussion gardes`() = runBlocking {
        val r = runner { _, _ -> ToolOutcome("ok", isError = false) }
        val conv = db.conversations().insert(ConversationEntity(title = "Discussion"))
        // Ordre de l'écran : envoi, puis suppression de la discussion vide au départ de l'écran.
        val job = r.send(conv, "Je peux courir demain ?")
        assertFalse(r.discardIfUnused(conv))
        job.join()
        assertNotNull(db.conversations().get(conv))
        assertTrue(db.messages().list(conv).any { it.role == Role.USER && it.content == "Je peux courir demain ?" })
        // Discussion ouverte puis quittée sans rien envoyer : supprimée.
        val empty = db.conversations().insert(ConversationEntity(title = "Brouillon"))
        assertTrue(r.discardIfUnused(empty))
        assertNull(db.conversations().get(empty))
    }

    @Test
    fun `tour automatique sans COROS, aucun appel a l'IA et tache a retenter`() = runBlocking {
        val down = object : CorosTools {
            override suspend fun tools(): List<ToolSpec>? = null
            override suspend fun call(name: String, arguments: JsonObject) = ToolOutcome("{}", isError = true)
            override suspend fun snapshot(): String? = null
        }
        val r = AgentRunner(scope, db, CoachAgent(llm, down, db, { Settings() }, LocalTools(db) { "snap" }), writeCoros = { _, _ -> ToolOutcome("ok", false) }, invalidateCache = {})
        val weekly = db.conversations().insert(ConversationEntity(title = "Bilan hebdo", kind = com.timot.coroscoach.data.db.ConversationKind.WEEKLY))
        db.messages().insert(MessageEntity(conversationId = weekly, role = Role.USER, hidden = true, content = Prompts.WEEKLY_TRIGGER))
        assertFalse(r.run(weekly))
        assertEquals(0, llm.calls.get())
        assertTrue(r.lastError(weekly)!!, r.lastError(weekly)!!.contains("COROS"))
    }

    @Test
    fun `repere d'echec en texte, anciens messages reconnus`() {
        assertTrue(com.timot.coroscoach.data.db.Events.isFailure("Échec : quota épuisé (429)"))
        assertTrue(com.timot.coroscoach.data.db.Events.isFailure("⚠️ quota épuisé (429)"))
        assertFalse(com.timot.coroscoach.data.db.Events.isFailure("Appliqué dans COROS : « Footing »"))
        assertEquals("quota épuisé (429)", com.timot.coroscoach.data.db.Events.cause("⚠️ quota épuisé (429)"))
    }

    @Test
    fun `requetes ciblees - derniere reponse visible, dernier echec, echange visible, sans lire toute la discussion`() = runBlocking {
        val conv = db.conversations().insert(ConversationEntity(title = "Check-in"))
        val m = db.messages()
        val r = runner { _, _ -> ToolOutcome("ok", isError = false) }
        assertFalse(m.exists(conv))
        m.insert(MessageEntity(conversationId = conv, role = Role.USER, content = "[déclencheur]", hidden = true))
        assertTrue(m.exists(conv))
        assertFalse(m.hasVisibleUser(conv))
        assertFalse(m.hasVisibleExchange(conv))
        m.insert(MessageEntity(conversationId = conv, role = Role.ASSISTANT, content = "Feu vert pour le seuil"))
        // Appel d'outil (sans texte), réponse masquée, réponse vide : jamais retenus comme dernière réponse.
        m.insert(MessageEntity(conversationId = conv, role = Role.ASSISTANT, content = null, toolCallsJson = "[]"))
        m.insert(MessageEntity(conversationId = conv, role = Role.ASSISTANT, content = "Masquée", hidden = true))
        m.insert(MessageEntity(conversationId = conv, role = Role.ASSISTANT, content = " \n\t"))
        m.insert(MessageEntity(conversationId = conv, role = Role.EVENT, content = Events.LEGACY_FAILURE + "\uFE0F ancien échec"))
        m.insert(MessageEntity(conversationId = conv, role = Role.EVENT, content = "Appliqué dans COROS : « Footing »"))
        assertEquals("Feu vert pour le seuil", r.visibleReply(conv))
        assertEquals("ancien échec", r.lastError(conv))
        assertTrue(m.hasVisibleExchange(conv))
        assertFalse(m.hasVisibleUser(conv))
        m.insert(MessageEntity(conversationId = conv, role = Role.EVENT, content = Events.FAILURE + "quota épuisé"))
        assertEquals("quota épuisé", r.lastError(conv))
        m.insert(MessageEntity(conversationId = conv, role = Role.USER, content = "Je peux courir ?"))
        assertTrue(m.hasVisibleUser(conv))
    }

    @Test
    fun `echec du tour - cle ou jeton masque avant d'aller en base`() = runBlocking {
        val leaky = object : LlmProvider {
            override suspend fun chat(
                tier: ModelTier,
                messages: List<JsonObject>,
                tools: List<JsonObject>,
                toolChoice: String,
                reasoningEffort: String?,
            ): LlmResponse = error("HTTP 400 : clé AIzaSyA1234567890abcdefghijklmnop refusée, Bearer abc.def.ghi")
        }
        val r = AgentRunner(scope, db, CoachAgent(leaky, NoCoros(), db, { Settings() }, LocalTools(db) { "snap" }), writeCoros = { _, _ -> ToolOutcome("ok", false) }, invalidateCache = {})
        val conv = db.conversations().insert(ConversationEntity(title = "Question"))
        db.messages().insert(MessageEntity(conversationId = conv, role = Role.USER, content = "Je peux courir ?"))
        assertFalse(r.run(conv))
        val error = r.lastError(conv)!!
        assertFalse(error, error.contains("AIzaSy") || error.contains("abc.def.ghi"))
        assertTrue(error, error.contains("HTTP 400"))
    }

    /** Séance de course datée, proposée il y a [ageHours] h. */
    private suspend fun dated(date: java.time.LocalDate, ageHours: Long, meters: Int = 6_000): Long {
        val conv = db.conversations().insert(ConversationEntity(title = "Semaine"))
        val args = """{"course":{"courseName":"Footing","courseDescription":"d","sportType":1,"sections":[{"sectionType":2,"targetType":1,"targetValue":$meters,"intensityType":1,"sectionIntensity":2}]},"date":"${date.toString().replace("-", "")}"}"""
        return db.actions().insert(
            PendingActionEntity(
                conversationId = conv, toolCallId = "c", toolName = "createScheduledWorkout", argumentsJson = args, title = "Footing",
                createdAt = System.currentTimeMillis() - ageHours * 3_600_000,
            ),
        )
    }

    @Test
    fun `seance dont la date est passee - jamais envoyee`() = runBlocking {
        val id = dated(java.time.LocalDate.now().minusDays(1), ageHours = 20)
        runner { _, _ -> ToolOutcome("ok", isError = false) }.approve(id).join()
        assertEquals(0, writes.get())
        val action = db.actions().get(id)!!
        assertEquals(ActionStatus.FAILED, action.status)
        assertTrue(action.resultText!!, action.resultText!!.startsWith("Non envoyée : La date de cette séance est passée"))
        assertTrue(db.messages().list(action.conversationId).any { it.role == Role.USER && it.hidden && it.content!!.contains("n'a PAS été envoyée") })
    }

    @Test
    fun `carte ancienne - relue par le correcteur, bloquee hors des regles, envoyee sinon`() = runBlocking {
        val day = java.time.LocalDate.now().plusDays(3)
        val r = runner(EmptySchedule()) { _, _ -> ToolOutcome("ok", isError = false) }
        // Plus longue sortie récente : 10 km. 40 km dépasse la règle des 10 %.
        db.metrics().upsertActivities(listOf(com.timot.coroscoach.data.db.ActivityLogEntity("r1", java.time.LocalDate.now().minusDays(3).toString(), "Outdoor Run", "Footing", 3300, 10.0)))
        val old = dated(day, ageHours = 8, meters = 40_000)
        r.approve(old).join()
        assertEquals(0, writes.get())
        assertEquals(ActionStatus.FAILED, db.actions().get(old)!!.status)
        // La même, tout juste proposée : elle vient d'être contrôlée, pas de seconde lecture.
        r.approve(dated(day, ageHours = 1, meters = 40_000)).join()
        assertEquals(1, writes.get())
        // Ancienne mais toujours dans les règles : envoyée.
        r.approve(dated(day, ageHours = 8, meters = 5_000)).join()
        assertEquals(2, writes.get())
        // Calendrier illisible : rien ne part sans vérification.
        val unread = dated(day, ageHours = 8, meters = 5_000)
        runner { _, _ -> ToolOutcome("ok", isError = false) }.approve(unread).join()
        assertEquals(2, writes.get())
        assertTrue(db.actions().get(unread)!!.resultText!!.contains("illisible"))
    }
}
