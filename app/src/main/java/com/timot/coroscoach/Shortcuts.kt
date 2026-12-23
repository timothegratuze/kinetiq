package com.timot.coroscoach

import android.content.Context
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.timot.coroscoach.work.Notifier

/**
 * Raccourcis de l'icône de l'app (appui long). Publiés par l'app et non déclarés dans le manifeste : leurs intents
 * portent le jeton de l'installation, exigé par [DeepLinks] pour ouvrir un écran précis.
 */
object Shortcuts {
    fun publish(context: Context) {
        ShortcutManagerCompat.setDynamicShortcuts(
            context,
            listOf(
                shortcut(context, "gym", R.string.shortcut_gym, R.string.shortcut_gym_long, R.mipmap.ic_shortcut_gym, Notifier.EXTRA_OPEN_GYM, rank = 0),
                shortcut(context, "journal", R.string.shortcut_journal, R.string.shortcut_journal_long, R.mipmap.ic_shortcut_journal, Notifier.EXTRA_OPEN_JOURNAL, rank = 1),
            ),
        )
    }

    private fun shortcut(context: Context, id: String, short: Int, long: Int, icon: Int, extra: String, rank: Int) =
        ShortcutInfoCompat.Builder(context, id)
            .setShortLabel(context.getString(short))
            .setLongLabel(context.getString(long))
            .setIcon(IconCompat.createWithResource(context, icon))
            // Un raccourci exige une action ; elle distingue aussi les deux intents.
            .setIntent(DeepLinks.intent(context).setAction(extra).putExtra(extra, true))
            .setRank(rank)
            .build()
}
