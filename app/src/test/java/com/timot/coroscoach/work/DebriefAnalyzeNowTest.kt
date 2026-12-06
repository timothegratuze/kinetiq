package com.timot.coroscoach.work

import android.Manifest
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import com.timot.coroscoach.data.SecureStore
import com.timot.coroscoach.data.db.ActivityDebriefEntity
import com.timot.coroscoach.data.db.DebriefStatus
import com.timot.coroscoach.testutil.TestCoachApp
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDate

/** « Enregistrer + analyse IA » depuis l'écran Débrief : discussion créée tout de suite, tour lancé dans l'app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DebriefAnalyzeNowTest {
    private val app = ApplicationProvider.getApplicationContext<TestCoachApp>()
    private val container get() = app.container
    private val today = LocalDate.now().toString()
    private val debrief = ActivityDebriefEntity(
        labelId = "88", date = today, sport = "Outdoor Run", sportType = "100", title = "Seuil 3 x 10'", stats = "12 km",
        details = "Seuil 3 x 10'", keySession = true, status = DebriefStatus.CHOICE, rpe = 7,
    )

    @Before
    fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
    }

    @Test
    fun `discussion creee tout de suite, saisie de l'ecran transmise au coach`() = runBlocking {
        app.connectCoros()
        container.secure.put(SecureStore.LLM_API_KEY, "AIza-test")
        container.db.debriefs().upsert(debrief)
        app.coros.onLlm = { "Seuil bien tenu." }

        val id = DebriefFlow.analyzeNow(app, container, debrief.copy(note = "jambes lourdes"))!!

        val stored = container.db.debriefs().get("88")!!
        assertEquals(DebriefStatus.COACH, stored.status)
        assertEquals(id, stored.conversationId)
        assertEquals("jambes lourdes", stored.note)
        val trigger = container.db.messages().list(id).first { it.hidden }.content.orEmpty()
        assertTrue(trigger, trigger.contains("Mon RPE : 7/10") && trigger.contains("note : jambes lourdes"))
        withTimeout(30_000) { while (container.runner.visibleReply(id) == null) delay(50) }
        assertEquals("Seuil bien tenu.", container.runner.visibleReply(id))
        // Déjà confié au coach : même discussion, pas de second tour.
        assertEquals(id, DebriefFlow.analyzeNow(app, container, stored))
    }

    @Test
    fun `sans cle API, seance enregistree seule`() = runBlocking {
        container.db.debriefs().upsert(debrief)
        assertNull(DebriefFlow.analyzeNow(app, container, debrief))
        val stored = container.db.debriefs().get("88")!!
        assertEquals(DebriefStatus.LOCAL, stored.status)
        assertNull(stored.conversationId)
    }
}
