package com.timot.coroscoach

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.timot.coroscoach.work.Notifier
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Écrans ouverts depuis une notification ou le widget. MainActivity est exportée (lanceur) : seuls les intents de l'app,
 * qui portent un jeton aléatoire propre à l'installation, ouvrent un écran précis ou créent une discussion. Une autre app
 * qui lance Cap avec des extras n'obtient que l'écran d'accueil.
 */
object DeepLinks {
    const val EXTRA_TOKEN = "deeplink_token"
    private val DEBRIEF_ID = Regex("""\d{1,30}""")
    private val ISO_DATE = Regex("""\d{4}-\d{2}-\d{2}""")

    /** Jeton de l'installation, créé une seule fois même au premier usage simultané (tâche et widget) ; écrit aussitôt. */
    @Synchronized
    fun token(context: Context): String {
        val prefs = context.getSharedPreferences("deeplinks", Context.MODE_PRIVATE)
        prefs.getString("token", null)?.let { return it }
        val token = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        prefs.edit().putString("token", token).commit()
        return token
    }

    /** Intent vers l'app, signé par le jeton : pour toute notification ou action du widget. */
    fun intent(context: Context): Intent = Intent(context, MainActivity::class.java).putExtra(EXTRA_TOKEN, token(context))

    fun trusted(context: Context, intent: Intent): Boolean {
        val given = intent.getStringExtra(EXTRA_TOKEN) ?: return false
        return MessageDigest.isEqual(given.toByteArray(), token(context).toByteArray())
    }

    /** Écran ouvert par un intent signé (notification, widget) ; null : accueil. La rédaction d'agenda est traitée à part. */
    fun route(intent: Intent): String? {
        val id = intent.getLongExtra(Notifier.EXTRA_CONVERSATION, -1L)
        return when {
            id > 0 -> "chat/$id"
            intent.getStringExtra(Notifier.EXTRA_DEBRIEF) != null -> debriefRoute(intent.getStringExtra(Notifier.EXTRA_DEBRIEF))
            intent.getStringExtra(Notifier.EXTRA_OPEN_STRENGTH_DATE) != null -> strengthRoute(intent.getStringExtra(Notifier.EXTRA_OPEN_STRENGTH_DATE))
            intent.getBooleanExtra(Notifier.EXTRA_OPEN_GYM, false) -> "gym"
            intent.getBooleanExtra(Notifier.EXTRA_OPEN_JOURNAL, false) -> "journal"
            intent.getBooleanExtra(Notifier.EXTRA_OPEN_RACES, false) -> "races"
            intent.getBooleanExtra(Notifier.EXTRA_OPEN_SETTINGS, false) -> "settings"
            intent.getBooleanExtra(Notifier.EXTRA_OPEN_WEEK, false) -> "week"
            else -> null
        }
    }

    /** Route du débrief : identifiant de séance COROS (chiffres) seulement, encodé. */
    fun debriefRoute(labelId: String?): String? = labelId?.takeIf { DEBRIEF_ID.matches(it) }?.let { "debrief/" + Uri.encode(it) }

    /** Route de saisie muscu : date ISO yyyy-MM-dd seulement. */
    fun strengthRoute(date: String?): String? = date?.takeIf { ISO_DATE.matches(it) }?.let { "strength?date=$it" }
}
