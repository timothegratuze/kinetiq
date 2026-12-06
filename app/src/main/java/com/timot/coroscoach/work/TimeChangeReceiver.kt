package com.timot.coroscoach.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.timot.coroscoach.CoachApp
import com.timot.coroscoach.data.runCatchingCancellable
import kotlinx.coroutines.launch

/** Fuseau ou horloge modifiés (voyage, réglage manuel) : les tâches sont recalées sur l'heure locale. */
class TimeChangeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_TIME_CHANGED && intent.action != Intent.ACTION_TIMEZONE_CHANGED) return
        val container = (context.applicationContext as CoachApp).container
        val pending = goAsync()
        container.appScope.launch {
            try {
                runCatchingCancellable { WorkScheduler.realign(context, container.settings.current()) }
            } finally {
                pending.finish()
            }
        }
    }
}
