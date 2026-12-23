package com.timot.coroscoach.data

import android.content.Context
import java.time.LocalDate

/**
 * Dernière lecture COROS par type de données, conservée entre deux lancements de l'app : l'écran Suivi ne relit pas
 * ce que le check-in du matin ou la tâche du soir viennent de récupérer (moins de data, moins de réveils radio).
 */
open class SyncMemo(private val read: (String) -> Long, private val write: (String, Long) -> Unit, private val clock: () -> Long = System::currentTimeMillis) {
    enum class Kind(val key: String, val maxAgeMs: Long) {
        /** VFC, sommeil, FC repos, charge de la semaine en cours. */
        WEEK_METRICS("week_metrics", 4 * HOUR),
        ACTIVITIES("activities", 2 * HOUR),
        FITNESS("fitness", 12 * HOUR),

        /** Historique de forme sur un an : bouche les jours où l'app n'a rien lu. */
        FITNESS_HISTORY("fitness_history", 7 * 24 * HOUR),
    }

    fun fresh(kind: Kind): Boolean = clock() - read(kind.key) < kind.maxAgeMs

    fun mark(vararg kinds: Kind) = kinds.forEach { write(it.key, clock()) }

    /** Heure de la dernière lecture de [kinds] (la plus récente) ; null si jamais lu. */
    fun lastAt(vararg kinds: Kind): Long? = (kinds.ifEmpty { Kind.entries.toTypedArray() }).maxOf { read(it.key) }.takeIf { it > 0 }

    /**
     * Jour passé resté incomplet (montre non portée, pas de VFC) après une lecture faite au moins
     * [SETTLE_DAYS] jours plus tard : ses données sont définitives, inutile de redemander sa semaine à COROS.
     */
    fun daySettled(day: LocalDate): Boolean = read("settled_$day") > 0

    /** Marque comme définitifs les [days] encore incomplets après lecture, s'ils sont assez anciens (au [today]). */
    fun settle(days: Collection<LocalDate>, today: LocalDate) =
        days.filter { !it.isAfter(today.minusDays(SETTLE_DAYS)) }.forEach { write("settled_$it", clock()) }

    /** Jour où la fenêtre de 14 jours de [start] a été relue par la recherche de courses ; null si jamais. */
    fun windowRead(start: LocalDate): LocalDate? = read("race_window_$start").takeIf { it > 0 }?.let(LocalDate::ofEpochDay)

    fun markWindowRead(start: LocalDate, on: LocalDate) = write("race_window_$start", on.toEpochDay())

    /**
     * Séance encore en cours à la dernière lecture (jour de départ, identifiant) ; null s'il n'y en a pas. Une seule : la
     * montre n'en enregistre qu'une à la fois.
     */
    fun live(): Pair<LocalDate, String>? =
        read(LIVE_DAY).takeIf { it > 0 }?.let { LocalDate.ofEpochDay(it) to read(LIVE_LABEL).toString() }

    /** Séance [labelId] du [day] vue en cours ; sans argument : finie. */
    fun markLive(day: LocalDate? = null, labelId: String? = null) {
        val id = labelId?.toLongOrNull()
        write(LIVE_LABEL, id ?: 0)
        write(LIVE_DAY, day?.takeIf { id != null }?.toEpochDay() ?: 0)
    }

    companion object {
        const val HOUR = 60 * 60_000L

        private const val LIVE_DAY = "live_day"
        private const val LIVE_LABEL = "live_label"

        /** Délai après lequel COROS ne complète plus un jour (synchro tardive de la montre comprise). */
        const val SETTLE_DAYS = 3L

        fun of(context: Context): SyncMemo {
            val prefs = context.getSharedPreferences("sync_memo", Context.MODE_PRIVATE)
            return SyncMemo({ prefs.getLong(it, 0L) }, { k, v -> prefs.edit().putLong(k, v).apply() })
        }

        /** Sans mémoire (tests) : tout est à relire. */
        fun none() = SyncMemo({ 0L }, { _, _ -> })
    }
}
