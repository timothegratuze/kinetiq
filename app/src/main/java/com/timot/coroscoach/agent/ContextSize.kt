package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ToolResultSize
import com.timot.coroscoach.mcp.ToolCatalog
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Taille d'une requête au coach, morceau par morceau : consignes du mode, sections du contexte (« ## … »),
 * définitions d'outils. Sert à décider quoi garder d'office et quoi laisser derrière un outil.
 * Jetons estimés à 4 caractères par jeton (repère courant) : à comparer aux jetons réels notés sous chaque réponse.
 */
object ContextSize {
    const val CHARS_PER_TOKEN = 4.0
    const val SYSTEM = "Consignes du mode"
    const val CONTEXT = "Contexte du moment"
    const val COROS_READ = "Outils COROS, lecture"
    const val COROS_WRITE = "Outils COROS, écriture"
    const val APP_TOOLS = "Outils de l'app"
    const val ON_DEMAND = "Outils d'écriture COROS, à la demande (hors requête tant qu'ils ne sont pas chargés)"

    data class Part(val group: String, val label: String, val chars: Int)

    data class Report(val parts: List<Part>) {
        /** Ce qui part au premier appel : les outils à la demande n'y sont pas. */
        val total: Int get() = parts.filter { it.group != ON_DEMAND }.sumOf { it.chars }
        fun group(name: String): Int = parts.filter { it.group == name }.sumOf { it.chars }
    }

    /** Sections du contexte, coupées aux titres « ## » ; l'intitulé est raccourci avant sa parenthèse. */
    fun sections(context: String): List<Part> {
        val parts = mutableListOf<Part>()
        var label = "En-tête"
        val current = StringBuilder()
        fun flush() {
            if (current.isNotBlank()) parts += Part(CONTEXT, label, current.length)
            current.clear()
        }
        context.lines().forEach { line ->
            if (line.startsWith("## ")) {
                flush()
                label = line.removePrefix("## ").substringBefore(" (").trim()
            }
            current.append(line).append('\n')
        }
        flush()
        return parts
    }

    fun tools(defs: List<JsonObject>, kinds: Map<String, ToolCatalog.Kind>): List<Part> = defs.map { d ->
        val name = runCatching { d["function"]!!.jsonObject["name"]!!.jsonPrimitive.content }.getOrDefault("?")
        val group = when (kinds[name]) {
            ToolCatalog.Kind.READ -> COROS_READ
            ToolCatalog.Kind.WRITE -> COROS_WRITE
            else -> APP_TOOLS
        }
        Part(group, name, d.toString().length)
    }

    fun report(system: String, context: String, defs: List<JsonObject>, kinds: Map<String, ToolCatalog.Kind>, onDemand: List<JsonObject> = emptyList()): Report =
        Report(listOf(Part(SYSTEM, SYSTEM, system.length)) + sections(context) + tools(defs, kinds) + tools(onDemand, kinds).map { it.copy(group = ON_DEMAND) })

    private fun chars(n: Int) = String.format(Locale.FRENCH, "%,d", n).replace(' ', ' ').replace(' ', ' ') + " car."

    fun tokens(chars: Int): String {
        val t = chars / CHARS_PER_TOKEN
        return if (t < 1000) "≈ ${t.roundToInt()} jetons" else String.format(Locale.FRENCH, "≈ %.1f k jetons", t / 1000)
    }

    private fun share(part: Int, total: Int) = if (total == 0) "0 %" else "${(part * 100.0 / total).roundToInt()} %"

    /** Une ligne par mode : total, puis consignes, contexte et outils. */
    fun summary(label: String, r: Report): String {
        val tools = r.group(COROS_READ) + r.group(COROS_WRITE) + r.group(APP_TOOLS)
        val onDemand = r.group(ON_DEMAND)
        return "$label : ${chars(r.total)}, ${tokens(r.total)} — consignes ${share(r.group(SYSTEM), r.total)}, " +
            "contexte ${share(r.group(CONTEXT), r.total)}, outils ${share(tools, r.total)} (${r.parts.count { it.group != SYSTEM && it.group != CONTEXT && it.group != ON_DEMAND }})" +
            (if (onDemand > 0) " ; à la demande : ${chars(onDemand)}, ${tokens(onDemand)}" else "")
    }

    /** Détail d'un mode : chaque groupe, puis ses morceaux du plus gros au plus petit. */
    fun detail(label: String, r: Report): String = buildString {
        appendLine("$label : ${chars(r.total)}, ${tokens(r.total)}")
        listOf(SYSTEM, CONTEXT, COROS_READ, COROS_WRITE, APP_TOOLS, ON_DEMAND).forEach { g ->
            val items = r.parts.filter { it.group == g }
            if (items.isEmpty()) return@forEach
            val sum = items.sumOf { it.chars }
            appendLine("$g : ${chars(sum)}, ${tokens(sum)}" + if (g == ON_DEMAND) "" else ", ${share(sum, r.total)}")
            if (g != SYSTEM) items.sortedByDescending { it.chars }.forEach {
                appendLine("  - ${it.label} : ${chars(it.chars)}" + if (g == ON_DEMAND) "" else " (${share(it.chars, r.total)})")
            }
        }
    }.trim()

    /** Résultats d'outils déjà reçus : renvoyés au modèle à chaque appel suivant de la même discussion. */
    fun toolResults(sizes: List<ToolResultSize>, days: Int): String = buildString {
        appendLine("Résultats d'outils des $days derniers jours (renvoyés au modèle à chaque appel suivant de la discussion) :")
        if (sizes.isEmpty()) appendLine("  aucun")
        sizes.forEach { s ->
            appendLine("  - ${s.toolName ?: "?"} : ${s.count} fois, moyenne ${chars(s.avgChars.roundToInt())}, max ${chars(s.maxChars)}")
        }
    }.trim()
}
