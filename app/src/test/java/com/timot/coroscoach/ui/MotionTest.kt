package com.timot.coroscoach.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.test.core.app.ApplicationProvider
import com.timot.coroscoach.ui.theme.Motion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MotionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun systemScale(value: Float): Float {
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, value)
        return Motion.systemScale(context)
    }

    @Test
    fun `animations supprimees dans Android, transitions retirees`() {
        val motion = Motion(systemScale(0f))
        assertFalse(motion.enabled)
        assertEquals(EnterTransition.None, motion.enter())
        assertEquals(ExitTransition.None, motion.exit())
    }

    @Test
    fun `animations actives, fondu bref et duree plafonnee a 250 ms`() {
        val motion = Motion(systemScale(1f))
        assertTrue(motion.enabled)
        assertNotEquals(EnterTransition.None, motion.enter())
        assertEquals(200, motion.duration(Motion.BASE_MS))
        assertEquals(250, motion.duration(700))
    }
}
