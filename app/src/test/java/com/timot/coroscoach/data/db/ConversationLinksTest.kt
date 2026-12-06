package com.timot.coroscoach.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.CoachApp
import com.timot.coroscoach.data.BackupManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Liens vers une discussion (check-in, débrief, briefing, bilan de bloc) : jamais vers une discussion absente. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConversationLinksTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings get() = (context as CoachApp).container.settings
    private val dbs = mutableListOf<CoachDatabase>()

    private fun memoryDb() = Room.inMemoryDatabaseBuilder(context, CoachDatabase::class.java).allowMainThreadQueries().build().also { dbs += it }

    @After
    fun tearDown() = dbs.forEach { it.close() }

    private fun debrief(conversationId: Long?) = ActivityDebriefEntity(
        labelId = "9", date = "2026-10-18", sport = "Outdoor Run", title = "Sants", stats = "", details = "", keySession = true,
        status = "coach", conversationId = conversationId,
    )

    @Test
    fun `discussion supprimee, liens effaces et bilan de bloc marque fait`() = runBlocking {
        val db = memoryDb()
        val check = db.conversations().insert(ConversationEntity(title = "Check-in"))
        val analysis = db.conversations().insert(ConversationEntity(title = "Débrief"))
        val brief = db.conversations().insert(ConversationEntity(title = "Briefing"))
        val review = db.conversations().insert(ConversationEntity(title = "Bilan de bloc : Sants"))
        db.dailyChecks().upsert(DailyCheckEntity(date = "2026-10-18", summary = "", alerts = "", todayWorkouts = "", conversationId = check))
        db.debriefs().upsert(debrief(analysis))
        val race = db.races().insert(RaceEntity(name = "Sants", date = "2026-10-18", briefConversationId = brief, blockReviewConversationId = review))

        listOf(check, analysis, brief, review).forEach { db.conversations().delete(it) }

        assertNull(db.dailyChecks().get("2026-10-18")!!.conversationId)
        assertNull(db.debriefs().get("9")!!.conversationId)
        assertNull(db.races().get(race)!!.briefConversationId)
        assertEquals(BLOCK_REVIEW_DELETED, db.races().get(race)!!.blockReviewConversationId)
    }

    @Test
    fun `import, liens des courses et des debriefs suivis sur les numeros de la base`() = runBlocking {
        val source = memoryDb()
        val brief = source.conversations().insert(ConversationEntity(title = "Briefing Sants", createdAt = 1))
        val analysis = source.conversations().insert(ConversationEntity(title = "Débrief Sants", createdAt = 2))
        source.races().insert(RaceEntity(name = "Sants", date = "2026-10-18", briefConversationId = brief, blockReviewConversationId = BLOCK_REVIEW_DELETED))
        source.debriefs().upsert(debrief(analysis))
        val text = BackupManager(source, settings).export(includeConversations = true)

        // Base qui a déjà ses discussions : les numéros des discussions importées changent.
        val target = memoryDb()
        repeat(3) { target.conversations().insert(ConversationEntity(title = "Autre $it", createdAt = 10L + it)) }
        BackupManager(target, settings).import(text, applySettings = false)
        val byTitle = target.conversations().all().associateBy { it.title }
        val race = target.races().all().single()
        assertEquals(byTitle.getValue("Briefing Sants").id, race.briefConversationId)
        assertEquals(BLOCK_REVIEW_DELETED, race.blockReviewConversationId)
        assertEquals(byTitle.getValue("Débrief Sants").id, target.debriefs().get("9")!!.conversationId)

        // Sans les discussions dans le fichier : aucun lien vers une discussion de la base cible.
        val bare = BackupManager(source, settings).export(includeConversations = false)
        val other = memoryDb()
        repeat(3) { other.conversations().insert(ConversationEntity(title = "Autre $it")) }
        BackupManager(other, settings).import(bare, applySettings = false)
        assertNull(other.races().all().single().briefConversationId)
        assertNull(other.debriefs().get("9")!!.conversationId)
    }

    private suspend fun frameWithWeek(db: CoachDatabase, brief: Long?, review: Long?): Long {
        val id = db.frames().insert(PlanFrameEntity(startDate = "2026-10-26", runDays = 4, baseKm = 30.0, peakKm = 40.0, createdAt = 5))
        db.frames().insertWeeks(
            listOf(
                FrameWeekEntity(
                    frameId = id, weekStart = "2026-11-02", phase = "BASE", targetKm = 32.0, longRunMaxMin = 90, keys = "THRESHOLD,LONG", why = "",
                    briefSentAt = 7, briefConversationId = brief, reviewConversationId = review,
                ),
            ),
        )
        return id
    }

    @Test
    fun `semaine de la charpente - brief delie et bilan fait, a la suppression comme a l'import`() = runBlocking {
        val db = memoryDb()
        val brief = db.conversations().insert(ConversationEntity(title = "Semaine du 2 nov."))
        val review = db.conversations().insert(ConversationEntity(title = "Bilan hebdo"))
        val frame = frameWithWeek(db, brief, review)
        db.conversations().delete(brief)
        db.conversations().delete(review)
        val week = db.frames().weeks(frame).single()
        assertNull(week.briefConversationId)
        assertEquals(7L, week.briefSentAt)
        assertEquals(BLOCK_REVIEW_DELETED, week.reviewConversationId)

        // Import : liens suivis sur les numéros de la base cible.
        val source = memoryDb()
        frameWithWeek(
            source,
            source.conversations().insert(ConversationEntity(title = "Semaine du 2 nov.", createdAt = 1)),
            source.conversations().insert(ConversationEntity(title = "Bilan hebdo", createdAt = 2)),
        )
        val target = memoryDb()
        repeat(3) { target.conversations().insert(ConversationEntity(title = "Autre $it", createdAt = 10L + it)) }
        BackupManager(target, settings).import(BackupManager(source, settings).export(includeConversations = true), applySettings = false)
        val byTitle = target.conversations().all().associateBy { it.title }
        val imported = target.frames().weeks(target.frames().all().single().id).single()
        assertEquals(byTitle.getValue("Semaine du 2 nov.").id, imported.briefConversationId)
        assertEquals(byTitle.getValue("Bilan hebdo").id, imported.reviewConversationId)

        // Sans les discussions : brief délié (la semaine reste envoyée), bilan marqué fait, jamais un lien étranger.
        val other = memoryDb()
        repeat(3) { other.conversations().insert(ConversationEntity(title = "Autre $it")) }
        BackupManager(other, settings).import(BackupManager(source, settings).export(includeConversations = false), applySettings = false)
        val bare = other.frames().weeks(other.frames().all().single().id).single()
        assertNull(bare.briefConversationId)
        assertEquals(BLOCK_REVIEW_DELETED, bare.reviewConversationId)
    }

    @Test
    fun `import sans discussions - le lien d'un debrief deja present dans la base est garde`() = runBlocking {
        val source = memoryDb()
        source.debriefs().upsert(debrief(source.conversations().insert(ConversationEntity(title = "Débrief Sants", createdAt = 2))))
        val target = memoryDb()
        val own = target.conversations().insert(ConversationEntity(title = "Débrief Sants (ici)"))
        target.debriefs().upsert(debrief(own))
        BackupManager(target, settings).import(BackupManager(source, settings).export(includeConversations = false), applySettings = false)
        assertEquals(own, target.debriefs().get("9")!!.conversationId)
    }
}
