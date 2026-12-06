package com.timot.coroscoach.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Dernière récupération COROS lue et son heure, gardée dans les préférences (sans historique) : elle baisse après une
 * séance et remonte ensuite, l'accueil affiche la plus récente plutôt que celle du check-in du matin.
 */
class TodayReadings(
    private val read: (String) -> Long,
    private val write: (String, Long) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    data class Recovery(val percent: Int, val at: Long) {
        fun on(day: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Boolean =
            Instant.ofEpochMilli(at).atZone(zone).toLocalDate() == day
    }

    private val _recovery = MutableStateFlow(read(AT).takeIf { it > 0 }?.let { Recovery(read(PERCENT).toInt(), it) })
    val recovery: StateFlow<Recovery?> = _recovery.asStateFlow()

    /** Récup lue à l'instant ; renvoie la valeur précédente (pour savoir si elle a changé). */
    fun save(percent: Int): Recovery? {
        val previous = _recovery.value
        val at = clock()
        write(PERCENT, percent.toLong())
        write(AT, at)
        _recovery.value = Recovery(percent, at)
        return previous
    }

    /** Dernière lecture plus vieille que [maxAgeMs], ou aucune : l'accueil relit récup et charge à l'ouverture. */
    fun stale(maxAgeMs: Long = STALE_MS): Boolean = clock() - (_recovery.value?.at ?: 0L) >= maxAgeMs

    companion object {
        const val STALE_MS = 3 * 60 * 60_000L
        private const val PERCENT = "recovery_percent"
        private const val AT = "recovery_at"

        fun of(context: Context): TodayReadings {
            val prefs = context.getSharedPreferences("today_readings", Context.MODE_PRIVATE)
            return TodayReadings({ prefs.getLong(it, 0L) }, { k, v -> prefs.edit().putLong(k, v).apply() })
        }

        /** Sans mémoire (tests). */
        fun none() = TodayReadings({ 0L }, { _, _ -> })
    }
}
