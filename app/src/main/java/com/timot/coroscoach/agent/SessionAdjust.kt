package com.timot.coroscoach.agent

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Check-in par règles, sans IA, pour un signal faible : une seule alerte physiologique (récupération, VFC, sommeil,
 * FC de repos) et aucun ressenti négatif. Séance clé du jour écrite par l'app : allégée de 25 % ([WorkoutTransform]) ;
 * footing : gardé, à l'écoute. Douleur, fatigue déclarée, plusieurs alertes, FC nocturne en hausse (début de maladie)
 * ou séance inconnue de l'app : le coach, comme avant.
 */
object SessionAdjust {
    enum class Decision { KEEP, REDUCE, ASK_COACH }

    /** Alertes du check-in traitées sans IA quand elles sont seules ([Readiness.alerts]). */
    private val WEAK = listOf("Récupération faible", "VFC sous la normale", "Sommeil court", "Score de sommeil bas", "FC repos élevée")

    fun isWeak(alert: String): Boolean = WEAK.any { alert.startsWith(it) }

    /** [subjective] : ressenti négatif déclaré ; [key] : séance clé du jour écrite par l'app (null : pas de séance connue). */
    fun decide(alerts: List<String>, subjective: Boolean, key: Boolean?): Decision = when {
        subjective || alerts.size != 1 || !isWeak(alerts.single()) || key == null -> Decision.ASK_COACH
        key -> Decision.REDUCE
        else -> Decision.KEEP
    }
}

/**
 * Séance allégée d'après ses arguments COROS : 25 % de répétitions en moins (une au moins) à partir de 4 répétitions,
 * chaque effort raccourci de 25 % avec 2 ou 3 répétitions (une de moins ferait −50 % ou −33 %), ou bloc de travail
 * continu raccourci de 25 % ; échauffement, récupérations et retour au calme inchangés. Nom et description le disent.
 */
object WorkoutTransform {
    const val CUT = 0.25
    private const val SUFFIX = " (allégée)"

    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toDoubleOrNull()?.roundToInt() }

    /** À partir de 4 répétitions, une de moins fait −25 % au plus ; en dessous, les efforts sont raccourcis. */
    private const val MIN_REPEATS_TO_DROP = 4

    private fun isGroup(s: JsonObject) = s["sets"] is JsonArray || (s["intervalGroup"] as? JsonPrimitive)?.booleanOrNull == true

    /** Effort (section de travail au temps ou à la distance) raccourci de [CUT] ; null si rien à raccourcir. */
    private fun shorten(s: JsonObject): JsonObject? {
        if (s.int("sectionType") != 2 || s.int("targetType") !in setOf(1, 2)) return null
        val value = s.int("targetValue") ?: return null
        // Durée arrondie à 30 s, distance à 100 m.
        val step = if (s.int("targetType") == 2) 30 else 100
        val next = ((value * (1 - CUT)) / step).roundToInt().coerceAtLeast(1) * step
        if (next >= value) return null
        return JsonObject(s + ("targetValue" to JsonPrimitive(next)))
    }

    /** Arguments de la séance allégée ; null si rien n'est à alléger (pas de travail, une seule répétition). */
    fun reduce(args: JsonObject): JsonObject? {
        val course = args["course"] as? JsonObject ?: return null
        val sections = course["sections"] as? JsonArray ?: return null
        var changed = false
        val reduced = sections.map { e ->
            val s = e as? JsonObject ?: return@map e
            when {
                isGroup(s) -> {
                    val repeats = s.int("repeats") ?: return@map e
                    if (repeats < 2) return@map e
                    changed = true
                    // 2 ou 3 répétitions : une de moins ferait −50 % ou −33 % ; chaque effort est raccourci de 25 %.
                    if (repeats < MIN_REPEATS_TO_DROP) {
                        val sets = s["sets"] as? JsonArray
                        val shortened = sets?.map { c -> (c as? JsonObject)?.let(::shorten) ?: c }
                        if (sets != null && shortened != sets) return@map JsonObject(s + ("sets" to JsonArray(shortened!!)))
                    }
                    JsonObject(s + ("repeats" to JsonPrimitive(minOf(repeats - 1, ceil(repeats * (1 - CUT)).toInt()))))
                }
                else -> shorten(s)?.also { changed = true } ?: e
            }
        }
        if (!changed) return null
        val name = (course["courseName"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val description = (course["courseDescription"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val newCourse = JsonObject(
            course + mapOf<String, JsonElement>(
                "sections" to JsonArray(reduced),
                "courseName" to JsonPrimitive((name.removeSuffix(SUFFIX) + SUFFIX).take(100)),
                "courseDescription" to JsonPrimitive("Allégée au check-in (travail −25 %, signal de récupération faible). $description".trim()),
            ),
        )
        return JsonObject(args - "idInPlan" + ("course" to newCourse))
    }
}
