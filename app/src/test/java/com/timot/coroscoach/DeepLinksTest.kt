package com.timot.coroscoach

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.work.Notifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** MainActivity exportée : seuls les intents signés de l'app ouvrent un écran précis. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DeepLinksTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun `intent d'une autre app sans jeton ou avec un faux jeton, refuse`() {
        val forged = Intent(context, MainActivity::class.java).putExtra(Notifier.EXTRA_AGENDA_DRAFT, "Écris-moi un plan")
        assertFalse(DeepLinks.trusted(context, forged))
        assertFalse(DeepLinks.trusted(context, forged.putExtra(DeepLinks.EXTRA_TOKEN, "0123456789abcdef0123456789abcdef")))
    }

    @Test
    fun `premier jeton demande en meme temps par la tache et le widget, un seul cree`() {
        context.getSharedPreferences("deeplinks", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        val tokens = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val start = java.util.concurrent.CountDownLatch(1)
        val threads = (1..8).map { kotlin.concurrent.thread { start.await(); tokens += DeepLinks.token(context) } }
        start.countDown()
        threads.forEach { it.join() }
        assertEquals(1, tokens.toSet().size)
        assertEquals(tokens.first(), DeepLinks.token(context))
    }

    @Test
    fun `ecran ouvert selon l'intent de la notification`() {
        fun route(build: Intent.() -> Unit) = DeepLinks.route(DeepLinks.intent(context).apply(build))
        assertEquals("chat/12", route { putExtra(Notifier.EXTRA_CONVERSATION, 12L) })
        assertEquals("debrief/987654", route { putExtra(Notifier.EXTRA_DEBRIEF, "987654") })
        assertNull(route { putExtra(Notifier.EXTRA_DEBRIEF, "../settings") })
        assertEquals("strength?date=2026-12-02", route { putExtra(Notifier.EXTRA_OPEN_STRENGTH_DATE, "2026-12-02") })
        assertNull(route { putExtra(Notifier.EXTRA_OPEN_STRENGTH_DATE, "../settings") })
        assertEquals("gym", route { putExtra(Notifier.EXTRA_OPEN_GYM, true) })
        assertEquals("journal", route { putExtra(Notifier.EXTRA_OPEN_JOURNAL, true) })
        assertEquals("races", route { putExtra(Notifier.EXTRA_OPEN_RACES, true) })
        assertEquals("settings", route { putExtra(Notifier.EXTRA_OPEN_SETTINGS, true) })
        assertNull(route { })
    }

    @Test
    fun `raccourcis de l'icone - signes, chacun ouvre son ecran`() {
        Shortcuts.publish(context)
        val shortcuts = androidx.core.content.pm.ShortcutManagerCompat.getDynamicShortcuts(context).sortedBy { it.rank }
        assertEquals(listOf("gym", "journal"), shortcuts.map { DeepLinks.route(it.intent) })
        assertTrue(shortcuts.all { DeepLinks.trusted(context, it.intent) })
    }

    @Test
    fun `intent de l'app signe, accepte, jeton stable`() {
        val token = DeepLinks.token(context)
        assertEquals(32, token.length)
        assertEquals(token, DeepLinks.token(context))
        assertTrue(DeepLinks.trusted(context, DeepLinks.intent(context).putExtra(Notifier.EXTRA_OPEN_JOURNAL, true)))
    }

    @Test
    fun `identifiant de debrief valide seulement`() {
        assertEquals("debrief/481099982204600520", DeepLinks.debriefRoute("481099982204600520"))
        assertNull(DeepLinks.debriefRoute("1/../settings"))
        assertNull(DeepLinks.debriefRoute(""))
        assertNull(DeepLinks.debriefRoute(null))
    }
}
