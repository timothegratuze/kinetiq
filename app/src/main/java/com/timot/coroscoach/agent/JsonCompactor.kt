package com.timot.coroscoach.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlin.math.roundToLong

/**
 * Réduit les réponses COROS avant de les donner au LLM (économie de tokens).
 * COROS répond surtout en texte formaté ; le JSON éventuel est élagué (nulls, listes longues…).
 */
object JsonCompactor {
    private const val MAX_ARRAY = 40
    private const val MAX_DEPTH = 8
    private const val MAX_STRING = 2_000

    /**
     * Lignes retirées : coordonnées GPS (sensibles, inutiles au coaching), points de séries
     * temporelles (VFC toutes les 5 min…) et leurs en-têtes.
     */
    private val DROPPED_LINES = listOf(
        Regex("""^\s*(Start |End )?Coordinates\s*:.*$""", RegexOption.IGNORE_CASE),
        Regex("""^\s*timestamp=\d+,.*$"""),
        Regex("""^.*Time Series.*$"""),
    )

    /** Consigne longue répétée à chaque entrée (ex. calendrier COROS) : gardée une seule fois. */
    private const val DEDUP_MIN_LENGTH = 80

    /** Lignes en plus à retirer pour l'instantané (horodatages bruts des activités). */
    val SNAPSHOT_EXTRA_DROPS = listOf(Regex("""^\s*Time Window\s*:.*$"""))

    fun compact(text: String, maxChars: Int, extraDrops: List<Regex> = emptyList()): String {
        val element = runCatching { Json.parseToJsonElement(text.trim()) }.getOrNull()
        val compacted = when {
            element is JsonPrimitive && element.isString -> cleanText(element.content, extraDrops)
            element is JsonObject || element is JsonArray -> prune(element, 0)?.toString() ?: "{}"
            else -> cleanText(text, extraDrops)
        }
        return if (compacted.length > maxChars) compacted.take(maxChars) + "…[tronqué]" else compacted
    }

    internal fun cleanText(text: String, extraDrops: List<Regex> = emptyList()): String {
        val drops = DROPPED_LINES + extraDrops
        val seenLong = HashSet<String>()
        return text.lineSequence()
            .filterNot { line -> drops.any { it.matches(line) } }
            // Points de série collés sur une seule ligne (« 2026-10-08: timestamp=…, timestamp=… »)
            .filterNot { line -> Regex("timestamp=").findAll(line).count() >= 3 }
            .filter { line -> line.trim().length < DEDUP_MIN_LENGTH || seenLong.add(line.trim()) }
            .joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    internal fun prune(element: JsonElement, depth: Int): JsonElement? = when (element) {
        is JsonNull -> null
        is JsonPrimitive -> prunePrimitive(element)
        is JsonArray -> {
            if (depth >= MAX_DEPTH) {
                JsonPrimitive("[${element.size} éléments]")
            } else {
                val items = element.take(MAX_ARRAY).mapNotNull { prune(it, depth + 1) }
                val extra = element.size - MAX_ARRAY
                when {
                    items.isEmpty() -> null
                    extra > 0 -> JsonArray(items + JsonPrimitive("… +$extra éléments"))
                    else -> JsonArray(items)
                }
            }
        }
        is JsonObject -> {
            if (depth >= MAX_DEPTH) {
                JsonPrimitive("{…}")
            } else {
                val fields = element.mapNotNull { (k, v) -> prune(v, depth + 1)?.let { k to it } }.toMap()
                fields.takeIf { it.isNotEmpty() }?.let(::JsonObject)
            }
        }
    }

    private fun prunePrimitive(p: JsonPrimitive): JsonElement? {
        if (p.isString) {
            val s = p.content
            return when {
                s.isEmpty() -> null
                s.length > MAX_STRING -> JsonPrimitive(cleanText(s).take(MAX_STRING) + "…")
                else -> JsonPrimitive(cleanText(s))
            }
        }
        if (p.longOrNull != null) return p
        val d = p.doubleOrNull ?: return p
        // Arrondi à 2 décimales
        return JsonPrimitive((d * 100).roundToLong() / 100.0)
    }
}
