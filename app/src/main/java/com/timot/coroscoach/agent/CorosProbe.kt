package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.mcp.CorosMcpClient
import com.timot.coroscoach.mcp.ToolCatalog
import io.modelcontextprotocol.kotlin.sdk.types.Tool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * Sonde (outil de développement, Réglages → Outils) : appelle une fois les outils COROS de détail et de santé
 * que l'app n'exploite pas encore, sur la dernière course ou sortie vélo (et la dernière séance de piscine), et renvoie
 * leurs réponses brutes.
 * Sert à savoir quelles métriques COROS fournit vraiment (cadence, temps au sol, puissance, ressenti…), et comment
 * s'écrit une séance : schémas bruts des outils d'écriture (jamais appelés), détail d'une séance prévue, bibliothèque.
 * Une quinzaine d'appels COROS, aucun appel IA ; pas de fichier FIT (quota de 50 par 24 h).
 */
object CorosProbe {
    /** Outils liés à une activité (identifiant et sport remplis d'après la séance). */
    private val ACTIVITY_TOOLS = listOf("queryActivitySummary", "queryActivityDetail", "queryActivityLapData")

    /** Outils de santé, sur les 7 derniers jours. */
    private val HEALTH_TOOLS = listOf("queryDailyHealthData", "queryUserInfo", "queryDevices")

    private const val MAX_CHARS = 30_000

    /** Détail et tours d'une séance de piscine, gardés en entier (une séance de 40 à 60 longueurs). */
    private val SWIM_TOOLS = listOf("queryActivitySummary", "queryActivityLapData")
    private const val SWIM_MAX_CHARS = 120_000

    private val pretty = Json { prettyPrint = true }

    /** Schéma d'entrée tel que l'annonce COROS, avant nettoyage pour l'IA. */
    fun rawSchema(tool: Tool): JsonObject = rawSchema(tool.inputSchema.properties, tool.inputSchema.required, tool.inputSchema.defs)

    internal fun rawSchema(properties: JsonObject?, required: List<String>?, defs: JsonElement?): JsonObject = JsonObject(
        buildMap {
            put("type", JsonPrimitive("object"))
            properties?.let { put("properties", it) }
            required?.let { req -> put("required", JsonArray(req.map(::JsonPrimitive))) }
            defs?.let { put("\$defs", it) }
        },
    )

    /** Description et schéma brut de chaque outil d'écriture, dans l'ordre de [ToolCatalog.WRITE_TOOLS]. */
    internal fun writeSchemas(tools: Map<String, Pair<String?, JsonObject>>): String = buildString {
        ToolCatalog.WRITE_TOOLS.forEach { name ->
            appendLine()
            appendLine("### $name")
            val (description, schema) = tools[name] ?: run {
                appendLine("(outil absent du serveur)")
                return@forEach
            }
            description?.let { appendLine(it.trim()) }
            appendLine(pretty.encodeToString(JsonObject.serializer(), schema))
        }
    }.trim()

    /**
     * Arguments de `queryScheduledWorkoutDetails` pour la séance [row] : date remplie comme pour l'instantané, `idInPlan`
     * repris du calendrier (nombre ou texte selon le schéma).
     */
    internal fun scheduledArgs(properties: JsonObject?, required: List<String>?, row: PlanRow): JsonObject {
        // Fenêtre d'un jour centrée sur la séance : une date seule (ni début ni fin) reçoit ce jour-là.
        val filled = ArgFiller.fill(properties, required, DateWindow(0, 0), LocalDate.parse(row.isoDate))
        val id = row.idInPlan ?: return filled
        val key = properties?.keys?.firstOrNull { it.equals("idInPlan", ignoreCase = true) } ?: return filled
        val type = (properties[key] as? JsonObject)?.get("type")?.jsonPrimitive?.contentOrNull
        return JsonObject(filled + (key to if (type == "string") JsonPrimitive(id.toString()) else JsonPrimitive(id)))
    }

    /**
     * Courses récentes et leur indice d'efficacité : ce qui est gardé, puis les tours relus et chaque condition du
     * calcul, pour voir pourquoi une sortie manque au graphique. Un appel COROS par course, aucun appel IA.
     */
    suspend fun efficiency(mcp: CorosMcpClient, db: CoachDatabase, today: LocalDate = LocalDate.now(), days: Long = 14, max: Int = 6): String = buildString {
        val from = today.minusDays(days).toString()
        val runs = db.metrics().activitiesBetween(from, today.toString())
            .filter { DashboardStats.category(it.sport) == DashboardStats.SportCategory.RUN }
            .sortedByDescending { it.date }.take(max)
        val details = db.details().between(from, today.toString()).associateBy { it.labelId }
        val forms = db.runningForm().since(from).associateBy { it.labelId }
        appendLine("Efficacité des footings, $days derniers jours (${runs.size} courses)")
        runs.forEach { a ->
            appendLine()
            appendLine("${a.date} · ${a.title} · ${a.durationSeconds?.div(60)} min · ${a.distanceKm} km")
            val d = details[a.labelId]
            val stored = d?.laps?.let(LapAnalysis::decode).orEmpty()
            appendLine(
                "Gardé : " + when {
                    d == null -> "aucun détail"
                    d.laps == null -> "détail sans tours lus"
                    else -> "${stored.size} tours (${stored.count { it.hr != null }} avec FC), efficacité ${d.efficiency ?: "-"}"
                },
            )
            appendLine(forms[a.labelId]?.let { "Foulée : stable ${it.steady}, mesures ${RunningForm.hasDynamics(it)}" } ?: "Foulée : aucune ligne")
            val text = runCatchingCancellable { mcp.callForActivity(StrengthSync.LAP_TOOL, a) }.getOrNull()
            if (text == null || !LapAnalysis.readable(text)) {
                appendLine("Relecture : ${text?.let { "illisible : ${it.take(200)}" } ?: "échec COROS"}")
                return@forEach
            }
            val (km, structured) = LapAnalysis.split(text)
            val full = km.filter { it.distanceM >= 900 }
            val isKey = KeySession.matches(a.title, a.durationSeconds, true)
            appendLine("Relecture : groupes ${LapAnalysis.groups(text).map { (t, l) -> "$t:${l.size}" }}, km ${full.size} (${full.count { it.hr != null }} avec FC), séance ${structured.size}")
            appendLine("Conditions : clé $isKey, titre fractionné ${RunningForm.isIntervalTitle(a.title)}, répétitions séance ${LapAnalysis.workLaps(structured).size}, répétitions km ${LapAnalysis.kmWorkLaps(km).size}")
            appendLine("Km (brute/corrigée/FC) : " + full.joinToString(" ") { "${it.paceSec?.roundToInt()}/${it.adjustedPaceSec?.roundToInt()}/${it.hr}" })
            appendLine("Efficacité recalculée : ${LapAnalysis.analyze(km, structured, isKey, a.title, true)?.efficiency ?: "-"}")
        }
    }.trim()

    suspend fun run(mcp: CorosMcpClient, db: CoachDatabase, today: LocalDate = LocalDate.now()): String = buildString {
        val tools = mcp.listTools(refresh = true).associateBy { it.name }
        appendLine("# Sonde COROS du $today")
        appendLine("Outils annoncés par le serveur (${tools.size}) : ${tools.keys.sorted().joinToString(", ")}")
        val activity: ActivityLogEntity? = db.metrics().activitiesBetween(today.minusDays(30).toString(), today.toString())
            .filter { DashboardStats.isRunOrBike(it.sport) }
            .maxByOrNull { it.date }
        appendLine("Séance sondée : ${activity?.let { "${it.date} · ${it.title} · ${it.sport} (labelId ${it.labelId}, sport ${it.sportType})" } ?: "aucune course ni vélo sur 30 jours"}")
        suspend fun call(name: String, args: kotlinx.serialization.json.JsonObject) {
            appendLine()
            appendLine("## $name")
            val tool = tools[name]
            if (tool == null) {
                appendLine("(outil absent du serveur)")
                return
            }
            appendLine("Schéma d'entrée : ${tool.inputSchema.properties}")
            appendLine("Arguments envoyés : $args")
            val outcome = runCatchingCancellable { mcp.callTool(name, args) }
            outcome.onSuccess { o ->
                appendLine(if (o.isError) "Réponse (erreur) :" else "Réponse (${o.text.length} caractères) :")
                appendLine(o.text.take(MAX_CHARS))
                if (o.text.length > MAX_CHARS) appendLine("…[tronqué]")
            }.onFailure { appendLine("Échec : ${it.message}") }
        }
        if (activity != null) {
            ACTIVITY_TOOLS.forEach { name ->
                val tool = tools[name] ?: return@forEach call(name, kotlinx.serialization.json.JsonObject(emptyMap()))
                call(name, StrengthInspector.activityArgs(tool.inputSchema.properties, tool.inputSchema.required, activity))
            }
        }
        // Natation : dernière séance de piscine, détail et tours en entier (longueurs, nage, mouvements, SWOLF), pour
        // savoir ce que le MCP officiel renvoie avant d'en tirer le suivi natation.
        val swim: ActivityLogEntity? = db.metrics().activitiesBetween(today.minusDays(30).toString(), today.toString())
            .filter { DashboardStats.category(it.sport) == DashboardStats.SportCategory.SWIM }
            .maxByOrNull { it.date }
        appendLine()
        appendLine("## Natation")
        appendLine("Séance sondée : ${swim?.let { "${it.date} · ${it.title} · ${it.sport} (labelId ${it.labelId}, sport ${it.sportType})" } ?: "aucune natation sur 30 jours"}")
        if (swim != null) {
            SWIM_TOOLS.forEach { name ->
                appendLine()
                appendLine("### $name (natation)")
                val tool = tools[name] ?: run { appendLine("(outil absent du serveur)"); return@forEach }
                val args = StrengthInspector.activityArgs(tool.inputSchema.properties, tool.inputSchema.required, swim)
                appendLine("Arguments envoyés : $args")
                runCatchingCancellable { mcp.callTool(name, args) }
                    .onSuccess { o ->
                        appendLine(if (o.isError) "Réponse (erreur) :" else "Réponse (${o.text.length} caractères) :")
                        appendLine(o.text.take(SWIM_MAX_CHARS))
                        if (o.text.length > SWIM_MAX_CHARS) appendLine("…[tronqué]")
                    }
                    .onFailure { appendLine("Échec : ${it.message}") }
            }
        }
        // Prédictions à une date passée : si COROS les fournit, l'historique de la trajectoire peut être reconstitué.
        tools[SnapshotSection.FITNESS.tool]?.let { tool ->
            val past = ArgFiller.fill(tool.inputSchema.properties, tool.inputSchema.required, DateWindow(-30, -28), today)
            call(tool.name, kotlinx.serialization.json.JsonObject(past + ("section" to JsonPrimitive("overview"))))
        }
        // Sections lues par l'app dans un outil partagé, avec les arguments qu'elle envoie.
        listOf(SnapshotSection.RECOVERY, SnapshotSection.LOAD, SnapshotSection.FITNESS, SnapshotSection.RESTING_HR).forEach { section ->
            appendLine()
            append("# Section ${section.label}")
            call(section.tool, tools[section.tool]?.let { section.arguments(it, section.window, today) } ?: kotlinx.serialization.json.JsonObject(emptyMap()))
        }
        // Calendrier des 6 derniers jours : le prévu face à réalisé du bilan hebdo suppose que COROS le renvoie.
        tools[SnapshotSection.SCHEDULE.tool]?.let { tool ->
            call(tool.name, ArgFiller.fill(tool.inputSchema.properties, tool.inputSchema.required, DateWindow(-6, -1), today))
        }
        HEALTH_TOOLS.forEach { name ->
            val tool = tools[name]
            call(name, tool?.let { ArgFiller.fill(it.inputSchema.properties, it.inputSchema.required, DateWindow(-6, 0), today) } ?: kotlinx.serialization.json.JsonObject(emptyMap()))
        }
        // Écritures : forme exacte d'une séance (allures, durées, sections), pour la vérifier avant la carte et la modifier
        // sans l'IA. Les outils d'écriture ne sont jamais appelés ; la séance prévue et la bibliothèque sont seulement lues.
        appendLine()
        appendLine("## Outils d'écriture (schémas bruts, non appelés)")
        appendLine(writeSchemas(ToolCatalog.WRITE_TOOLS.mapNotNull { n -> tools[n]?.let { n to (it.description to rawSchema(it)) } }.toMap()))
        val upcoming = tools[SnapshotSection.SCHEDULE.tool]?.let { tool ->
            runCatchingCancellable { mcp.callTool(tool.name, ArgFiller.fill(tool.inputSchema.properties, tool.inputSchema.required, DateWindow(0, 13), today)).text }
                .getOrNull()?.let(ScheduleParser::parse)
                ?.filter { it.idInPlan != null && it.isoDate != null && it.isoDate >= today.toString() }
                // Une séance avec distance (course ou vélo) d'abord : la muscu n'est pas modifiable par MCP.
                ?.minByOrNull { "Distance:" !in it.details }
        }
        appendLine()
        appendLine("Séance prévue lue : ${upcoming?.let { "${it.isoDate} · ${it.title} (idInPlan ${it.idInPlan})" } ?: "aucune sur 14 jours"}")
        tools["queryScheduledWorkoutDetails"]?.let { tool ->
            if (upcoming != null) call(tool.name, scheduledArgs(tool.inputSchema.properties, tool.inputSchema.required, upcoming))
        }
        tools["queryWorkoutLibrary"]?.let { tool ->
            call(tool.name, ArgFiller.fill(tool.inputSchema.properties, tool.inputSchema.required, DateWindow(0, 0), today))
        }
        // Courses des 60 derniers jours dont les tours gardés sont vides (aucun tour au km ni de séance) : réponse brute
        // des deux plus récentes, pour voir ce que COROS renvoie pour elles.
        val since = today.minusDays(60).toString()
        val runs = db.metrics().activitiesBetween(since, today.toString()).filter { DashboardStats.category(it.sport) == DashboardStats.SportCategory.RUN }.associateBy { it.labelId }
        val empty = db.details().between(since, today.toString()).filter { it.labelId in runs && it.laps != null && LapAnalysis.decode(it.laps).isEmpty() }
        appendLine()
        appendLine("## Courses aux tours vides : ${empty.joinToString { "${it.date} ${runs[it.labelId]?.title}" }.ifEmpty { "aucune" }}")
        empty.sortedByDescending { it.date }.take(2).forEach { d ->
            val a = runs.getValue(d.labelId)
            val tool = tools["queryActivityLapData"] ?: return@forEach
            val text = runCatchingCancellable { mcp.callTool(tool.name, StrengthInspector.activityArgs(tool.inputSchema.properties, tool.inputSchema.required, a)).text }.getOrElse { "Échec : ${it.message}" }
            appendLine()
            appendLine("### ${a.date} ${a.title} (${a.sport}, ${a.durationSeconds} s, ${a.distanceKm} km, sport ${a.sportType})")
            appendLine("Groupes : " + LapAnalysis.groups(text).map { (t, l) -> "$t:${l.size}(${l.take(3).joinToString { "${it.distanceM.toInt()}m/${it.seconds.toInt()}s/${it.paceSec?.toInt()}" }})" })
            appendLine(text.take(1500))
        }
    }.trim()
}
