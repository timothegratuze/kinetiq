package com.timot.coroscoach.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Ce qui part réellement vers COROS, lu dans les arguments de l'outil (et non dans le résumé rédigé par l'IA) :
 * action, date, séance visée, nom, sport, blocs. Affiché en tête de la carte à valider, pour qu'une proposition
 * au texte trompeur se voie.
 */
object ActionSummary {
    private val TOOL_LABELS = mapOf(
        "createScheduledWorkout" to "Créer une séance planifiée",
        "updateScheduledWorkout" to "Remplacer le contenu d'une séance planifiée",
        "scheduleWorkout" to "Planifier une séance de la bibliothèque",
        "createSingleWorkout" to "Créer une séance dans la bibliothèque",
        "updateWorkoutDetails" to "Modifier une séance de la bibliothèque",
        "createTrainingPlan" to "Créer un plan d'entraînement",
        "updateTrainingPlan" to "Modifier un plan d'entraînement",
    )
    /** Écritures dans l'app soumises à validation ([LocalTools.NEEDS_APPROVAL]). */
    private val LOCAL_LABELS = mapOf(
        LocalTools.UPDATE_PROFILE to "Modifier le profil",
        LocalTools.BUILD_FRAME to "Remplacer la charpente du plan",
        LocalTools.ADAPT_FRAME to "Adapter la charpente du plan",
    )
    private val DATE_KEY = Regex("""(?i)(date|day)$""")
    private val ID_KEYS = listOf("idInPlan", "scheduleId", "planId", "workoutId", "programId", "courseId")
    private val NAME_KEYS = listOf("courseName", "planName", "name", "title")
    private val DESCRIPTION_KEYS = listOf("courseDescription", "description")
    private val BLOCK_KEYS = setOf("sections", "steps", "exercises", "workouts", "courses")
    private const val MAX_BLOCKS = 8
    private val DAY = DateTimeFormatter.ofPattern("EEEE d MMM yyyy", Locale.FRENCH)

    fun toolLabel(tool: String): String = TOOL_LABELS[tool] ?: LOCAL_LABELS[tool] ?: tool

    private fun JsonElement.text(): String? = (this as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    /** Valeurs des clés d'intérêt, en parcourant tout l'objet (premières trouvées). */
    private fun collect(element: JsonElement, out: MutableMap<String, String>, blocks: MutableList<JsonArray>) {
        when (element) {
            is JsonObject -> element.forEach { (key, value) ->
                if (key == com.timot.coroscoach.agent.Prompts.PROPOSAL_FIELD) return@forEach
                if (key in BLOCK_KEYS && value is JsonArray) blocks += value
                value.text()?.let { v ->
                    when {
                        DATE_KEY.containsMatchIn(key) -> out.putIfAbsent("date", v)
                        key in ID_KEYS -> out.putIfAbsent("id", "$key $v")
                        key in NAME_KEYS -> out.putIfAbsent("name", v)
                        key in DESCRIPTION_KEYS -> out.putIfAbsent("description", v)
                        key == "sportType" -> out.putIfAbsent("sport", v)
                    }
                }
                if (value is JsonObject || value is JsonArray) collect(value, out, blocks)
            }
            is JsonArray -> element.forEach { collect(it, out, blocks) }
            else -> Unit
        }
    }

    /** « 20261104 » ou « 2026-11-04 » → « mercredi 4 nov. 2026 » ; tel quel sinon. */
    private fun day(value: String): String =
        (runCatching { LocalDate.parse(value, DateTimeFormatter.BASIC_ISO_DATE) }.getOrNull() ?: runCatching { LocalDate.parse(value) }.getOrNull())
            ?.format(DAY) ?: value

    private fun sport(code: String): String = when (code) {
        "1" -> "course (code 1)"
        "2" -> "vélo (code 2)"
        "3" -> "natation (code 3)"
        "5" -> "trail (code 5)"
        else -> "code $code"
    }

    private fun block(index: Int, item: JsonElement): String {
        val o = item as? JsonObject ?: return "Bloc $index"
        val name = NAME_KEYS.firstNotNullOfOrNull { o[it]?.text() }
        val numbers = o.entries.filter { (_, v) -> (v as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() != null }
            .take(6).joinToString(", ") { (k, v) -> "$k ${(v as JsonPrimitive).content}" }
        val nested = o.entries.firstOrNull { (k, v) -> k in BLOCK_KEYS && v is JsonArray }?.let { (_, v) -> " · ${(v as JsonArray).size} sous-bloc(s)" }.orEmpty()
        return "Bloc $index" + (name?.let { " « $it »" } ?: "") + (numbers.takeIf { it.isNotEmpty() }?.let { " : $it" } ?: "") + nested
    }

    /**
     * Lignes « ce qui part vers COROS » ; vide si les arguments sont illisibles. Sans code de sport, une séance au nom de
     * natation est affichée « Natation » ; pour une séance de la bibliothèque (seul le workoutId part), d'après
     * [title], le titre de la proposition.
     */
    fun lines(tool: String, argumentsJson: String, title: String? = null): List<String> {
        // Écriture dans l'app : l'avant / après est calculé par l'app et porté par la carte, rien à relire ici.
        LOCAL_LABELS[tool]?.let { return listOf(it) }
        val root = runCatching { Json.parseToJsonElement(argumentsJson) }.getOrNull() ?: return emptyList()
        val found = linkedMapOf<String, String>()
        val blocks = mutableListOf<JsonArray>()
        collect(root, found, blocks)
        return buildList {
            add(toolLabel(tool))
            found["date"]?.let { add("Date : ${day(it)}") }
            found["id"]?.let { add("Séance visée : $it") }
            found["name"]?.let { add("Nom : $it") }
            when {
                found["sport"] != null -> add("Sport : ${sport(found.getValue("sport"))}")
                found["name"]?.let(PlanRules::swim) == true -> add("Sport : Natation")
                tool == "scheduleWorkout" && title != null && PlanRules.swim(title) -> add("Sport : Natation (d'après le titre proposé)")
            }
            found["description"]?.let { add("Description : ${it.take(160)}") }
            blocks.firstOrNull()?.let { list ->
                add("${list.size} bloc(s)")
                list.take(MAX_BLOCKS).forEachIndexed { i, item -> add(block(i + 1, item)) }
                if (list.size > MAX_BLOCKS) add("… et ${list.size - MAX_BLOCKS} autre(s)")
            }
        }
    }
}
