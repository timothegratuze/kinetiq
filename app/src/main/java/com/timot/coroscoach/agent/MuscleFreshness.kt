package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.StrengthSessionEntity
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/**
 * Fraîcheur musculaire estimée par zone, à partir des séances de muscu déjà en base (aucune saisie, aucun appel).
 *
 * Règles tirées de la littérature, au jour près (COROS ne donne pas l'heure des séances de muscu) :
 * - séries loin de l'échec : récupérées en quelques heures ; à l'échec ou lourdes : force et puissance réduites
 *   48 h (Morán-Navarro 2017, Thomas 2018) ;
 * - une course au-dessus de 75 % de VO2max reste dégradée 24 à 48 h après des dommages musculaires (méta-analyse de
 *   Burt, Doma et Connor, Science & Sports, en ligne en 2022 ; protocoles excentriques, pas une séance de force
 *   classique) : footing possible le lendemain, séance de qualité à J+2 ;
 * - exercice repris après plusieurs semaines : courbatures plus fortes (effet de répétition absent), J+3 ;
 * - padel : appuis et changements de direction excentriques, comptés comme une charge légère des jambes.
 * Aucune constante de récupération par muscle n'est publiée : c'est une estimation, ajustée par les courbatures
 * déclarées dans le journal.
 */
object MuscleFreshness {
    enum class Zone(val label: String, val legs: Boolean) {
        QUADS("Quadriceps", true),
        POSTERIOR("Ischios / fessiers", true),
        CALVES("Mollets", true),
        UPPER("Haut du corps", false),
    }

    internal fun zonesOf(group: MuscleGroup): List<Zone> = when (group) {
        MuscleGroup.QUADS -> listOf(Zone.QUADS)
        MuscleGroup.POSTERIOR -> listOf(Zone.POSTERIOR)
        MuscleGroup.CALVES -> listOf(Zone.CALVES)
        MuscleGroup.PLYO -> listOf(Zone.QUADS, Zone.CALVES)
        MuscleGroup.CHEST, MuscleGroup.BACK, MuscleGroup.SHOULDERS, MuscleGroup.BICEPS, MuscleGroup.TRICEPS -> listOf(Zone.UPPER)
        MuscleGroup.CORE, MuscleGroup.OTHER -> emptyList()
    }

    /** En dessous, la zone n'est pas comptée (quelques séries d'appoint). */
    const val MIN_SETS = 3

    /** À partir de ce nombre de séries sur une zone, la séance compte comme lourde. */
    const val HIGH_VOLUME_SETS = 10

    /** Meilleure série à au moins 90 % du meilleur 1RM estimé récent : proche du maximum. */
    const val HEAVY_SHARE = 0.9

    /**
     * Et en [HEAVY_MAX_REPS] répétitions au plus : zone de force (85 % du 1RM et plus, 6 répétitions au plus ; Haff et
     * Triplett 2016, NSCA). Sans cette borne, un 3 × 10 à 68 % du 1RM comptait comme lourd (1RM estimé par Epley à 91 %
     * du meilleur).
     */
    const val HEAVY_MAX_REPS = 6

    /**
     * RPE déclaré (échelle en répétitions en réserve, Zourdos 2016) à partir duquel la série compte comme lourde, même
     * à la première séance (sans 1RM récent pour comparer). Choix à valider : seul l'échec (RPE 10) est sourcé
     * (Morán-Navarro 2017, Eur J Appl Physiol : récupération neuromusculaire nettement plus longue qu'à 5 répétitions
     * en réserve) ; à une répétition en réserve (RPE 9), la vitesse au développé couché reste réduite à 24 h et revient
     * à 48 h (Refalo 2023, Sports Med Open, étude isolée, haut du corps). Aucune source pour un seuil plus bas.
     */
    const val RPE_HEAVY = 9.0

    /**
     * Muscu prévue lue par son nom : jours de charge supposés sur les quadriceps et les ischios / fessiers.
     * Fenêtre de 2 jours : `date.plusDays(2)` bloque J+1 (`0-24 h` après jambes) et libère J+2 (`24-48 h`),
     * tandis que `UPPER` reste sans impact.
     */
    const val PLANNED_DAYS = 2

    /** Exercice absent depuis ce nombre de jours : « nouveau », courbatures plus fortes. */
    const val NOVELTY_DAYS = 21L

    /** Courbatures déclarées (1 = très bien, 5 = très mal) à partir desquelles on prolonge d'un jour. */
    const val SORE_LEVEL = 4

    data class Load(val zone: Zone, val date: LocalDate, val days: Int, val reason: String)

    /** État d'une zone : chargée jusqu'à la veille de [freeFrom] (séance de qualité possible ce jour-là). */
    data class ZoneState(val zone: Zone, val freeFrom: LocalDate?, val reason: String?) {
        fun loaded(on: LocalDate): Boolean = freeFrom != null && on.isBefore(freeFrom)
    }

    private fun day(date: LocalDate): String = date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.FRENCH)

    /** Charges de chaque séance sur chaque zone, avec le nombre de jours de récupération retenu. */
    internal fun loads(sessions: List<StrengthSessionEntity>, activities: List<ActivityLogEntity>): List<Load> {
        val sorted = sessions.sortedBy { it.date }
        val firstDate = sorted.firstOrNull()?.let { LocalDate.parse(it.date) }
        val out = mutableListOf<Load>()
        sorted.forEach { s ->
            val date = LocalDate.parse(s.date)
            val exercises = StrengthParser.exercises(s)
            if (exercises.isEmpty()) {
                // Séance libre non détaillée : muscles inconnus, on la compte légère partout si elle est conséquente.
                if (s.sets >= 8) Zone.entries.forEach { out += Load(it, date, 1, "séance libre de ${s.sets} séries (${day(date)})") }
                return@forEach
            }
            val previous = sorted.filter { it.date < s.date }
            // Historique assez long pour savoir si un exercice est « nouveau ».
            val knowsHistory = firstDate != null && !firstDate.isAfter(date.minusDays(NOVELTY_DAYS))
            data class Acc(
                var sets: Int = 0,
                var heavy: Boolean = false,
                var novel: Boolean = false,
                var rpe: Double? = null,
                val names: MutableList<String> = mutableListOf(),
            )
            val acc = mutableMapOf<Zone, Acc>()
            exercises.forEach { ex ->
                val zones = ex.muscles.ifEmpty { Muscles.groups(ex.name) }.flatMap(::zonesOf).distinct()
                if (zones.isEmpty()) return@forEach
                val recent = previous.filter { !LocalDate.parse(it.date).isBefore(date.minusDays(84)) }
                    .flatMap { StrengthParser.exercises(it) }.filter { it.name == ex.name }
                val best = (recent.map { it.e1rmKg } + ex.e1rmKg).maxOrNull() ?: 0.0
                val nearMax = ex.e1rmKg > 0 && best > 0 && recent.isNotEmpty() && ex.e1rmKg >= HEAVY_SHARE * best &&
                    ex.bestReps in 1..HEAVY_MAX_REPS
                val hardRpe = ex.rpe != null && ex.rpe >= RPE_HEAVY
                val heavy = nearMax || hardRpe
                val seenRecently = previous.any { p ->
                    !LocalDate.parse(p.date).isBefore(date.minusDays(NOVELTY_DAYS)) && StrengthParser.exercises(p).any { it.name == ex.name }
                }
                val novel = knowsHistory && !seenRecently && ex.sets >= MIN_SETS
                zones.forEach { z ->
                    val a = acc.getOrPut(z) { Acc() }
                    a.sets += ex.sets
                    a.heavy = a.heavy || heavy
                    a.novel = a.novel || novel
                    if (hardRpe) a.rpe = maxOf(a.rpe ?: 0.0, ex.rpe!!)
                    a.names += ex.name
                }
            }
            acc.forEach { (zone, a) ->
                if (a.sets < MIN_SETS) return@forEach
                val days = when {
                    a.novel -> 3
                    a.heavy || a.sets >= HIGH_VOLUME_SETS -> 2
                    else -> 1
                }
                val kind = when {
                    a.novel -> "exercice repris"
                    a.heavy -> a.rpe?.let { "lourd (RPE ${rpeLabel(it)})" } ?: "lourd"
                    a.sets >= HIGH_VOLUME_SETS -> "gros volume"
                    else -> "modéré"
                }
                out += Load(zone, date, days, "${a.names.distinct().take(2).joinToString(", ")} : ${a.sets} séries, $kind (${day(date)})")
            }
        }
        activities.filter { it.sport.contains("padel", true) && (it.durationSeconds ?: 0) >= 45 * 60 }.forEach { a ->
            val date = LocalDate.parse(a.date)
            listOf(Zone.QUADS, Zone.CALVES).forEach { out += Load(it, date, 1, "padel (${day(date)})") }
        }
        return out
    }

    /**
     * État de chaque zone à [today]. [soreness] : courbatures déclarées aujourd'hui ; fortes, elles prolongent d'un
     * jour les zones de jambes chargées ces 3 derniers jours.
     */
    fun compute(
        sessions: List<StrengthSessionEntity>,
        activities: List<ActivityLogEntity>,
        today: LocalDate,
        soreness: Int? = null,
    ): List<ZoneState> {
        val all = loads(sessions, activities).filter { !it.date.isAfter(today) }
        return Zone.entries.map { zone ->
            val latest = all.filter { it.zone == zone }.maxByOrNull { it.date.plusDays(it.days.toLong()) }
            var freeFrom = latest?.let { it.date.plusDays(it.days.toLong()) }
            var reason = latest?.reason
            if (zone.legs && latest != null && (soreness ?: 0) >= SORE_LEVEL && !latest.date.isBefore(today.minusDays(3))) {
                freeFrom = maxOf(freeFrom!!, today.plusDays(1))
                reason = "$reason + courbatures déclarées"
            }
            if (freeFrom != null && !today.isBefore(freeFrom)) ZoneState(zone, null, null) else ZoneState(zone, freeFrom, reason)
        }
    }

    private fun rpeLabel(rpe: Double): String = if (rpe % 1.0 == 0.0) rpe.toInt().toString() else rpe.toString().replace('.', ',')

    // \p{L} plutôt que \w (ASCII sur la JVM) : « soulevé », « pliométrie ».
    private val LEGS = Regex(
        """\b(squats?|soulev\p{L}*|deadlifts?|fentes?|lunges?|jambes?|legs?|lower|bas du corps|presse|pliom\p{L}*|plyo\p{L}*|hip thrust|ischios?|quadri\p{L}*|mollets?|fessiers?|full ?body|corps entier|whole body)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val UPPER = Regex(
        """\b(haut du corps|upper|pecs?|pectoraux|dos|[ée]paules?|bras|biceps|triceps|push|pull|d[ée]velopp\p{L}*|tractions?|bench|pompes)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val LIGHT = Regex(
        """\b(gainage|core|mobilit[ée]|[ée]tirements?|stretching|souplesse|yoga|proprioception)\b""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Muscu prévue lue par son nom : vrai si elle charge les jambes (squat, soulevé de terre, fentes, « jambes »,
     * corps entier…), faux si elle n'en charge pas (haut du corps, gainage, mobilité), null si le nom ne le dit pas
     * (« Muscu », « Renfo », vide).
     */
    fun legsOf(name: String): Boolean? = when {
        LEGS.containsMatchIn(name) -> true
        UPPER.containsMatchIn(name) || LIGHT.containsMatchIn(name) -> false
        else -> null
    }

    /**
     * Charge projetée d'une muscu prévue le [date] : [PLANNED_DAYS] jours sur les quadriceps et les ischios / fessiers
     * si son nom dit qu'elle charge les jambes ([legsOf]) ; rien sinon.
     */
    fun plannedLoads(name: String, date: LocalDate): List<Load> {
        if (legsOf(name) != true) return emptyList()
        val reason = "« ${name.trim()} » prévue (${day(date)})"
        return listOf(Zone.QUADS, Zone.POSTERIOR).map { Load(it, date, PLANNED_DAYS, reason) }
    }

    /**
     * Zones des jambes chargées le [on] : état du jour ([states], muscu faite) et muscu prévue ([planned]) les jours
     * d'avant. Une muscu prévue le jour même est supposée faite après la séance (choix à valider) : elle ne compte pas.
     * Vide : jambes fraîches.
     */
    fun legsLoadedOn(on: LocalDate, states: List<ZoneState>, planned: List<Load>): List<ZoneState> =
        Zone.entries.filter { it.legs }.mapNotNull { zone ->
            val done = states.firstOrNull { it.zone == zone && it.freeFrom != null }
            val ahead = planned.filter { it.zone == zone && it.date.isBefore(on) }.maxByOrNull { it.date.plusDays(it.days.toLong()) }
            val candidates = listOfNotNull(done, ahead?.let { ZoneState(zone, it.date.plusDays(it.days.toLong()), it.reason) })
            candidates.maxByOrNull { it.freeFrom!! }?.takeIf { it.loaded(on) }
        }

    /** Premier jour où les jambes sont fraîches pour une séance de qualité ; null si elles le sont déjà. */
    fun legsFreeFrom(states: List<ZoneState>): LocalDate? = states.filter { it.zone.legs }.mapNotNull { it.freeFrom }.maxOrNull()

    private fun dayLabel(date: LocalDate, today: LocalDate): String = when (date) {
        today.plusDays(1) -> "demain"
        today.plusDays(2) -> "après-demain"
        else -> "${day(date)} ${date.dayOfMonth}"
    }

    /** Conseil pour une séance clé prévue [on] (check-in, coach) ; null si les jambes sont fraîches. */
    fun keySessionAdvice(states: List<ZoneState>, on: LocalDate): String? {
        val loaded = states.filter { it.zone.legs && it.loaded(on) }
        if (loaded.isEmpty()) return null
        val free = loaded.mapNotNull { it.freeFrom }.max()
        return "${loaded.joinToString(", ") { it.zone.label.lowercase() }} encore chargés (${loaded.first().reason}) : " +
            "footing possible, séance de qualité plutôt à partir de ${dayLabel(free, on)}."
    }

    /** Bloc pour le contexte du coach. */
    fun describe(states: List<ZoneState>, today: LocalDate): String = buildString {
        // Toujours une ligne : sans elle, le modèle ne distingue pas « tout est frais » de « donnée absente ».
        if (states.all { it.freeFrom == null }) {
            append("Toutes les zones sont fraîches (aucune muscu ni padel récents qui les chargent) : séance de qualité possible côté jambes.")
            return@buildString
        }
        states.forEach { s ->
            append("- ${s.zone.label} : ")
            appendLine(if (s.freeFrom == null) "frais" else "chargé jusqu'à ${dayLabel(s.freeFrom.minusDays(1), today)} inclus (${s.reason})")
        }
        // Règles de placement : dans les consignes (section « Entraînement hybride »), pas répétées ici.
        legsFreeFrom(states)?.let { appendLine("Jambes : séance de qualité possible à partir de ${dayLabel(it, today)}.") }
    }.trim()
}
