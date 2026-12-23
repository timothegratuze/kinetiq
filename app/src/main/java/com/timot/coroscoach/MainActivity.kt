package com.timot.coroscoach

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.timot.coroscoach.agent.AgentMode
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.ui.CoachNavHost
import com.timot.coroscoach.ui.theme.KinetiqTheme
import com.timot.coroscoach.work.Notifier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    /** Route à ouvrir depuis une notification (`chat/{id}` ou `journal`). */
    private val deepLink = MutableStateFlow<String?>(null)

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        // Recréation (rotation…) : la notification a déjà été traitée.
        if (savedInstanceState == null) readDeepLink(intent)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val container = (application as CoachApp).container
        container.appScope.launch { runCatchingCancellable { Shortcuts.publish(applicationContext) } }
        setContent {
            KinetiqTheme {
                CoachNavHost(container = container, deepLink = deepLink)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readDeepLink(intent)
    }

    private fun readDeepLink(intent: Intent?) {
        // Lanceur, ou intent d'une autre app : accueil seulement (pas d'écran imposé ni de discussion créée).
        if (intent == null || !DeepLinks.trusted(this, intent)) return
        intent.getStringExtra(Notifier.EXTRA_AGENDA_DRAFT)?.let { draft ->
            // Agenda : discussion ouverte avec le message prérempli, envoyé seulement si l'athlète le valide.
            val container = (application as CoachApp).container
            container.appScope.launch {
                val conversation = container.runner.newConversation(AgentMode.CHAT)
                deepLink.value = "chat/$conversation?draft=" + Uri.encode(draft)
            }
            return
        }
        DeepLinks.route(intent)?.let { deepLink.value = it }
    }
}
