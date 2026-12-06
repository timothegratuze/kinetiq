package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.mcp.CorosMcpClient
import java.text.Normalizer
import java.util.Locale

/** Nombre à la française avec [decimals] décimales (« 1,50 »). */
internal fun Double.fr(decimals: Int = 0): String = String.format(Locale.FRENCH, "%.${decimals}f", this)

private val MARKS = Regex("""\p{M}+""")

/** Minuscules sans accents (« Séance » → « seance ») : pour comparer des textes saisis ou des noms COROS. */
internal fun plainText(text: String): String = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(MARKS, "")

/**
 * Outil COROS d'une séance ([tool], arguments tirés de l'activité) : texte de la réponse, ou null si l'outil manque, si
 * COROS refuse ou ne répond pas.
 */
internal suspend fun CorosMcpClient.callForActivity(tool: String, activity: ActivityLogEntity): String? {
    val spec = listTools().firstOrNull { it.name == tool } ?: return null
    val args = StrengthInspector.activityArgs(spec.inputSchema.properties, spec.inputSchema.required, activity)
    val outcome = runCatchingCancellable { callTool(tool, args) }.getOrNull()
    return if (outcome == null || outcome.isError) null else outcome.text
}
