package com.timot.coroscoach.agent

import androidx.annotation.VisibleForTesting
import com.timot.coroscoach.data.Settings
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.ConversationEntity
import com.timot.coroscoach.data.db.MessageEntity
import com.timot.coroscoach.data.db.PendingActionEntity
import com.timot.coroscoach.data.db.RacePriority
import com.timot.coroscoach.data.db.Role
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.llm.LlmProvider
import com.timot.coroscoach.llm.LlmResponse
import com.timot.coroscoach.llm.LlmToolCall
import com.timot.coroscoach.llm.ModelTier
import com.timot.coroscoach.llm.Msg
import com.timot.coroscoach.llm.SchemaSanitizer
import com.timot.coroscoach.mcp.ArgumentRepair
import com.timot.coroscoach.mcp.CorosMcpClient
import com.timot.coroscoach.mcp.CorosUnavailableException
import com.timot.coroscoach.mcp.ToolCatalog
import com.timot.coroscoach.mcp.ToolOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.time.LocalDate
import java.time.ZonedDateTime

/** Ce dont l'agent a besoin côté COROS (interface pour pouvoir le simuler en test). */
interface CorosTools {
    suspend fun tools(): List<ToolSpec>?
    suspend fun call(name: String, arguments: JsonObject): ToolOutcome
    suspend fun snapshot(): String?
}

data class ToolSpec(
    val name: String,
    val description: String?,
    val properties: JsonObject?,
    val required: List<String>?,
    val defs: JsonObject?,
    val readOnlyHint: Boolean?,
)

class McpCorosTools(
    private val mcp: CorosMcpClient,
    private val contextSnapshot: ContextSnapshot,
) : CorosTools {
    override suspend fun tools(): List<ToolSpec>? = runCatchingCancellable {
        mcp.listTools().map {
            ToolSpec(
                name = it.name,
                description = it.description ?: it.title,
                properties = it.inputSchema.properties,
                required = it.inputSchema.required,
                defs = it.inputSchema.defs,
                readOnlyHint = it.annotations?.readOnlyHint,
            )
        }
    }.getOrNull()

    override suspend fun call(name: String, arguments: JsonObject) = mcp.callTool(name, arguments)

    override suspend fun snapshot(): String? = contextSnapshot.get()
}

/**
 * Boucle agentique : le LLM appelle les outils COROS de lecture (exécutés directement),
 * les outils locaux (profil/mémoire), et les outils d'écriture COROS — interceptés et
 * transformés en propositions [PendingActionEntity] à valider.
 */
class CoachAgent(
    private val llm: LlmProvider,
    private val coros: CorosTools,
    private val db: CoachDatabase,
    private val settings: suspend () -> Settings,
    private val localTools: LocalTools,
    private val clock: () -> ZonedDateTime = { ZonedDateTime.now() },
    /** Résumé météo (aujourd'hui + 2 j) injecté dans le prompt ; null si indisponible. */
    private val weather: suspend () -> String? = { null },
    /** Début (true) et fin (false) d'une consultation du modèle approfondi : maintien en vie, notification. */
    private val deepActivity: suspend (conversationId: Long, active: Boolean) -> Unit = { _, _ -> },
    /** Indisponibilités de l'agenda du téléphone (null si l'option est coupée). */
    private val agenda: suspend () -> String? = { null },
    /** Température relevée des sorties à évaluer par [HrAnomaly] (clé : labelId) ; absente si inconnue. */
    private val runTemperatures: suspend (List<ActivityLogEntity>) -> Map<String, Double> = { emptyMap() },
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** Prévu face à réalisé du bilan hebdo : jour, heure de lecture, texte. */
    @Volatile
    private var complianceCache: Triple<LocalDate, Long, String?>? = null

    /** Affûtage de la course à venir (bilan hebdo, briefing) : jour, heure de lecture, texte. */
    @Volatile
    private var taperCache: Triple<LocalDate, Long, String?>? = null

    /** Après une écriture COROS : prévu face à réalisé et affûtage relus au prochain tour, comme l'instantané. */
    fun invalidateCaches() {
        complianceCache = null
        taperCache = null
    }

    /** Mémoire telle qu'affichée au début du tour en cours, par discussion (numéros figés pendant le tour). */
    @VisibleForTesting
    internal val turnMemories = java.util.concurrent.ConcurrentHashMap<Long, List<com.timot.coroscoach.data.db.MemoryEntity>>()

    /** Correcteur des écritures du tour en cours, par discussion : faits lus une fois par tour. */
    @VisibleForTesting
    internal val turnGuards = java.util.concurrent.ConcurrentHashMap<Long, PlanGuard>()

    /** Lot des propositions du tour en cours, par discussion (début du tour en ms). */
    @VisibleForTesting
    internal val turnBatches = java.util.concurrent.ConcurrentHashMap<Long, Long>()

    /**
     * Un tour du coach. [deepBrief] : génération confiée directement au modèle approfondi avec ce brief (semaine du
     * dimanche), sans passer par le modèle principal.
     */
    suspend fun run(conversationId: Long, deepBrief: String? = null) {
        try {
            runTurn(conversationId, deepBrief)
        } finally {
            // État du tour, libéré quoi qu'il arrive : aucune entrée ne doit rester par conversation depuis le
            // lancement du process (consultDeep est appelé directement, aucun launch ni async ne survit au tour).
            turnMemories.remove(conversationId)
            turnGuards.remove(conversationId)
            turnBatches.remove(conversationId)
        }
    }

    private suspend fun runTurn(conversationId: Long, deepBrief: String? = null) {
        val stored = db.conversations().get(conversationId) ?: return
        val mode = AgentMode.fromKind(stored.kind)
        val s = settings()
        // Longue discussion : anciens échanges résumés une fois (modèle léger) avant le tour.
        val conversation = condense(stored)
        // Check-in : modèle léger ; sinon le modèle principal. Il mène l'échange et réunit les données ; le modèle
        // approfondi (lent, coûteux) n'est consulté (consult_deep_model) que pour concevoir : plan, briefing de course,
        // réorganisation de plusieurs jours du plan.
        val tier = if (mode == AgentMode.CHECKIN) ModelTier.LIGHT else ModelTier.MAIN

        val prepared = prepare(conversation, mode, s)
        val kinds = prepared.kinds
        val toolDefs = prepared.toolDefs
        val deepToolDefs = prepared.deepToolDefs
        val contextText = prepared.contextText
        val systemPrompt = prepared.systemPrompt
        val writeDefs = prepared.writeDefs
        // Outils d'écriture déjà chargés dans la discussion : gardés pour les propositions suivantes.
        val loaded = linkedSetOf<String>()
        val before = db.messages().list(conversationId)
        before.filter { it.role == Role.TOOL && it.toolName == Prompts.LOAD_WRITE_TOOLS }.forEach { m ->
            Regex("""\w+""").findAll(m.content.orEmpty()).map { it.value }.filterTo(loaded) { it in writeDefs }
        }
        fun history(messages: List<MessageEntity>) = HistoryBuilder.build(messages, conversation.summary, conversation.summaryUpTo, contextText)
        // Briefing de course : une fois rédigé, les questions de suivi restent sur le modèle principal (pas de nouvel Argon
        // à chaque réponse ; il peut encore être consulté explicitement via consult_deep_model).
        val briefWritten = mode == AgentMode.RACE && before.any { it.role == Role.ASSISTANT && !it.hidden && !it.content.isNullOrBlank() }
        // Numéros de mémoire figés pour tout le tour : plusieurs forget_memory d'une même réponse visent les bonnes notes.
        turnMemories[conversationId] = db.memories().all()
        turnGuards[conversationId] = PlanGuard(db, coros, clock().toLocalDate())
        turnBatches[conversationId] = clock().toInstant().toEpochMilli()
        // Début du tour : dernier message de l'athlète (ou déclencheur), avant les échanges d'outils de ce tour.
        val turnStart = before.lastOrNull { it.role == Role.USER }?.id ?: 0L
        if (deepBrief != null) {
            consultDeep(conversationId, deepBrief, turnStart, Prompts.instructions(mode, deepPhase = true), ::history, deepToolDefs, kinds, s, fromApp = true)
            return
        }

        var iterations = 0
        while (true) {
            val history = history(db.messages().list(conversationId))
            val forceAnswer = iterations >= s.maxToolIterations
            val response = llm.chat(
                tier = tier,
                messages = listOf(Msg.system(systemPrompt)) + history,
                tools = toolDefs + loaded.mapNotNull { writeDefs[it] },
                toolChoice = if (forceAnswer) "none" else "auto",
                reasoningEffort = s.reasoningEffort.ifBlank { null },
            )
            val content = response.content?.trim()
            // Briefing : rédigé par le modèle approfondi ; une réponse directe du principal lui sert de brief.
            val briefInstead = mode == AgentMode.RACE && !briefWritten && response.toolCalls.isEmpty() && !content.isNullOrBlank()
            db.messages().insert(
                MessageEntity(
                    conversationId = conversationId,
                    role = Role.ASSISTANT,
                    content = content,
                    toolCallsJson = response.rawToolCalls?.toString(),
                    hidden = content.isNullOrBlank() || briefInstead,
                    model = response.caption(),
                    reasoning = response.reasoning,
                ),
            )
            db.conversations().touch(conversationId)

            if (briefInstead) {
                consultDeep(conversationId, content.orEmpty(), turnStart, Prompts.instructions(mode, deepPhase = true), ::history, deepToolDefs, kinds, s)
                return
            }
            if (response.toolCalls.isEmpty() || forceAnswer) {
                // Réponse vide, ou coupée par la limite de longueur : la cause est dite, pas une réponse en apparence complète.
                endNote(response, content)?.let {
                    db.messages().insert(MessageEntity(conversationId = conversationId, role = Role.EVENT, content = it))
                }
                return
            }
            // Consultation honorée seulement là où l'outil est fourni : un appel inventé ailleurs ne lance pas 30 min d'Argon.
            val consult = response.toolCalls.firstOrNull { it.name == Prompts.CONSULT_DEEP }?.takeIf { ToolScope.allowsDeep(mode) }
            // Une écriture n'est acceptée que si son schéma a été envoyé à cet appel (chargé avant cette réponse).
            val sent = loaded.toSet()
            val reads = readTogether(conversationId, response, kinds)
            for (call in response.toolCalls) {
                val result = reads[call.id] ?: when (call.name) {
                    Prompts.CONSULT_DEEP -> if (ToolScope.allowsDeep(mode)) "Transmis au modèle approfondi."
                    else "Erreur : outil indisponible dans ce mode. Propose toi-même les ajustements des prochains jours."
                    Prompts.LOAD_WRITE_TOOLS -> loadWrite(call, writeDefs.keys, loaded)
                    else -> executeTool(conversationId, call, kinds, truncated = response.truncated) { it in sent }
                }
                db.messages().insert(
                    MessageEntity(
                        conversationId = conversationId,
                        role = Role.TOOL,
                        content = result,
                        toolCallId = call.id,
                        toolName = call.name,
                        hidden = true,
                    ),
                )
            }
            if (consult != null) {
                val brief = runCatchingCancellable { json.parseToJsonElement(consult.argumentsJson).jsonObject["brief"]?.let(::textOf) }.getOrNull()
                // Préparation : le brief de la semaine écrit par l'app accompagne celui du modèle principal.
                val weekBrief = if (mode == AgentMode.PLAN) runCatchingCancellable { weekBrief(clock().toLocalDate()) }.getOrNull() else null
                val full = listOfNotNull(brief?.takeIf { it.isNotBlank() } ?: content?.takeIf { it.isNotBlank() }, weekBrief).joinToString("\n\n")
                consultDeep(conversationId, full, turnStart, Prompts.instructions(mode, deepPhase = true), ::history, deepToolDefs, kinds, s)
                return
            }
            iterations++
        }
    }

    /** Requête d'un tour, sans l'historique : outils exposés, consignes fixes, contexte du moment. */
    private class Prepared(
        val kinds: Map<String, ToolCatalog.Kind>,
        /** Outils envoyés d'office ; les outils d'écriture COROS n'y sont pas ([writeDefs], chargés à la demande). */
        val toolDefs: List<JsonObject>,
        val deepToolDefs: List<JsonObject>,
        val writeDefs: Map<String, JsonObject>,
        val systemPrompt: String,
        val contextText: String,
    )

    private suspend fun prepare(conversation: ConversationEntity, mode: AgentMode, s: Settings): Prepared {
        val corosTools = coros.tools()
        // Tour automatique (check-in, débrief, bilans, briefing) sans COROS : pas d'appel à l'IA sans données (facturé),
        // la tâche réessaiera. En discussion, le coach travaille avec ce que l'athlète dit et le signale.
        if (corosTools == null && mode in NEEDS_COROS) throw CorosUnavailableException("outils COROS indisponibles, nouvel essai plus tard")
        val kinds = mutableMapOf<String, ToolCatalog.Kind>()
        val toolDefs = mutableListOf<JsonObject>()
        val writeDefs = linkedMapOf<String, JsonObject>()
        val writeSummaries = linkedMapOf<String, String>()
        corosTools?.forEach { tool ->
            val kind = ToolCatalog.classify(tool.name, tool.readOnlyHint)
            if (kind == ToolCatalog.Kind.HIDDEN || !ToolScope.allows(mode, tool.name)) return@forEach
            kinds[tool.name] = kind
            var params = SchemaSanitizer.forTool(tool.properties, tool.required, tool.defs)
            var description = (tool.description ?: tool.name).take(1_000)
            if (kind == ToolCatalog.Kind.WRITE) {
                params = withProposal(params)
                description += " [ÉCRITURE : crée une proposition soumise à validation de l'athlète. Les objets imbriqués " +
                    "(course, sections, steps…) sont de vrais objets JSON, jamais des chaînes.]"
                // Schéma lourd (≈ 30 000 caractères) : envoyé seulement une fois chargé (load_coros_write_tools).
                writeDefs[tool.name] = Msg.functionTool(tool.name, description, params)
                writeSummaries[tool.name] = summary(tool.description, tool.name)
                return@forEach
            }
            toolDefs += Msg.functionTool(tool.name, description, params)
        }
        toolDefs += localTools.definitions(mode)
        // Modèle approfondi (plans, réorganisations) : il écrit presque toujours, ses outils d'écriture sont fournis d'office.
        val deepToolDefs = toolDefs.toList() + writeDefs.values
        if (writeDefs.isNotEmpty()) toolDefs += loadWriteTool(writeSummaries)
        if (ToolScope.allowsDeep(mode)) toolDefs += consultDeepTool(s.llmPlanModel)

        val today = clock().toLocalDate()
        // Courses lues une fois pour toutes les sections du contexte.
        val races = db.races().all()
        val recentPredictions = runCatchingCancellable { db.predictions().since(today.minusDays(90).toString()) }.getOrDefault(emptyList())
        val trajectory = runCatchingCancellable {
            Trajectory.compute(recentPredictions, races, today)?.let {
                "${it.race.name} (${it.race.date}, ${it.standard.label}) : ${Trajectory.describe(it)}"
            }
        }.getOrNull()
        // Prédictions des 14 jours avant chaque course comparable seulement : la table grandit d'une ligne par jour.
        val checkReport = runCatchingCancellable {
            val predictions = PredictionCheck.windows(races).flatMap { (from, until) -> db.predictions().between(from, until) }.distinctBy { it.date }
            PredictionCheck.compute(races, predictions)
        }.getOrNull()
        val predictionCheck = checkReport?.let(PredictionCheck::describe)
        // Records et meilleure performance : pas pour le check-in ni le débrief d'une séance.
        val raceHistoryText = if (mode == AgentMode.CHECKIN || mode == AgentMode.DEBRIEF) null else runCatchingCancellable {
            RaceHistory.describe(races, checkReport?.riegel, today)
        }.getOrNull()
        // Allures de référence (course ou test récents, sinon seuil COROS), dans tous les modes : sans elles, le check-in
        // citait les zones du profil, différentes de celles de la séance du jour.
        val pacesText = runCatchingCancellable {
            val activities = db.metrics().activitiesBetween(today.minusDays(PaceCalibration.RECENT_DAYS).toString(), today.toString())
            PaceCalibration.calibrate(races, activities, IntensityMix.threshold(recentPredictions, today.toString()), checkReport?.riegel, today)
                ?.let { FrameFlow.offset(db, it) }
                ?.let { PaceCalibration.describe(it, PaceCalibration.testDue(it, races, today)) }
        }.getOrNull()
        // Charpente active (calculée par l'app), dans tous les modes ; un brouillon en attente est signalé.
        val frameText = runCatchingCancellable {
            listOfNotNull(
                db.frames().active()?.let { FrameText.describe(it, db.frames().weeks(it.id), today) },
                // Signalé là où le coach peut le proposer : ailleurs, il n'a pas l'outil.
                if (ToolScope.allowsLocal(mode, LocalTools.ADAPT_FRAME)) {
                    FrameFlow.adaptation(db, today)?.takeIf { it.after.isNotEmpty() }?.line()
                } else {
                    null
                },
                db.frames().draft()?.let { "Brouillon préparé après une course, à adopter dans l'onglet Plan : ${FrameText.title(it, db.frames().weeks(it.id).size)}." },
            ).joinToString("\n").ifBlank { null }
        }.getOrNull()
        // Point à travailler pour la course visée (8 semaines de tours) : pas pour le check-in ni le débrief d'une séance.
        val limiterText = if (mode == AgentMode.CHECKIN || mode == AgentMode.DEBRIEF) null else runCatchingCancellable {
            val since = today.minusWeeks(Limiter.WEEKS).toString()
            Limiter.assess(
                races,
                db.metrics().activitiesBetween(since, today.toString()),
                db.details().between(since, today.toString()),
                recentPredictions,
                today,
            )?.takeIf { it.informative }?.let(Limiter::describe)
        }.getOrNull()
        val taperText = if ((mode != AgentMode.WEEKLY && mode != AgentMode.RACE) || corosTools == null) null else runCatchingCancellable {
            upcomingTaper(corosTools, today)
        }.getOrNull()
        val agendaText = runCatchingCancellable { agenda() }.getOrNull()
        val onDemand = listOfNotNull(
            runCatchingCancellable {
                RunningForm.headline(db.runningForm().since(today.minusWeeks(RunningForm.HISTORY_WEEKS).toString()), today)
                    ?.takeIf { ToolScope.allowsLocal(mode, LocalTools.GET_RUNNING_FORM) }
                    ?.let { "Foulée (${LocalTools.GET_RUNNING_FORM}) : $it" }
            }.getOrNull(),
        )
        val since = today.minusDays(MonthlyReview.HISTORY_DAYS).toString()
        val history = runCatchingCancellable {
            Triple(db.metrics().between(since, today.toString()), db.metrics().activitiesBetween(since, today.toString()), db.debriefs().since(since))
        }.getOrNull()
        // Statut, fraîcheur musculaire et constats d'habitudes : calculés sur le téléphone.
        val wellbeing = runCatchingCancellable { Wellbeing.load(db, today) }.getOrNull()
        val recentDetails = runCatchingCancellable { db.details().between(since, today.toString()) }.getOrDefault(emptyList())
        val recentStrength = runCatchingCancellable { db.strength().since(since) }.getOrDefault(emptyList())
        val loadText = history?.let { (metrics, activities, debriefs) ->
            runCatchingCancellable { LoadMonitor.describe(LoadMonitor.forStatus(LoadMonitor.compute(metrics, activities, debriefs, today, recentDetails, recentStrength), wellbeing?.guidance)) }.getOrNull()
        }
        // Séances des 7 derniers jours avec leur fiche COROS (charge, effets aérobie/anaérobie, type, ressenti, tours) et anomalie FC locale.
        val sessionsText = history?.let { (_, activities, _) ->
            val byId = recentDetails.associateBy { it.labelId }
            // Natation : SWOLF de référence et distance sans pause, calculés par l'app (pas d'analyse des tours).
            val swims = runCatchingCancellable { db.swim().since(today.minusDays(6).toString()) }.getOrDefault(emptyList()).associateBy { it.labelId }
            val recent = activities.filter { it.date >= today.minusDays(6).toString() }.sortedByDescending { it.date }
            val temperatures = runCatchingCancellable { runTemperatures(recent) }.getOrDefault(emptyMap())
            recent.mapNotNull { a ->
                val swim = swims[a.labelId]?.let { "\n  Natation : " + SwimStats.line(it, a.distanceKm?.times(1000)) }.orEmpty()
                val d = byId[a.labelId]
                val race = races.firstOrNull { it.debriefLabelId == a.labelId || (it.date == a.date && !it.dismissed) }
                val hrLine = runCatchingCancellable {
                    HrAnomaly.assessActivity(
                        a, activities, d,
                        isRace = race != null, tempC = temperatures[a.labelId],
                    )
                }.getOrNull()?.let { "\n  Anomalie FC (modèle personnel) : ${it.summary}" }.orEmpty()
                val line = d?.let(ActivityDetailParser::describe).orEmpty()
                val lap = d?.lapSummary?.takeIf { it.isNotBlank() }?.let { "\n  " + it.replace("\n", "\n  ") }.orEmpty()
                if (line.isBlank() && lap.isEmpty() && swim.isEmpty() && hrLine.isEmpty()) return@mapNotNull null
                val header = if (line.isNotBlank()) "- ${a.date} ${a.sport} « ${a.title} » : $line" else "- ${a.date} ${a.sport} « ${a.title} »"
                header + hrLine + lap + swim
            }.joinToString("\n").ifBlank { null }
        }
        // Muscu des 4 semaines (exercices, séries par groupe, 1RM estimé) ; au check-in (modèle léger), version courte :
        // dernière séance et cible de la prochaine, de quoi trancher la muscu du jour. Rien au débrief d'une course ou d'un vélo.
        val strengthText = if (mode == AgentMode.DEBRIEF) null else runCatchingCancellable {
            // Tout l'historique : la cible donnée au coach est celle de l'écran « Mes records ».
            val sessions = db.strength().all()
            val known = StrengthBaseline.load(db, s, today)
            val digest = if (mode == AgentMode.CHECKIN) StrengthDigest.brief(sessions, today, known) else StrengthDigest.describe(sessions, today, known)
            // Cible de la semaine (priorité et séances réglées par l'athlète, sinon défaut de l'app), même sans muscu récente.
            val week = db.frames().active()?.let { f -> db.frames().weeks(f.id).firstOrNull { it.weekStart == PlanRules.monday(today).toString() } }
            listOfNotNull(StrengthTarget.line(StrengthTarget.preference(s.strengthPriority, s.strengthSessions), week), digest).joinToString("\n")
        }.getOrNull()
        val statusText = wellbeing?.status?.let { AthleteStatus.describe(it, today) }
        // Toujours jointe (une ligne quand tout est frais) : son absence se confondrait avec « pas de donnée ».
        val freshnessText = wellbeing?.freshness?.takeIf { it.isNotEmpty() }?.let { MuscleFreshness.describe(it, today) }
        val habitsText = wellbeing?.habits?.let { HabitInsights.describe(it) }
        // Bilan de fin de bloc : discussion rattachée à la course qui clôt le bloc ; sinon bilan du mois.
        val monthlyText = if (mode != AgentMode.MONTHLY) null else runCatchingCancellable {
            blockFacts(conversation.id) ?: history?.let { (metrics, activities, debriefs) ->
                val period = MonthlyReview.periodFor(java.time.Instant.ofEpochMilli(conversation.createdAt).atZone(clock().zone).toLocalDate())
                val strength = db.strength().since(period.previous().from.toString())
                MonthlyReview.facts(
                    period,
                    MonthlyReview.totals(period, activities, metrics, debriefs, strength),
                    MonthlyReview.totals(period.previous(), activities, metrics, debriefs, strength),
                )
            }
        }.getOrNull()
        val complianceText = if (mode != AgentMode.WEEKLY || corosTools == null) null else runCatchingCancellable {
            weekCompliance(corosTools, today, history?.second.orEmpty())
        }.getOrNull()

        // Consignes fixes en message système (début de requête identique d'un appel à l'autre, mis en cache par le
        // fournisseur) ; contexte du moment joint au dernier message de l'athlète.
        val contextText = Prompts.context(
            now = clock(),
            // Course objectif périmée du profil : la prochaine course A fait foi.
            profile = RaceLabels.effectiveProfile(db.profile().get(), races, today),
            memories = db.memories().all(),
            weeklies = db.weeklySummaries().recent(2),
            wellness = db.wellness().recent(7),
            debriefs = db.debriefs().recentWithRpe(7),
            weather = runCatchingCancellable { weather() }.getOrNull(),
            races = db.races().between(
                clock().toLocalDate().minusDays(365).toString(),
                clock().toLocalDate().plusDays(180).toString(),
            ),
            // Sections sans usage dans ce mode retirées (voir SnapshotSection.excludedFor).
            snapshot = if (corosTools != null) coros.snapshot()?.let { ContextSnapshot.without(it, SnapshotSection.excludedFor(mode)) } else null,
            corosAvailable = corosTools != null,
            trajectory = trajectory,
            limiter = limiterText,
            taper = taperText,
            predictionCheck = predictionCheck,
            raceHistory = raceHistoryText,
            paces = pacesText,
            frame = frameText,
            agenda = agendaText,
            load = loadText,
            monthly = monthlyText,
            compliance = complianceText,
            focus = conversation.focus,
            status = statusText,
            freshness = freshnessText,
            habits = habitsText,
            sessions = sessionsText,
            strength = strengthText,
            onDemand = onDemand,
            // Prochain backyard à venir (A ou B) : format et repères, absents du reste des consignes.
            raceFormat = races.filter { !it.dismissed && it.priority != RacePriority.C && it.date >= today.toString() && Backyard.isBackyard(it) }
                .minByOrNull { it.date }?.let(Backyard::guidance),
            weekShape = WeekShape.from(s).describe(),
        )
        return Prepared(kinds, toolDefs, deepToolDefs, writeDefs, Prompts.instructions(mode), contextText)
    }

    /** Brief de la semaine qui commence (charpente active), avec le calendrier COROS de cette semaine (un appel). */
    private suspend fun weekBrief(today: LocalDate): String? {
        val start = WeekBrief.targetStart(today)
        val tool = coros.tools()?.firstOrNull { it.name == SnapshotSection.SCHEDULE.tool }
        val offset = java.time.temporal.ChronoUnit.DAYS.between(today, start).toInt()
        val planned = tool?.let {
            runCatchingCancellable { coros.call(it.name, ArgFiller.fill(it.properties, it.required, DateWindow(offset, offset + 6), today)) }
                .getOrNull()?.takeUnless { o -> o.isError }?.text?.let(ScheduleParser::parse)
        }
        val s = settings()
        return WeekBrief.build(db, start, today, planned, shape = WeekShape.from(s))
    }

    /** Chiffres du bloc clos par la course rattachée à cette discussion de bilan ; null pour un bilan du mois. */
    private suspend fun blockFacts(conversationId: Long): String? {
        val races = db.races().all()
        val race = races.firstOrNull { it.blockReviewConversationId == conversationId } ?: return null
        val period = BlockReview.period(race, races) ?: return null
        val from = period.from.toString()
        val to = period.to.toString()
        return BlockReview.facts(
            race,
            period,
            db.metrics().activitiesBetween(from, to),
            db.metrics().between(from, to),
            db.debriefs().since(from),
            db.strength().since(from),
            db.details().between(from, to),
            db.predictions().since(from),
        )
    }

    /**
     * Prévu face à réalisé des 7 derniers jours (bilan hebdo) : calendrier passé et activités relus dans COROS (deux
     * appels), complétés par les activités déjà en base si la relecture échoue. Null sans séance prévue. Gardé 2 h,
     * comme l'instantané : les questions de suivi du bilan ne relisent pas COROS. Une lecture COROS en échec n'est pas
     * gardée : une panne passagère ne masque pas le prévu face au réalisé pendant 2 h, le tour suivant relit.
     */
    private suspend fun weekCompliance(tools: List<ToolSpec>, today: LocalDate, known: List<ActivityLogEntity>): String? {
        complianceCache?.takeIf { it.first == today && System.currentTimeMillis() - it.second < COMPLIANCE_TTL_MS }?.let { return it.third }
        val (text, complete) = readCompliance(tools, today, known)
        if (complete) complianceCache = Triple(today, System.currentTimeMillis(), text)
        return text
    }

    /** Texte du prévu face au réalisé, et vrai si toutes les lectures COROS ont abouti. */
    private suspend fun readCompliance(tools: List<ToolSpec>, today: LocalDate, known: List<ActivityLogEntity>): Pair<String?, Boolean> {
        val window = DateWindow(-(PlanCompliance.DAYS - 1), 0)
        var complete = true
        suspend fun read(name: String): String? {
            val tool = tools.firstOrNull { it.name == name } ?: return null
            val outcome = runCatchingCancellable { coros.call(name, ArgFiller.fill(tool.properties, tool.required, window, today)) }.getOrNull()
            return outcome?.takeUnless { it.isError }?.text.also { if (it == null) complete = false }
        }
        val planned = read(SnapshotSection.SCHEDULE.tool)?.let(ScheduleParser::parse).orEmpty()
        // Rien avant aujourd'hui : semaine sans plan, ou calendrier passé non renvoyé (pas de bilan sur un seul jour).
        if (planned.none { (it.isoDate ?: "") < today.toString() }) return null to complete
        val fresh = read(SnapshotSection.ACTIVITIES.tool)?.let(MetricsParser::activities).orEmpty()
        val report = PlanCompliance.compute(planned, fresh + known, today) ?: return null to complete
        return PlanCompliance.describe(report) to complete
    }

    /**
     * Affûtage de la prochaine course A ou B à 4 semaines au plus : calendrier COROS jusqu'à la veille de la course (un
     * appel), historique en base. Gardé 2 h comme le prévu face au réalisé ; null sans course proche.
     */
    private suspend fun upcomingTaper(tools: List<ToolSpec>, today: LocalDate): String? {
        val race = Taper.target(db.races().all(), today) ?: return null
        taperCache?.takeIf { it.first == today && System.currentTimeMillis() - it.second < COMPLIANCE_TTL_MS }?.let { return it.third }
        val tool = tools.firstOrNull { it.name == SnapshotSection.SCHEDULE.tool } ?: return null
        val days = java.time.temporal.ChronoUnit.DAYS.between(today, LocalDate.parse(race.date)).toInt()
        val outcome = runCatchingCancellable { coros.call(tool.name, ArgFiller.fill(tool.properties, tool.required, DateWindow(0, (days - 1).coerceAtLeast(0)), today)) }.getOrNull()
        val schedule = outcome?.takeUnless { it.isError }?.text ?: return null
        val since = today.minusDays(Taper.HISTORY_DAYS).toString()
        val text = Taper.assess(
            race,
            ScheduleParser.parse(schedule),
            db.metrics().activitiesBetween(since, today.toString()),
            db.details().between(since, today.toString()),
            db.metrics().between(since, today.toString()),
            today,
        )?.let { Taper.describe(it, today) }
        taperCache = Triple(today, System.currentTimeMillis(), text)
        return text
    }

    /**
     * Taille de la requête d'un mode, sans appel à l'IA (Réglages > Avancé > Outils) : consignes, sections du
     * contexte et définitions d'outils, telles qu'elles partiraient au premier appel d'une nouvelle discussion.
     */
    suspend fun measure(mode: AgentMode): ContextSize.Report {
        val p = prepare(ConversationEntity(title = "mesure", kind = mode.kind), mode, settings())
        return ContextSize.report(p.systemPrompt, p.contextText, p.toolDefs, p.kinds, onDemand = p.writeDefs.values.toList())
    }

    /**
     * Consultation du modèle approfondi (Argon) : il reçoit l'historique jusqu'au message de l'athlète, puis un
     * seul message avec le brief et les données réunies par le modèle principal (au lieu de tous ses échanges
     * d'outils), et dispose de [DEEP_MAX_CALLS] appels au plus. Lent : prévenir l'athlète, maintenir l'app en vie.
     */
    private suspend fun consultDeep(
        conversationId: Long,
        brief: String,
        turnStart: Long,
        systemPrompt: String,
        history: (List<MessageEntity>) -> List<JsonObject>,
        toolDefs: List<JsonObject>,
        kinds: Map<String, ToolCatalog.Kind>,
        s: Settings,
        /** Brief écrit par l'app (génération du dimanche) plutôt que par le modèle principal. */
        fromApp: Boolean = false,
    ) {
        db.messages().insert(
            MessageEntity(
                conversationId = conversationId,
                role = Role.EVENT,
                content = "Modèle approfondi (${s.llmPlanModel}) consulté : la réponse peut prendre jusqu'à 30 min. " +
                    "Tu peux quitter l'app, une notification te préviendra.",
            ),
        )
        val gathered = db.messages().list(conversationId)
            .filter { it.id > turnStart && it.role == Role.TOOL && it.toolName != Prompts.CONSULT_DEEP }
        val digestId = db.messages().insert(
            MessageEntity(conversationId = conversationId, role = Role.USER, hidden = true, content = digest(brief, gathered, fromApp)),
        )
        deepActivity(conversationId, true)
        try {
            var calls = 0
            val startedAt = System.currentTimeMillis()
            while (true) {
                // Les échanges d'outils du principal pendant ce tour sont remplacés par le message de synthèse.
                val visible = db.messages().list(conversationId).filter { it.id <= turnStart || it.id >= digestId }
                val forceAnswer = calls >= DEEP_MAX_CALLS - 1
                val response = llm.chat(
                    tier = ModelTier.DEEP,
                    messages = listOf(Msg.system(systemPrompt)) + history(visible),
                    tools = toolDefs,
                    toolChoice = if (forceAnswer) "none" else "auto",
                    reasoningEffort = null,
                )
                calls++
                val content = response.content?.trim()
                db.messages().insert(
                    MessageEntity(
                        conversationId = conversationId,
                        role = Role.ASSISTANT,
                        content = content,
                        toolCallsJson = response.rawToolCalls?.toString(),
                        hidden = content.isNullOrBlank(),
                        model = response.caption(),
                        reasoning = response.reasoning,
                    ),
                )
                db.conversations().touch(conversationId)
                if (response.toolCalls.isEmpty()) {
                    if (content.isNullOrBlank()) {
                        concludeLocally(conversationId, startedAt, response)
                    } else if (response.truncated) {
                        db.messages().insert(MessageEntity(conversationId = conversationId, role = Role.EVENT, content = TRUNCATED_NOTE))
                    }
                    return
                }
                // Outils toujours exécutés, même au dernier appel (le modèle peut ignorer « sans outil ») :
                // ses propositions ne sont pas perdues, elles restent à valider.
                val reads = readTogether(conversationId, response, kinds)
                for (call in response.toolCalls) {
                    db.messages().insert(
                        MessageEntity(
                            conversationId = conversationId,
                            role = Role.TOOL,
                            content = reads[call.id] ?: executeTool(conversationId, call, kinds, truncated = response.truncated),
                            toolCallId = call.id,
                            toolName = call.name,
                            hidden = true,
                        ),
                    )
                }
                if (forceAnswer) {
                    if (content.isNullOrBlank()) concludeLocally(conversationId, startedAt, response)
                    return
                }
            }
        } finally {
            deepActivity(conversationId, false)
        }
    }

    /**
     * Longue discussion : les échanges antérieurs aux derniers tours sont résumés par le modèle léger (fusionnés avec
     * le résumé précédent). Échec du résumé : rien ne change, l'historique complet (fenêtre de secours) est envoyé.
     */
    private suspend fun condense(conversation: ConversationEntity): ConversationEntity {
        val older = ConversationSummary.candidates(db.messages().list(conversation.id), conversation.summaryUpTo) ?: return conversation
        val text = runCatchingCancellable {
            llm.chat(
                tier = ModelTier.LIGHT,
                messages = ConversationSummary.request(conversation.summary, ConversationSummary.transcript(older)),
                tools = emptyList(),
                toolChoice = "none",
                reasoningEffort = null,
            ).content?.trim()
        }.getOrNull()?.takeIf { it.isNotBlank() }?.take(ConversationSummary.MAX_SUMMARY_CHARS) ?: return conversation
        val upTo = older.last().id
        db.conversations().setSummary(conversation.id, text, upTo)
        db.messages().insert(
            MessageEntity(
                conversationId = conversation.id,
                role = Role.EVENT,
                content = "Discussion longue : les ${older.size} messages les plus anciens sont résumés pour le coach (moins de jetons à chaque appel).",
            ),
        )
        return conversation.copy(summary = text, summaryUpTo = upTo)
    }

    /** Pas de texte du modèle approfondi : l'app résume elle-même les propositions créées pendant la consultation. */
    private suspend fun concludeLocally(conversationId: Long, since: Long, response: LlmResponse) {
        // Réponse vide pour une cause connue (filtre de contenu, limite de longueur) : dite avant le résumé de l'app.
        if (response.filtered || response.truncated) {
            endNote(response, null)?.let { db.messages().insert(MessageEntity(conversationId = conversationId, role = Role.EVENT, content = it)) }
        }
        val proposals = db.actions().list(conversationId).filter { it.createdAt >= since }
        val text = if (proposals.isEmpty()) {
            "Le modèle approfondi n'a renvoyé ni réponse ni proposition. Relance ta demande, ou précise-la."
        } else {
            "Le modèle approfondi a préparé ${proposals.size} proposition(s), sans message de synthèse :\n" +
                proposals.joinToString("\n") { "• ${it.title}" } + "\nValide ou refuse les cartes ci-dessous."
        }
        db.messages().insert(MessageEntity(conversationId = conversationId, role = Role.EVENT, content = text))
    }

    /** Brief (du modèle principal ou de l'app) et résultats des outils de ce tour, bornés pour rester un message raisonnable. */
    private fun digest(brief: String, gathered: List<MessageEntity>, fromApp: Boolean): String = buildString {
        appendLine("${Prompts.DIGEST_PREFIX} " + if (fromApp) "Brief de l'app :" else "Brief du modèle principal :")
        appendLine(brief.ifBlank { "(aucun brief : appuie-toi sur l'historique)" })
        if (gathered.isNotEmpty()) {
            appendLine()
            appendLine("Données réunies pendant ce tour :")
            var budget = DIGEST_MAX_CHARS
            gathered.forEach { message ->
                if (budget <= 0) return@forEach
                val text = message.content.orEmpty().take(minOf(DIGEST_TOOL_CHARS, budget))
                budget -= text.length
                appendLine("### ${message.toolName}")
                // Données d'outils dans un message de rôle « user » : neutralisées (bornes du contexte, [Système]).
                appendLine(Prompts.neutralize(text))
            }
        }
    }.trim()

    /** Chargement à la demande des outils d'écriture COROS : la liste et leur rôle, sans leurs schémas. */
    private fun loadWriteTool(summaries: Map<String, String>) = Msg.functionTool(
        Prompts.LOAD_WRITE_TOOLS,
        "Charge les outils d'écriture COROS dont tu as besoin : leurs schémas sont lourds et ne sont pas envoyés d'office. " +
            "Appelle-le juste avant de proposer une écriture ; les outils demandés sont disponibles dès l'appel suivant et le restent " +
            "dans la discussion. Disponibles : " + summaries.entries.joinToString(" ; ") { "${it.key} (${it.value})" } + ".",
        buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("tools") {
                    put("type", "array")
                    put("description", "Outils d'écriture à charger")
                    putJsonObject("items") {
                        put("type", "string")
                        putJsonArray("enum") { summaries.keys.forEach { add(JsonPrimitive(it)) } }
                    }
                }
            }
            putJsonArray("required") { add(JsonPrimitive("tools")) }
        },
    )

    /** Première phrase de la description COROS d'un outil (160 caractères au plus). */
    private fun summary(description: String?, name: String): String =
        description?.lineSequence()?.firstOrNull { it.isNotBlank() }?.substringBefore(". ")?.trim()?.take(160)?.ifBlank { null } ?: name

    /** Outils demandés (tous ceux du mode si la demande est vide ou inconnue), ajoutés à [loaded]. */
    private fun loadWrite(call: LlmToolCall, available: Set<String>, loaded: MutableSet<String>): String {
        val asked = runCatching {
            (json.parseToJsonElement(call.argumentsJson.ifBlank { "{}" }).jsonObject["tools"] as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        }.getOrDefault(emptyList())
        val chosen = asked.filter { it in available }.ifEmpty { available.toList() }
        loaded += chosen
        return "Outils d'écriture chargés : ${chosen.joinToString(", ")}. Appelle maintenant celui qui convient (proposition soumise à validation)."
    }

    private fun consultDeepTool(model: String) = Msg.functionTool(
        Prompts.CONSULT_DEEP,
        "Confie la conception au modèle approfondi ($model) : structure ou création du plan, réorganisation de plusieurs jours " +
            "(vacances, indisponibilités, blessure, reprise), rédaction du briefing de course. " +
            "Lent (jusqu'à 30 min) et coûteux : une seule fois par étape, quand les informations nécessaires sont réunies.",
        buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("brief") {
                    put("type", "string")
                    put(
                        "description",
                        "Ce qu'il faut produire et toutes les informations utiles : objectif, date, niveau, volume, disponibilités, contraintes, données clés, décisions déjà validées par l'athlète.",
                    )
                }
            }
            putJsonArray("required") { add(JsonPrimitive("brief")) }
        },
    )

    /**
     * Lectures COROS demandées dans une même réponse, faites ensemble (au plus [COROS_PARALLEL]) au lieu d'une par une :
     * résultat par numéro d'appel. Les autres outils (app, propositions) restent exécutés dans l'ordre par la boucle.
     */
    private suspend fun readTogether(conversationId: Long, response: LlmResponse, kinds: Map<String, ToolCatalog.Kind>): Map<String, String> {
        val reads = response.toolCalls.filter { kinds[it.name] == ToolCatalog.Kind.READ && it.name !in localTools.names }.distinctBy { it.id }
        if (reads.size < 2) return emptyMap()
        return reads.map { it.id }.zip(reads.mapInParallel { executeTool(conversationId, it, kinds, truncated = response.truncated) }).toMap()
    }

    private suspend fun executeTool(
        conversationId: Long,
        call: LlmToolCall,
        kinds: Map<String, ToolCatalog.Kind>,
        /** Réponse coupée par la limite de longueur : des arguments illisibles sont alors incomplets, pas mal formés. */
        truncated: Boolean = false,
        /** Outil d'écriture dont le schéma a été envoyé au modèle (toujours vrai pour le modèle approfondi). */
        writable: (String) -> Boolean = { true },
    ): String {
        val cut = "Erreur : réponse coupée par la limite de longueur, arguments de ${call.name} incomplets. " +
            "Refais l'appel avec des arguments plus courts, un seul appel d'outil à la fois."
        // Réponse coupée avant le moindre argument : l'outil n'est pas exécuté avec des arguments vides.
        if (truncated && call.argumentsJson.isBlank()) return cut
        val args = runCatchingCancellable { json.parseToJsonElement(call.argumentsJson.ifBlank { "{}" }).jsonObject }
            .getOrElse { return if (truncated) cut else "Erreur : arguments JSON invalides (${it.message})." }
        return try {
            when {
                // Profil, charpente, note supprimée, course modifiée : rien n'est écrit ici, une carte à valider est créée (comme une écriture COROS).
                call.name in LocalTools.NEEDS_APPROVAL && call.name in localTools.names -> proposeLocal(conversationId, call, localTools.pin(call.name, args, turnMemories[conversationId]))
                call.name in localTools.names -> localTools.execute(call.name, args, turnMemories[conversationId]).also { result ->
                    // Écritures locales (profil, mémoire, courses) : visibles dans la discussion.
                    localTools.audit(call.name, args, result)?.let {
                        db.messages().insert(MessageEntity(conversationId = conversationId, role = Role.EVENT, content = it))
                    }
                }
                kinds[call.name] == ToolCatalog.Kind.READ -> {
                    val outcome = coros.call(call.name, ArgumentRepair.repair(args))
                    (if (outcome.isError) "Erreur COROS : " else "") + JsonCompactor.compact(outcome.text, 12_000)
                }
                kinds[call.name] == ToolCatalog.Kind.WRITE && !writable(call.name) ->
                    "Erreur : schéma de ${call.name} non chargé. Appelle d'abord ${Prompts.LOAD_WRITE_TOOLS} avec cet outil, puis propose l'écriture à l'appel suivant."
                kinds[call.name] == ToolCatalog.Kind.WRITE -> propose(conversationId, call, args)
                else -> "Erreur : outil inconnu ou non autorisé « ${call.name} »."
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Erreur lors de l'appel ${call.name} : ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private suspend fun propose(conversationId: Long, call: LlmToolCall, args: JsonObject): String {
        val proposal: JsonObject? = when (val raw = args[Prompts.PROPOSAL_FIELD]) {
            is JsonObject -> raw
            is JsonPrimitive -> raw.contentOrNull?.let { runCatchingCancellable { json.parseToJsonElement(it).jsonObject }.getOrNull() }
            else -> null
        }
        fun field(key: String): String? = proposal?.get(key)?.let(::textOf)?.takeIf { it.isNotBlank() }

        val corosArgs = ArgumentRepair.repair(JsonObject(args - Prompts.PROPOSAL_FIELD))
        // Séance remplacée (jamais modifiée) : l'athlète la supprime ; elle ne compte plus dans la semaine.
        val replacesLabel = field("remplace")?.takeUnless { it.trim() == "—" || it.trim() == "-" }
        val replacesId = replacesLabel?.let { REPLACED_ID.find(it)?.groupValues?.get(1) }
        // Correcteur : une règle bloquante renvoie la proposition à l'IA sans carte ; les autres s'affichent sur la carte.
        val guard = turnGuards.getOrPut(conversationId) { PlanGuard(db, coros, clock().toLocalDate()) }
        // Correcteur en erreur : la carte le dit, au lieu de passer pour vérifiée.
        val violations = runCatchingCancellable { guard.review(conversationId, call.name, corosArgs, replacesId) }.getOrElse {
            listOf(PlanRules.Violation(PlanRules.Level.SOFT, "Correcteur de l'app en erreur (${it.message?.take(120)}) : séance non vérifiée, relis-la avant de valider."))
        }
        val blocking = violations.filter { it.level == PlanRules.Level.HARD }
        if (blocking.isNotEmpty()) {
            return buildJsonObject {
                put("status", "rejected_by_rules")
                putJsonArray("violations") { blocking.forEach { add(JsonPrimitive(it.text)) } }
                put(
                    "message",
                    "Proposition NON présentée à l'athlète : elle enfreint les règles d'entraînement de l'app. Corrige-la " +
                        "(date, durée, distance ou intensité) et propose-la à nouveau, ou explique à l'athlète pourquoi.",
                )
            }.toString()
        }
        val warnings = violations.map { it.text }
        val id = db.actions().insert(
            PendingActionEntity(
                conversationId = conversationId,
                toolCallId = call.id,
                toolName = call.name,
                argumentsJson = corosArgs.toString(),
                title = field("titre") ?: call.name,
                before = field("avant"),
                after = field("apres"),
                reason = field("raison"),
                warnings = warnings.joinToString("\n").ifEmpty { null },
                batchId = turnBatches[conversationId],
                replacesIdInPlan = replacesId,
                replacesLabel = replacesLabel,
            ),
        )
        return buildJsonObject {
            put("status", "pending_user_approval")
            put("action_id", id)
            put("message", "Proposition présentée à l'athlète sous forme de carte à valider. Elle n'est PAS encore appliquée dans COROS.")
            if (warnings.isNotEmpty()) {
                putJsonArray("warnings") { warnings.forEach { add(JsonPrimitive(it)) } }
                put("warnings_note", "Points de vigilance affichés sur la carte : signale-les à l'athlète.")
            }
        }.toString()
    }

    /**
     * Outil local à valider ([LocalTools.NEEDS_APPROVAL]) : aucune écriture, une carte « avant / après » calculée par
     * l'app attend le tap de l'athlète ([applyLocal] l'applique alors). Carte à part, jamais dans un lot COROS.
     */
    private suspend fun proposeLocal(conversationId: Long, call: LlmToolCall, args: JsonObject): String {
        val card = when (val preview = localTools.preview(call.name, args)) {
            is LocalTools.Preview.None -> return preview.text
            is LocalTools.Preview.Card -> preview
        }
        val arguments = args.toString()
        // Même demande déjà en attente dans la discussion : pas de seconde carte. Une carte dont le calcul a changé depuis
        // ne pourrait plus être appliquée : elle est retirée au profit de la nouvelle.
        val (same, outdated) = db.actions().pending(conversationId).filter { it.toolName == call.name && it.argumentsJson == arguments }
            .partition { it.before == card.before && it.after == card.after }
        outdated.forEach { db.actions().claimReject(it.id) }
        val id = same.firstOrNull()?.id
            ?: db.actions().insert(
                PendingActionEntity(
                    conversationId = conversationId,
                    toolCallId = call.id,
                    toolName = call.name,
                    argumentsJson = arguments,
                    title = card.title,
                    before = card.before,
                    after = card.after,
                ),
            )
        return buildJsonObject {
            put("status", "pending_user_approval")
            put("action_id", id)
            put(
                "message",
                "Proposition présentée à l'athlète sous forme de carte à valider (avant / après). Rien n'est modifié tant qu'il " +
                    "n'a pas validé : ne la présente pas comme faite, et n'enchaîne pas sur une étape qui en dépend.",
            )
            if (card.detail.isNotBlank()) put("apercu", card.detail)
        }.toString()
    }

    /**
     * Applique un outil local validé par l'athlète. Vrai si l'écriture a eu lieu, avec le texte du résultat. [before] et
     * [after] sont ceux de la carte : s'ils ne sont plus vrais (profil modifié entre-temps, charpente recalculée un autre
     * jour), rien n'est appliqué à l'aveugle.
     */
    suspend fun applyLocal(name: String, args: JsonObject, before: String?, after: String?): Pair<Boolean, String> {
        when (val now = localTools.preview(name, args)) {
            // Déjà dans l'état demandé : rien à écrire, la carte est honorée.
            is LocalTools.Preview.None -> return localTools.alreadyDone(name, now.text) to now.text
            is LocalTools.Preview.Card -> if (now.before != before || now.after != after) {
                return false to "La situation a changé depuis cette proposition : rien n'a été appliqué. Redemande-la au coach."
            }
        }
        val result = localTools.execute(name, args)
        return localTools.applied(name, result) to result
    }

    /**
     * Séance validée longtemps après sa proposition : rejouée dans le correcteur sur le calendrier du moment. Renvoie ce
     * qui empêche l'envoi, ou null. Une date passée bloque toujours, quel que soit l'âge de la carte.
     */
    suspend fun staleReason(action: PendingActionEntity): String? {
        if (!PlanRules.dated(action.toolName)) return null
        val args = runCatchingCancellable { json.parseToJsonElement(action.argumentsJson).jsonObject }.getOrNull() ?: return null
        val now = clock()
        val today = now.toLocalDate()
        val date = PlanRules.parse(action.toolName, args, null)?.date ?: return null
        if (date.isBefore(today)) return "La date de cette séance est passée ($date)."
        if (now.toInstant().toEpochMilli() - action.createdAt < RECHECK_AFTER_MS) return null
        val guard = PlanGuard(db, coros, today)
        val violations = runCatchingCancellable { guard.review(action.conversationId, action.toolName, args, action.replacesIdInPlan, self = action.id) }.getOrNull()
        // Pas d'envoi sur une vérification qui n'a pas eu lieu : l'écriture passerait par le même COROS en panne.
        if (violations == null || !guard.scheduleRead) return "Calendrier COROS illisible pour le moment : cette proposition ancienne n'a pas pu être revérifiée."
        return violations.filter { it.level == PlanRules.Level.HARD }.joinToString(" ") { it.text }.ifEmpty { null }
    }

    private companion object {
        /** Âge d'une proposition au-delà duquel le calendrier et les séances faites ont pu changer. */
        const val RECHECK_AFTER_MS = 6 * 60 * 60_000L

        /** idInPlan de la séance remplacée, dans le champ `remplace` du résumé. */
        val REPLACED_ID = Regex("""idInPlan\D{0,3}(\d+)""", RegexOption.IGNORE_CASE)

        /** Modes lancés par l'app sur des données COROS : sans COROS, ils attendent au lieu d'appeler l'IA. */
        val NEEDS_COROS = setOf(AgentMode.CHECKIN, AgentMode.DEBRIEF, AgentMode.WEEKLY, AgentMode.MONTHLY, AgentMode.RACE)

        /** Appels du modèle approfondi par consultation ; au dernier, il est invité à conclure sans outil. */
        const val DEEP_MAX_CALLS = 5
        const val DIGEST_MAX_CHARS = 24_000
        const val COMPLIANCE_TTL_MS = 2 * 60 * 60_000L
        const val DIGEST_TOOL_CHARS = 6_000

        /** Sous une réponse coupée par la limite de longueur du modèle. */
        const val TRUNCATED_NOTE = "Réponse coupée : le modèle a atteint sa limite de longueur. Demande-lui la suite."
    }

    /** Fin de tour sans réponse complète : ce que l'athlète doit savoir (réponse vide et sa cause, ou réponse coupée). */
    private fun endNote(response: LlmResponse, content: String?): String? = when {
        !content.isNullOrBlank() -> TRUNCATED_NOTE.takeIf { response.truncated }
        response.filtered -> "Réponse retenue par le filtre de contenu du fournisseur. Reformule ta demande."
        response.truncated -> "Le modèle a atteint sa limite de longueur avant de répondre. Relance ta demande, ou découpe-la."
        else -> "Le modèle n'a renvoyé aucune réponse."
    }

    private fun textOf(element: JsonElement): String = when (element) {
        is JsonPrimitive -> element.contentOrNull.orEmpty()
        else -> element.toString()
    }

    private fun withProposal(params: JsonObject): JsonObject {
        val properties = (params["properties"] as? JsonObject).orEmpty()
        val required = (params["required"] as? JsonArray).orEmpty()
        val proposal = buildJsonObject {
            put("type", "object")
            put("description", "Résumé lisible de la modification, affiché à l'athlète pour validation (non envoyé à COROS).")
            putJsonObject("properties") {
                putJsonObject("titre") { put("type", "string"); put("description", "Titre court, ex. « Mardi : fractionné → footing 40 min »") }
                putJsonObject("avant") { put("type", "string"); put("description", "Séance ou plan actuel (« — » si création)") }
                putJsonObject("apres") { put("type", "string"); put("description", "Nouvelle séance/plan : structure, durées, allures ou FC") }
                putJsonObject("raison") { put("type", "string"); put("description", "Justification basée sur les données et le ressenti, avec le risque principal (de la modification ou du statu quo)") }
                putJsonObject("remplace") { put("type", "string"); put("description", "Séance du calendrier COROS que celle-ci remplace (jour, titre, idInPlan), que l'athlète supprimera à la main ; vide sinon") }
            }
            putJsonArray("required") {
                add(JsonPrimitive("titre"))
                add(JsonPrimitive("apres"))
                add(JsonPrimitive("raison"))
            }
        }
        return JsonObject(
            params + mapOf(
                "properties" to JsonObject(properties + (Prompts.PROPOSAL_FIELD to proposal)),
                "required" to JsonArray(required + JsonPrimitive(Prompts.PROPOSAL_FIELD)),
            ),
        )
    }
}
