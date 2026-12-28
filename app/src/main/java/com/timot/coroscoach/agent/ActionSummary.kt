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
        LocalTools.FORGET to "Supprimer une note de la mémoire",
        LocalTools.UPDATE_RACE to "Modifier une course",
        LocalTools.LABEL_STRENGTH to "Remplacer les exercices d'une séance de muscu",
        LocalTools.SAVE_RACE_LESSONS to "Remplacer les leçons d'une course",
    )
    private val DATE_KEY = Regex("""(?i)(date|day)$""")
    private val ID_KEYS = listOf("idInPlan", "scheduleId", "planId", "workoutId", "programId", "courseId")
    private val NAME_KEYS = listOf("courseName", "planName", "name", "title")
    private val DESCRIPTION_KEYS = listOf("courseDescription", "description")
    private val BLOCK_KEYS = setOf("sections", "steps", "exercises", "workouts", "courses")

    /** Au-delà, la carte s'arrête et le dit ([incomplete]) : aucune coupe silencieuse. */
    private const val MAX_BLOCK_LINES = 60
    /** Un texte plus long est coupé, et la carte le dit. */
    private const val MAX_TEXT = 600
    private const val EMPTY = "(vide)"
    private const val INCOMPLETE = "⚠ Affichage incomplet"
    private val DAY = DateTimeFormatter.ofPattern("EEEE d MMM yyyy", Locale.FRENCH)

    fun toolLabel(tool: String): String = TOOL_LABELS[tool] ?: LOCAL_LABELS[tool] ?: tool

    private fun JsonElement.text(): String? = (this as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    /** Vrai si [lines] ne montrent pas tout : la carte ouvre alors les arguments complets d'office. */
    fun incomplete(lines: List<String>): Boolean = lines.any { it.startsWith(INCOMPLETE) }

    /** Valeurs des clés d'intérêt, en parcourant tout l'objet (premières trouvées) ; [blocks] : listes de blocs de premier niveau. */
    private fun collect(element: JsonElement, out: MutableMap<String, String>, blocks: MutableList<JsonArray>, inBlock: Boolean = false) {
        when (element) {
            is JsonObject -> element.forEach { (key, value) ->
                val isBlocks = key in BLOCK_KEYS && value is JsonArray
                if (isBlocks && !inBlock) blocks += value as JsonArray
                value.text()?.let { v ->
                    when {
                        DATE_KEY.containsMatchIn(key) -> out.putIfAbsent("date", v)
                        key in ID_KEYS -> out.putIfAbsent("id", "$key $v")
                        key in NAME_KEYS -> out.putIfAbsent("name", v)
                        key in DESCRIPTION_KEYS -> out.putIfAbsent("description", v)
                        key == "sportType" -> out.putIfAbsent("sport", v)
                    }
                }
                if (value is JsonObject || value is JsonArray) collect(value, out, blocks, inBlock || isBlocks)
            }
            is JsonArray -> element.forEach { collect(it, out, blocks, inBlock) }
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

    /** [value] : valeur brute, null si vide ; [display] : ce que la carte affiche. */
    private data class Leaf(val path: String, val key: String, val value: String?, val display: String) {
        override fun toString() = "${path.clip()} $display".trim()
    }

    /** Caractères de contrôle, sauts de ligne et marques invisibles ou bidirectionnelles (sauf la liaison des emojis). */
    private val DECEPTIVE = Regex("""(?!\u200D)[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]""")

    /** [text] sur une seule ligne, sans caractère invisible : il ne peut pas imiter une autre ligne d'une carte à valider. */
    fun oneLine(text: String): String = text.replace(DECEPTIVE, "␣")

    /** Texte venu des arguments, coupé s'il est long. */
    private fun String.clip() = oneLine(if (length > MAX_TEXT) take(MAX_TEXT) + "…" else this)

    /** Texte entre guillemets échappés : une virgule ou un faux champ reste visiblement dans la valeur. */
    private fun display(p: JsonPrimitive): String {
        val text = p.content.clip()
        return if (!p.isString || p.content.toDoubleOrNull() != null) text else "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }

    /** Tous les champs de [element], textes compris (« duration 600 », « target.low 240 »), sous-blocs exclus : ils ont leurs lignes. */
    private fun leaves(element: JsonElement, path: String = "", key: String = ""): List<Leaf> = when (element) {
        // Une valeur vide efface peut-être quelque chose dans COROS : elle se voit aussi.
        is JsonObject -> if (element.isEmpty()) listOf(Leaf(path, key, null, EMPTY)) else {
            element.entries.filterNot { (k, v) -> k in BLOCK_KEYS && v is JsonArray && v.isNotEmpty() }
                .flatMap { (k, v) -> leaves(v, if (path.isEmpty()) k else "$path.$k", k) }
        }
        is JsonArray -> if (element.isEmpty()) listOf(Leaf(path, key, null, EMPTY)) else element.flatMapIndexed { i, v -> leaves(v, "$path[${i + 1}]", key) }
        is JsonPrimitive -> listOf(element.text()?.let { Leaf(path, key, it, display(element)) } ?: Leaf(path, key, null, EMPTY))
    }

    /** Vrai si [leaf] a déjà sa ligne dans [found] ; une seconde date ou un second identifiant n'en a pas. */
    private fun shown(leaf: Leaf, found: Map<String, String>): Boolean = when {
        leaf.value == null -> false
        DATE_KEY.containsMatchIn(leaf.key) -> found["date"] == leaf.value
        leaf.key in ID_KEYS -> found["id"] == "${leaf.key} ${leaf.value}"
        leaf.key in NAME_KEYS -> found["name"] == leaf.value
        leaf.key in DESCRIPTION_KEYS -> found["description"] == leaf.value
        leaf.key == "sportType" -> found["sport"] == leaf.value
        else -> false
    }

    private fun hasLongText(element: JsonElement): Boolean = when (element) {
        is JsonObject -> element.any { (k, v) -> k.length > MAX_TEXT || hasLongText(v) }
        is JsonArray -> element.any(::hasLongText)
        is JsonPrimitive -> (element.contentOrNull?.length ?: 0) > MAX_TEXT
    }

    /** Blocs contenus dans [element], directement ou dans un objet intermédiaire. */
    private fun children(element: JsonElement): List<JsonElement> = when (element) {
        is JsonObject -> element.entries.flatMap { (k, v) -> if (k in BLOCK_KEYS && v is JsonArray) v else children(v) }
        is JsonArray -> element.flatMap { children(it) }
        else -> emptyList()
    }

    /** Ligne du bloc [index] (« 2 », « 2.1 »), puis celles de ses sous-blocs. */
    private fun block(index: String, item: JsonElement): List<String> {
        val nameKey = (item as? JsonObject)?.let { o -> NAME_KEYS.firstOrNull { o[it]?.text() != null } }
        val name = nameKey?.let { (item as JsonObject)[it]?.text()?.clip() }
        val fields = leaves(item).filterNot { nameKey != null && it.path == nameKey }.joinToString(", ")
        val nested = children(item)
        val line = "Bloc $index" + (name?.let { " « $it »" } ?: "") + (fields.takeIf { it.isNotEmpty() }?.let { " : $it" } ?: "") +
            (if (nested.isEmpty()) "" else " · ${nested.size} sous-bloc(s)")
        return listOf(line) + nested.flatMapIndexed { i, child -> block("$index.${i + 1}", child) }
    }

    /**
     * Lignes « ce qui part vers COROS » ; vide si les arguments sont illisibles. Sans code de sport, une séance au nom de
     * natation est affichée « Natation » ; pour une séance de la bibliothèque (seul le workoutId part), d'après
     * [title], le titre de la proposition.
     */
    fun lines(tool: String, argumentsJson: String, title: String? = null): List<String> {
        // Écriture dans l'app : l'avant / après est calculé par l'app et porté par la carte, rien à relire ici.
        LOCAL_LABELS[tool]?.let { return listOf(it) }
        val parsed = runCatching { Json.parseToJsonElement(argumentsJson) }.getOrNull() ?: return emptyList()
        // Le résumé du coach n'est retiré qu'à la racine, comme avant l'envoi : un champ du même nom plus bas part vers COROS.
        val root = if (parsed is JsonObject) JsonObject(parsed - Prompts.PROPOSAL_FIELD) else parsed
        val found = linkedMapOf<String, String>()
        val blocks = mutableListOf<JsonArray>()
        collect(root, found, blocks)
        return buildList {
            add(toolLabel(tool))
            found["date"]?.let { add("Date : ${day(it).clip()}") }
            found["id"]?.let { add("Séance visée : ${it.clip()}") }
            found["name"]?.let { add("Nom : ${it.clip()}") }
            when {
                found["sport"] != null -> add("Sport : ${sport(found.getValue("sport")).clip()}")
                found["name"]?.let(PlanRules::swim) == true -> add("Sport : Natation")
                tool == "scheduleWorkout" && title != null && PlanRules.swim(title) -> add("Sport : Natation (d'après le titre proposé)")
            }
            found["description"]?.let { add("Description : ${it.clip()}") }
            // Tout le reste, sans tri : un champ que l'app ne connaît pas part aussi vers COROS.
            leaves(root).filterNot { shown(it, found) }.takeIf { it.isNotEmpty() }?.let { add("Autres champs : ${it.joinToString(", ")}") }
            val items = blocks.flatten()
            val details = items.flatMapIndexed { i, item -> block("${i + 1}", item) }
            if (blocks.isNotEmpty()) add("${items.size} bloc(s)")
            addAll(details.take(MAX_BLOCK_LINES))
            val missing = listOfNotNull(
                "${details.size - MAX_BLOCK_LINES} bloc(s) ou sous-bloc(s)".takeIf { details.size > MAX_BLOCK_LINES },
                "fin d'un texte long".takeIf { hasLongText(root) },
            )
            if (missing.isNotEmpty()) add("$INCOMPLETE : ${missing.joinToString(", ")}. Lis les arguments complets avant de valider.")
        }
    }
}
