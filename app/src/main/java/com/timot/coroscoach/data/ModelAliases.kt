package com.timot.coroscoach.data

import android.content.Context
import androidx.core.content.edit
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.coroutines.CoroutineContext

/** Élément de contexte des tours lancés par l'app elle-même : leurs jetons comptent dans le plafond du jour. */
object AutomaticAi : CoroutineContext.Element, CoroutineContext.Key<AutomaticAi> {
    override val key: CoroutineContext.Key<*> get() = this
}

/**
 * Modèle réel derrière un alias (« gemini-flash-latest »), que les réponses du chat ne disent pas. Demandé à [resolve] à
 * l'ouverture de l'écran de consommation, gardé [KEEP_DAYS] jours ; l'ancienne valeur sert si la demande échoue.
 */
class ModelAliases(context: Context, private val resolve: suspend (String) -> String?) {
    private val prefs = context.getSharedPreferences("model_aliases", Context.MODE_PRIVATE)

    suspend fun targets(models: Collection<String>, today: LocalDate): Map<String, String> =
        models.filter { it.endsWith("-latest") }.distinct().mapNotNull { alias ->
            val saved = prefs.getString(alias, null)?.split('|')?.takeIf { it.size == 2 }
            val day = saved?.let { runCatching { LocalDate.parse(it[1]) }.getOrNull() }
            val fresh = day != null && ChronoUnit.DAYS.between(day, today) in 0 until KEEP_DAYS
            val target = if (fresh) saved!![0] else resolve(alias)?.also { t -> prefs.edit { putString(alias, "$t|$today") } } ?: saved?.get(0)
            target?.let { alias to it }
        }.toMap()

    companion object {
        const val KEEP_DAYS = 7L
    }
}
