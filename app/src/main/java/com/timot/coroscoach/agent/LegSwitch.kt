package com.timot.coroscoach.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Commutation du jour, sans IA : une séance clé de course tombe sur des jambes chargées par la muscu (faite, ou prévue
 * la veille). Propositions, dans l'ordre (choix à valider) :
 * 1. MOVE : la même séance un jour libre (sans course ni vélo) des [WINDOW_DAYS] jours suivants, jambes fraîches ;
 * 2. SWAP : échange avec le seul footing connu d'un de ces jours ([SwapPlanner.swap]) ;
 * 3. EASY : à défaut, un footing en endurance de même durée à la place ([easyRun]).
 * MOVE et SWAP demandent une séance écrite par l'app (contenu connu, [SwapPlanner.known]) ; chaque proposition passe
 * ensuite par le correcteur ([PlanRules]). Une sortie longue en endurance n'est jamais commutée (choix à valider) :
 * sous 75 % de VO2max, la course n'est pas celle que les dommages musculaires dégradent (Burt, Doma et Connor, en
 * ligne en 2022).
 */
object LegSwitch {
    enum class Kind { MOVE, SWAP, EASY }

    /** Jours suivants examinés pour déplacer ou échanger la séance (choix à valider). */
    const val WINDOW_DAYS = 3L

    /** Haut de la zone facile : 129 % du temps au km au seuil, haut de l'endurance de Friel (le bas est [PlanRules.EASY_RATIO]). */
    const val EASY_SLOW_RATIO = 1.29

    private val COROS_DATE = DateTimeFormatter.BASIC_ISO_DATE
    private val DAY = DateTimeFormatter.ofPattern("EEEE d MMM", Locale.FRENCH)
    const val WRITE_TOOL = "createScheduledWorkout"

    data class Conflict(val row: PlanRow, val date: LocalDate, val loaded: List<MuscleFreshness.ZoneState>) {
        /** Clé de dédoublonnage (table des alertes déjà signalées). */
        val key: String get() = key(date, row.title)
    }

    fun key(date: LocalDate, title: String) = "legs:$date:$title"

    /** Écriture proposée : nouvelle séance, et idInPlan de la séance qu'elle remplace (à supprimer dans COROS). */
    data class Write(val tool: String, val args: JsonObject, val source: PlanRow, val target: LocalDate, val title: String) {
        val replaces: String? get() = source.idInPlan?.toString()
    }

    data class Candidate(val kind: Kind, val target: LocalDate, val writes: List<Write>, val partner: PlanRow? = null)

    /** Sortie longue en endurance : nommée comme telle sans qualité, ou séance clé par sa seule durée (90 min et plus). */
    fun longEasy(title: String): Boolean = when (SessionWhy.slot(title)) {
        RaceModels.Slot.LONG -> true
        null -> !KeySession.matches(title, null, runOrBike = true)
        else -> false
    }

    /** Séances clés de course du [date] concernées par la commutation (sortie longue en endurance exclue). */
    fun keySessions(plan: List<PlanRow>, date: LocalDate): List<PlanRow> =
        KeyWeather.keySessions(plan, date).filter { it.sport == KeyWeather.Sport.RUN && !longEasy(it.row.title) }.map { it.row }

    /**
     * Séance clé du [date] sur des jambes chargées : muscu faite ([states]) ou prévue avant ce jour ([planned],
     * [PlanRules.plannedLegLoads]) ; null si aucune.
     */
    fun conflict(plan: List<PlanRow>, date: LocalDate, states: List<MuscleFreshness.ZoneState>, planned: List<MuscleFreshness.Load>): Conflict? {
        val loaded = MuscleFreshness.legsLoadedOn(date, states, planned)
        if (loaded.isEmpty()) return null
        return keySessions(plan, date).firstOrNull()?.let { Conflict(it, date, loaded) }
    }

    /**
     * Déplacements possibles dans les [WINDOW_DAYS] jours suivants, jambes fraîches : jours libres (MOVE) d'abord,
     * puis échanges avec un footing connu (SWAP), du plus proche au plus lointain. Vide si l'app ne connaît pas le
     * contenu de la séance.
     */
    fun candidates(
        conflict: Conflict,
        plan: List<PlanRow>,
        known: Map<PlanRow, SwapPlanner.Session>,
        states: List<MuscleFreshness.ZoneState>,
        planned: List<MuscleFreshness.Load>,
    ): List<Candidate> {
        val session = known[conflict.row] ?: return emptyList()
        val days = (1..WINDOW_DAYS).map { conflict.date.plusDays(it) }.filter { MuscleFreshness.legsLoadedOn(it, states, planned).isEmpty() }
        val moves = days.mapNotNull { d ->
            val sessions = plan.filter { it.isoDate == d.toString() && PlanView.category(it).runOrBike }
            if (sessions.isNotEmpty()) return@mapNotNull null
            Candidate(Kind.MOVE, d, listOf(Write(session.tool, SwapPlanner.move(session.args, d), conflict.row, d, conflict.row.title)))
        }
        val swaps = days.mapNotNull { d ->
            val sessions = plan.filter { it.isoDate == d.toString() && PlanView.category(it).runOrBike }
            val footing = sessions.singleOrNull()?.takeIf { PlanView.category(it) == DashboardStats.SportCategory.RUN && !PlanView.isKey(it) } ?: return@mapNotNull null
            val other = known[footing] ?: return@mapNotNull null
            val writes = SwapPlanner.swap(session, other).map { (source, args) ->
                val target = if (source === session) d else conflict.date
                Write(source.tool, args, source.row, target, source.row.title)
            }
            Candidate(Kind.SWAP, d, writes, partner = footing)
        }
        return moves + swaps
    }

    /** Durée de la séance : estimation COROS, sinon celle de ses sections (séance écrite par l'app). */
    fun seconds(row: PlanRow, session: SwapPlanner.Session?): Int? =
        KeyWeather.estimatedSeconds(row) ?: session?.let { PlanRules.parse(it.tool, it.args, null)?.seconds }

    /** Nom du footing de remplacement : jamais reconnu comme séance clé ([KeySession.matches]). */
    fun easyName(seconds: Int): String = "Footing ${Durations.short((seconds / 60.0).roundToInt())}"

    /**
     * Footing en endurance de même durée à la place de la séance clé : une section au temps, allure de
     * [PlanRules.EASY_RATIO] (122 %) à [EASY_SLOW_RATIO] (129 %) du temps au km au seuil (zone facile) quand le
     * seuil est connu, sans cible sinon. Null si la durée est inconnue.
     */
    fun easyRun(conflict: Conflict, session: SwapPlanner.Session?, thresholdSec: Int?): Write? {
        val seconds = seconds(conflict.row, session)?.takeIf { it > 0 } ?: return null
        val name = easyName(seconds)
        val section = buildMap<String, kotlinx.serialization.json.JsonElement> {
            put("sectionType", JsonPrimitive(2))
            put("targetType", JsonPrimitive(2))
            put("targetValue", JsonPrimitive(seconds))
            thresholdSec?.let {
                put("intensityType", JsonPrimitive(2))
                put("intensityValueStart", JsonPrimitive((it * PlanRules.EASY_RATIO).roundToInt()))
                put("intensityValueEnd", JsonPrimitive((it * EASY_SLOW_RATIO).roundToInt()))
            }
        }
        val description = listOfNotNull(
            "Footing en endurance à la place de « ${conflict.row.title} » : ${reason(conflict)}. Proposé par l'app, sans IA.",
            TendonPrep.text(),
        ).joinToString("\n")
        val args = JsonObject(
            mapOf(
                "date" to JsonPrimitive(conflict.date.format(COROS_DATE)),
                "course" to JsonObject(
                    mapOf(
                        "courseName" to JsonPrimitive(name),
                        "courseDescription" to JsonPrimitive(description),
                        "sportType" to JsonPrimitive(1),
                        "sections" to JsonArray(listOf(JsonObject(section))),
                    ),
                ),
            ),
        )
        return Write(WRITE_TOOL, args, conflict.row, conflict.date, name)
    }

    /** « quadriceps, ischios / fessiers chargés (Squat : 5 séries, lourd (lun.)) ». */
    fun reason(conflict: Conflict): String =
        "${conflict.loaded.joinToString(", ") { it.zone.label.lowercase() }} chargés" + (conflict.loaded.firstOrNull()?.reason?.let { " ($it)" } ?: "")

    fun dayLabel(date: LocalDate): String = date.format(DAY)

    /** Phrase de la notification et de la discussion. */
    fun describe(conflict: Conflict, kind: Kind, target: LocalDate, partner: PlanRow?): String = when (kind) {
        Kind.MOVE -> "« ${conflict.row.title} » déplacée au ${dayLabel(target)}, jambes fraîches"
        Kind.SWAP -> "« ${conflict.row.title} » échangée avec « ${partner?.title} » du ${dayLabel(target)}"
        Kind.EASY -> "« ${conflict.row.title} » remplacée par un footing en endurance de même durée"
    } + " : ${reason(conflict)}."
}
