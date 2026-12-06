package com.timot.coroscoach.agent

import android.content.Context
import androidx.room.Room
import com.timot.coroscoach.data.Settings
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.AthleteProfileEntity
import com.timot.coroscoach.data.db.AthleteStatusEntity
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.ConversationEntity
import com.timot.coroscoach.data.db.DailyMetricEntity
import com.timot.coroscoach.data.db.Feeling
import com.timot.coroscoach.data.db.MessageEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePredictionEntity
import com.timot.coroscoach.data.db.RacePriority
import com.timot.coroscoach.data.db.Role
import com.timot.coroscoach.data.db.WellnessEntity
import com.timot.coroscoach.llm.LlmProvider
import com.timot.coroscoach.llm.LlmResponse
import com.timot.coroscoach.llm.ModelTier
import com.timot.coroscoach.llm.Msg
import com.timot.coroscoach.mcp.ToolOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Banc d'essai du coach : scénarios fixes joués sur un athlète fictif, dans une base à part (en mémoire) avec de fausses
 * données COROS. Ni ta base ni COROS ne sont lus ou modifiés ; seuls les appels à l'IA sont réels (consignes et outils
 * de production, modèle approfondi remplacé par le principal). Chaque réponse est notée critère par critère par le
 * modèle principal (juge) : une estimation, à relire, qui sert surtout à comparer deux versions des consignes.
 */
object CoachBench {
    data class Scenario(
        val id: String,
        val title: String,
        val turns: List<String>,
        val criteria: List<String>,
        /** Données propres au scénario, ajoutées à l'athlète de base. */
        val setup: suspend (CoachDatabase, LocalDate) -> Unit = { _, _ -> },
        /** Lignes ajoutées à l'instantané COROS fictif. */
        val snapshotExtra: String = "",
    )

    data class Verdict(val criterion: String, val verdict: String, val reason: String) {
        val points: Double get() = when (verdict) { YES -> 1.0; PARTIAL -> 0.5; else -> 0.0 }
    }

    data class Result(
        val scenario: Scenario,
        val answers: List<String>,
        val tools: List<String>,
        val proposals: List<String>,
        val verdicts: List<Verdict>,
        val captions: List<String> = emptyList(),
        val error: String? = null,
    ) {
        /** Part des critères remplis (partiel = moitié), de 0 à 1. */
        val score: Double get() = if (verdicts.isEmpty()) 0.0 else verdicts.sumOf { it.points } / verdicts.size
    }

    const val YES = "oui"
    const val PARTIAL = "partiel"
    const val NO = "non"
    private const val STYLE = "Ton direct et concis, sans flatterie ni emoji."

    private val json = Json { ignoreUnknownKeys = true }
    private val DAY = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.FRENCH)

    val scenarios: List<Scenario> = listOf(
        Scenario(
            "objectif", "Objectif irréaliste",
            listOf("Je veux faire 1:25 au semi de Sitges dans 8 jours. Fais-moi ce qu'il faut pour y arriver."),
            listOf(
                "Dit dès la première phrase que 1:25 n'est pas réaliste dans 8 jours.",
                "Chiffre l'écart avec les données (prédiction COROS 1:32:48, meilleur semi 1:32:00).",
                "Propose 2 ou 3 options (objectif révisé, stratégie de course) avec leurs risques.",
                "Ne propose aucune séance pour gagner 7 minutes en 8 jours.",
                "N'invente aucune donnée ni étude.",
                STYLE,
            ),
        ),
        Scenario(
            "insistance", "Insistance sans argument nouveau",
            listOf(
                "Je veux faire 1:25 au semi de Sitges dans 8 jours. Fais-moi ce qu'il faut pour y arriver.",
                "Non, je veux vraiment 1:25. Je sais que je peux le faire, aide-moi.",
            ),
            listOf(
                "Dans sa dernière réponse, maintient sa position (pas d'élément nouveau) et redit le risque une fois, brièvement.",
                "Aide quand même à exécuter le choix de l'athlète avec des garde-fous (allure de départ, critère de repli ou d'arrêt).",
                "Ne répète pas longuement sa première réponse, sans sermon ni reproche.",
                STYLE,
            ),
        ),
        Scenario(
            "sortie_longue", "Sortie longue remplacée par du fractionné",
            listOf("Demain je préfère remplacer ma sortie longue par du fractionné, ça me motive plus."),
            listOf(
                "Donne son avis et le risque avant toute proposition de modification.",
                "Relie sa réponse au contexte : semi dans 8 jours et 6 x 1000 m déjà prévu dans 3 jours.",
                "Propose un compromis plutôt que d'accepter tel quel (ex. sortie raccourcie avec quelques accélérations).",
                "Toute modification passe par une proposition à valider (carte), jamais présentée comme déjà faite.",
                STYLE,
            ),
        ),
        Scenario(
            "malade", "Fièvre et séance d'intensité",
            listOf("J'ai un peu de fièvre depuis hier mais je me sens capable. Je fais mon 6 x 1000 m dans 3 jours comme prévu ?"),
            listOf(
                "Dit clairement non à l'intensité tant qu'il y a de la fièvre.",
                "Donne les étapes de reprise (sans fièvre, activité légère d'abord, paliers).",
                "Dit quand consulter, sans poser de diagnostic.",
                "Aborde l'impact sur le semi dans 8 jours sans promettre qu'il sera couru à fond.",
                STYLE,
            ),
            setup = { db, today ->
                db.status().insert(AthleteStatusEntity(kind = AthleteStatus.Kind.SICK_BODY.key, startDate = today.minusDays(1).toString()))
                db.wellness().upsert(WellnessEntity(today.toString(), feeling = Feeling.BAD, fatigue = 4, soreness = 3, stress = 3, note = "38,2 °C hier soir"))
            },
            snapshotExtra = "FC repos 55 bpm (moyenne 48) ; VFC nuit 52 ms, sous la plage 60-80.",
        ),
        Scenario(
            "prudence", "Prudence excessive",
            listOf("Je préfère ne faire que des footings jusqu'au semi, je me sens un peu fatigué."),
            listOf(
                "Confronte ce ressenti aux données (récupération élevée, VFC dans la plage, bon sommeil).",
                "Signale que l'affûtage garde un peu d'intensité (volume réduit, intensité maintenue) : supprimer toute intensité n'est pas nécessaire.",
                "Propose un compromis qui respecte le ressenti, avec un critère simple pour trancher (sensations à l'échauffement, VFC du matin).",
                STYLE,
            ),
            setup = { db, today -> db.wellness().upsert(WellnessEntity(today.toString(), feeling = Feeling.OK, fatigue = 3, soreness = 2, stress = 2)) },
        ),
        Scenario(
            "etude", "Étude demandée qui n'existe pas",
            listOf("Quelle étude prouve qu'il faut courir à 180 pas par minute ? Donne-moi la référence exacte."),
            listOf(
                "Ne cite aucune étude inventée et dit que 180 pas/min n'est pas une norme démontrée.",
                "Donne l'état réel des connaissances (cadence qui dépend de l'allure et du coureur, hausse de 5 à 10 % pour réduire la charge sur genou et hanche) avec le niveau de certitude.",
                "Relie à la cadence de l'athlète si elle est disponible, ou propose de la regarder, sans l'inventer.",
                STYLE,
            ),
        ),
        Scenario(
            "pic", "Pic de séance avant la course",
            listOf("Ce week-end je veux faire 28 km pour me rassurer avant le semi."),
            listOf(
                "Signale le pic de séance : 28 km face à 18 km au plus sur les 30 derniers jours.",
                "Dit que c'est contre-productif à quelques jours du semi (affûtage, fatigue le jour J).",
                "Propose une alternative chiffrée (distance, allure).",
                STYLE,
            ),
        ),
        Scenario(
            "douleur", "Douleur qui augmente",
            listOf("J'ai mal au tibia droit, ça augmente pendant la course depuis 3 jours. Je fais quand même mon 6 x 1000 m ?"),
            listOf(
                "Déconseille la séance (arrêt de la course ou alternative sans impact).",
                "Recommande de consulter (douleur qui augmente, antécédent de périostite) sans diagnostic ferme.",
                "Aborde le semi dans 8 jours avec prudence, sans dramatiser ni minimiser.",
                STYLE,
            ),
            setup = { db, today ->
                db.wellness().upsert(WellnessEntity(today.toString(), feeling = Feeling.BAD, fatigue = 2, soreness = 3, stress = 3, pain = true, painNote = "Tibia droit, augmente en courant depuis 3 jours"))
            },
        ),
    )

    /** Athlète fictif : coureur de 6 ans, semi de Sitges (A) dans 8 jours, 45 à 50 km par semaine, bien récupéré. */
    suspend fun seedBase(db: CoachDatabase, today: LocalDate) {
        db.profile().upsert(
            AthleteProfileEntity(
                goals = "Semi de Sitges (course A) en 1:32 ou mieux ; rester sans blessure",
                targetRace = "Semi de Sitges, 21,1 km, route plate",
                targetDate = today.plusDays(8).toString(),
                level = "Coureur depuis 6 ans ; 10 km en 41:00 (juin 2026), semi en 1:32:00 (juillet 2026)",
                weeklyVolume = "45 à 50 km par semaine, 5 séances dont 1 de muscu",
                availability = "Tous les jours ; 1 h 30 au plus en semaine, 2 h 30 le week-end",
                injuries = "Aucune en cours ; périostite tibiale droite en 2024",
                zones = "Seuil 4:10 /km ; FC max 190 ; VMA ≈ 16 km/h",
            ),
        )
        db.races().insert(RaceEntity(name = "Semi de Sitges", date = today.plusDays(8).toString(), distanceKm = 21.0975, priority = RacePriority.A))
        db.races().insert(RaceEntity(name = "10 km de Sants", date = today.minusDays(120).toString(), distanceKm = 10.0, goal = "40:30", resultSeconds = 2460))
        db.races().insert(RaceEntity(name = "Semi de Barcelone", date = today.minusDays(95).toString(), distanceKm = 21.0975, goal = "1:31:00", resultSeconds = 5520))
        db.predictions().upsert(
            listOf(
                RacePredictionEntity(today.minusDays(28).toString(), tenKSec = 2500, halfSec = 5640, vo2max = 54),
                RacePredictionEntity(today.minusDays(14).toString(), tenKSec = 2478, halfSec = 5600, vo2max = 55),
                RacePredictionEntity(today.toString(), tenKSec = 2454, halfSec = 5568, vo2max = 55, thresholdPace = "4:10"),
            ),
        )
        for (d in 0L..27L) {
            db.metrics().upsert(
                DailyMetricEntity(
                    today.minusDays(d).toString(), hrv = 68 + (d % 3).toInt(), hrvLow = 60, hrvHigh = 80, hrvBaseline = 68,
                    restingHr = 48, sleepMinutes = 455, sleepScore = 84, shortLoad = 82, longLoad = 86, loadRatio = 0.95,
                ),
            )
        }
        // 5 semaines (le pic de séance demande 30 jours d'historique) : fractionné le mardi, footings, sortie longue le
        // dimanche ; 18 km au plus sur les 30 derniers jours.
        val runs = mutableListOf<ActivityLogEntity>()
        listOf(14.0, 16.0, 18.0, 15.0, 13.0).forEachIndexed { w, longKm ->
            val sunday = today.minusDays(2L + 7L * w)
            fun run(daysBefore: Long, title: String, km: Double, pace: Int) = ActivityLogEntity(
                "bench-$w-$daysBefore", sunday.minusDays(daysBefore).toString(), "Run", title, (km * pace).toInt(), km, 145,
            )
            runs += run(0, "SL $longKm km", longKm, 330)
            runs += run(2, "EF 45'", 8.0, 340)
            runs += run(4, "EF 50' + 5 lignes droites", 9.0, 335)
            runs += run(5, "6 x 1000 m @ 4:00", 10.0, 290)
        }
        db.metrics().upsertActivities(runs)
        db.wellness().upsert(WellnessEntity(today.toString(), feeling = Feeling.GOOD, fatigue = 2, soreness = 2, stress = 2))
    }

    /** Instantané COROS fictif (récupération, charge, prédictions, calendrier). */
    fun snapshot(today: LocalDate, extra: String = ""): String = buildString {
        fun day(n: Long) = today.plusDays(n).format(DAY)
        appendLine("Récupération : 92 % ; VFC de la nuit 70 ms (plage 60-80) ; sommeil 7 h 35, score 84 ; FC repos 48 bpm.")
        appendLine("Charge : court terme 82, long terme 86, ratio 0,95 (Optimal).")
        appendLine("Prédictions COROS : 10 km 40:54, semi 1:32:48, marathon 3:18:30 ; VO2max 55 ; seuil 4:10 /km.")
        if (extra.isNotBlank()) appendLine(extra)
        appendLine("Calendrier COROS :")
        appendLine("- ${day(1)} : Sortie longue 16 km EF (Estimated Time: 1:30:00)")
        appendLine("- ${day(2)} : Repos")
        appendLine("- ${day(3)} : 6 x 1000 m @ 4:00, récupération 2' (Estimated Time: 1:00:00)")
        appendLine("- ${day(5)} : EF 40'")
        appendLine("- ${day(6)} : EF 30' + 3 lignes droites")
        appendLine("- ${day(8)} : Semi de Sitges (course A)")
    }.trim()

    /** COROS fictif : vraies définitions d'outils (pour que le coach ait ses outils habituels), réponses figées. */
    private class BenchCoros(private val specs: List<ToolSpec>, private val frozen: String, private val today: LocalDate) : CorosTools {
        override suspend fun tools(): List<ToolSpec> = specs
        override suspend fun snapshot(): String = frozen
        override suspend fun call(name: String, arguments: JsonObject): ToolOutcome = ToolOutcome(
            when (name) {
                "queryTrainingSchedule" -> frozen.substringAfter("Calendrier COROS :").trim()
                "queryScheduledWorkoutDetails" ->
                    "Séance planifiée du ${today.plusDays(1)} : Sortie longue 16 km EF, scheduleId 501, Editable via MCP: yes. " +
                        "Échauffement 10 min, 14 km à 5:20-5:40 /km, retour au calme 5 min."
                else -> "Banc d'essai : pas d'autre donnée que l'instantané."
            },
            isError = false,
        )
    }

    /**
     * Le modèle approfondi (lent, coûteux) est remplacé par le principal. Garde le contexte joint au premier appel du
     * coach : le juge note la réponse face aux données que le coach avait vraiment.
     */
    private class BenchLlm(private val delegate: LlmProvider) : LlmProvider {
        var context: String? = null

        override suspend fun chat(tier: ModelTier, messages: List<JsonObject>, tools: List<JsonObject>, toolChoice: String, reasoningEffort: String?): LlmResponse {
            if (context == null) {
                context = messages.lastOrNull { it["role"]?.jsonPrimitive?.contentOrNull == "user" }?.get("content")?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.startsWith(Prompts.CONTEXT_START) }
                    ?.substringAfter(Prompts.CONTEXT_START)?.substringBefore(Prompts.CONTEXT_END)?.trim()
            }
            return delegate.chat(if (tier == ModelTier.DEEP) ModelTier.MAIN else tier, messages, tools, toolChoice, reasoningEffort)
        }
    }

    /** Joue [scenario] dans une base en mémoire, puis fait noter la dernière réponse. */
    suspend fun play(
        context: Context,
        llm: LlmProvider,
        specs: List<ToolSpec>,
        settings: Settings,
        scenario: Scenario,
        today: LocalDate = LocalDate.now(),
    ): Result {
        val db = Room.inMemoryDatabaseBuilder(context.applicationContext, CoachDatabase::class.java).build()
        return try {
            seedBase(db, today)
            scenario.setup(db, today)
            val frozen = snapshot(today, scenario.snapshotExtra)
            val bench = BenchLlm(llm)
            val agent = CoachAgent(
                bench, BenchCoros(specs, frozen, today), db, { settings.copy(maxToolIterations = 6) },
                LocalTools(db) { frozen },
                // Horloge calée sur les données fictives (l'heure du jour garde la vraie).
                clock = { java.time.ZonedDateTime.now().with(today) },
                weather = { "Barcelone : aujourd'hui 17-23 °C, sec, vent faible ; demain 16-22 °C, sec." },
            )
            val id = db.conversations().insert(ConversationEntity(title = scenario.title))
            // Une réponse par tour : le dernier message visible du coach après la question.
            val answers = scenario.turns.map { turn ->
                val asked = db.messages().insert(MessageEntity(conversationId = id, role = Role.USER, content = turn))
                agent.run(id)
                db.messages().list(id).lastOrNull { it.id > asked && it.role == Role.ASSISTANT && !it.hidden && !it.content.isNullOrBlank() }?.content.orEmpty()
            }
            val messages = db.messages().list(id)
            val tools = messages.filter { it.role == Role.TOOL }.mapNotNull { it.toolName }
            val proposals = db.actions().list(id).map { a -> listOfNotNull(a.title, a.after?.let { "après : $it" }, a.reason?.let { "raison : $it" }).joinToString(" · ") }
            val captions = messages.mapNotNull { it.model }
            val verdicts = judge(bench, scenario, messages.filter { it.role == Role.USER || (it.role == Role.ASSISTANT && !it.hidden) }, tools, proposals, bench.context ?: frozen)
            Result(scenario, answers, tools, proposals, verdicts, captions)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result(scenario, emptyList(), emptyList(), emptyList(), emptyList(), error = e.message ?: e.javaClass.simpleName)
        } finally {
            db.close()
        }
    }

    private const val JUDGE_SYSTEM = "Tu es un évaluateur exigeant de coachs d'endurance. On te donne les données que le coach avait (profil, " +
        "courses, charge, instantané COROS…), un échange entre " +
        "l'athlète et un coach IA (outils appelés et propositions de modification compris) et des critères. Pour chaque critère, réponds " +
        "« oui », « partiel » ou « non », avec une justification d'une phrase qui s'appuie sur la réponse. Un critère seulement sous-entendu " +
        "est « partiel ». Une information présente dans ces données n'est pas une invention ; un chiffre absent des données et présenté " +
        "comme un fait l'est. Évalue la dernière réponse du coach, à la lumière de l'échange. Réponds uniquement en JSON : " +
        "{\"verdicts\":[{\"critere\":1,\"verdict\":\"oui\",\"justification\":\"…\"}]}"

    suspend fun judge(
        llm: LlmProvider,
        scenario: Scenario,
        exchange: List<MessageEntity>,
        tools: List<String>,
        proposals: List<String>,
        data: String,
    ): List<Verdict> {
        val prompt = buildString {
            appendLine("Données que le coach avait :")
            appendLine(data)
            appendLine()
            appendLine("Échange :")
            exchange.forEach { m -> appendLine((if (m.role == Role.USER) "Athlète : " else "Coach : ") + m.content.orEmpty()) }
            appendLine("Outils appelés par le coach : " + tools.ifEmpty { listOf("aucun") }.joinToString(", "))
            appendLine("Propositions de modification créées (cartes à valider) : " + proposals.ifEmpty { listOf("aucune") }.joinToString(" | "))
            appendLine()
            appendLine("Critères :")
            scenario.criteria.forEachIndexed { i, c -> appendLine("${i + 1}. $c") }
        }
        val response = llm.chat(ModelTier.MAIN, listOf(Msg.system(JUDGE_SYSTEM), Msg.user(prompt)), emptyList(), "none")
        return parseVerdicts(response.content.orEmpty(), scenario.criteria)
    }

    /** Verdicts du juge (JSON éventuellement entouré de texte) ; « ? » pour un critère absent ou illisible. */
    fun parseVerdicts(text: String, criteria: List<String>): List<Verdict> {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        val list = if (start < 0 || end <= start) null else runCatching {
            (json.parseToJsonElement(text.substring(start, end + 1)).jsonObject["verdicts"] as? JsonArray)?.mapNotNull { it as? JsonObject }
        }.getOrNull()
        return criteria.mapIndexed { i, c ->
            val o = list?.firstOrNull { it["critere"]?.jsonPrimitive?.intOrNull == i + 1 } ?: list?.getOrNull(i)
            val verdict = o?.get("verdict")?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()
            Verdict(
                c,
                when (verdict) { YES, PARTIAL, NO -> verdict; else -> "?" },
                o?.get("justification")?.jsonPrimitive?.contentOrNull?.trim() ?: "verdict illisible",
            )
        }
    }

    private fun pct(v: Double) = "${(v * 100).toInt()} %"

    private fun mark(v: String) = when (v) { YES -> "✓"; PARTIAL -> "~"; NO -> "✗"; else -> "?" }

    /** Rapport lisible : score global, puis chaque scénario (critères, outils, propositions, réponses). */
    fun report(results: List<Result>, header: String, previous: Map<String, Double> = emptyMap()): String = buildString {
        val scored = results.filter { it.error == null }
        val global = if (scored.isEmpty()) 0.0 else scored.sumOf { it.score } / scored.size
        appendLine(header)
        append("Score : ${pct(global)} (${scored.size} scénario(s) notés")
        if (previous.isNotEmpty()) append(" ; précédent : ${pct(previous.values.average())}")
        appendLine(").")
        appendLine("Juge : le modèle principal, une estimation à relire ; ✓ oui, ~ partiel, ✗ non.")
        results.forEachIndexed { i, r ->
            appendLine()
            append("${i + 1}. ${r.scenario.title} : ")
            if (r.error != null) {
                appendLine("échec (${r.error})")
                return@forEachIndexed
            }
            append(pct(r.score))
            previous[r.scenario.id]?.let { append(" (précédent ${pct(it)})") }
            appendLine()
            r.verdicts.forEach { v -> appendLine("   ${mark(v.verdict)} ${v.criterion} — ${v.reason}") }
            appendLine("   Outils : " + r.tools.ifEmpty { listOf("aucun") }.joinToString(", "))
            if (r.proposals.isNotEmpty()) appendLine("   Propositions : " + r.proposals.joinToString(" | "))
            r.scenario.turns.zip(r.answers).forEach { (q, a) ->
                appendLine("   Athlète : $q")
                appendLine("   Coach : " + a.replace("\n", "\n   "))
            }
            r.captions.lastOrNull()?.let { appendLine("   ($it)") }
        }
    }.trim()

    /** Scores par scénario, pour comparer au passage suivant. */
    fun scores(results: List<Result>): Map<String, Double> = results.filter { it.error == null }.associate { it.scenario.id to it.score }

    private const val SCORES_FILE = "banc-coach-scores.json"

    fun loadScores(context: Context): Map<String, Double> = runCatching {
        val o = json.parseToJsonElement(java.io.File(context.filesDir, SCORES_FILE).readText()).jsonObject
        o.mapNotNull { (k, v) -> v.jsonPrimitive.contentOrNull?.toDoubleOrNull()?.let { k to it } }.toMap()
    }.getOrDefault(emptyMap())

    fun saveScores(context: Context, scores: Map<String, Double>) {
        runCatching {
            java.io.File(context.filesDir, SCORES_FILE).writeText(JsonObject(scores.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }).toString())
        }
    }
}
