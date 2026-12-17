package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.SnapshotEntity
import com.timot.coroscoach.data.runCatchingCancellable
import com.timot.coroscoach.mcp.CorosMcpClient
import com.timot.coroscoach.mcp.CorosUnavailableException
import io.modelcontextprotocol.kotlin.sdk.types.Tool
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.LocalDateTime
import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Sections de l'instantané COROS. [tool] = nom documenté par COROS ; [fallback] retrouve l'outil
 * si COROS l'a renommé, ou sous son nom d'avant le 17/12/2026 : ce jour-là, COROS a
 * regroupé récupération, charge et forme dans `queryEvoLab`, et la FC de repos dans `queryDailyHealthData`. Ces outils
 * servent plusieurs sections : [arguments] dit laquelle lire.
 */
enum class SnapshotSection(
    val tool: String,
    val label: String,
    val window: DateWindow,
    val maxChars: Int,
    val fallback: (String) -> Boolean,
    /** Arguments propres à [tool] pour cette section. */
    private val fixed: Map<String, String> = emptyMap(),
) {
    /** Valeur du moment : sans dates ni `days`, qui renverraient un historique. */
    RECOVERY(EVO_LAB, "Récupération", DateWindow(0, 0), 1200, { it.contains("recovery", true) }, mapOf("section" to "recovery")),
    LOAD(EVO_LAB, "Charge d'entraînement", DateWindow(-13, 0), 2000, { it.contains("trainingload", true) }, mapOf("section" to "trainingLoad")),
    FITNESS(EVO_LAB, "Forme / aptitudes", DateWindow(-13, 0), 1200, { it.contains("fitnessassessment", true) }, mapOf("section" to "overview")),
    SLEEP("querySleepOverview", "Sommeil (7 j)", DateWindow(-6, 0), 3500, { it.contains("sleep", true) && !it.contains("hrv", true) && !it.contains("stages", true) }),
    HRV("querySleepHrv", "VFC nocturne (7 j)", DateWindow(-6, 0), 2500, { it.contains("hrv", true) }),
    RESTING_HR("queryDailyHealthData", "FC repos (7 j)", DateWindow(-6, 0), 800, { it.contains("restingheart", true) }, mapOf("metrics" to "heartRate")),
    ACTIVITIES("querySportRecords", "Activités (14 j)", DateWindow(-13, 0), 7000, { it.contains("sportrecord", true) }),
    SCHEDULE("queryTrainingSchedule", "Calendrier (14 prochains jours)", DateWindow(0, 14), 5000, { it.contains("trainingschedule", true) }),
    /** Pas, stress moyen, phases et FC du sommeil sur 7 jours, en un appel. */
    DAILY_HEALTH("queryDailyHealthData", "Santé du jour (7 j : pas, stress, FC pendant le sommeil)", DateWindow(-6, 0), 2500, { it.contains("dailyhealth", true) }),
    ;

    /** Arguments de l'appel sur [window] : déduits du schéma de [tool], plus ceux qui choisissent la section. */
    fun arguments(tool: Tool, window: DateWindow, today: LocalDate): JsonObject {
        val filled = ArgFiller.fill(tool.inputSchema.properties, tool.inputSchema.required, window, today = today)
        if (tool.name != this.tool || fixed.isEmpty()) return filled
        val choice = fixed.mapValues { JsonPrimitive(it.value) }
        return when {
            tool.name != EVO_LAB -> JsonObject(filled + choice)
            // La charge ne se lit que par `days`, jusqu'à aujourd'hui ; COROS refuse les dates.
            this == LOAD -> JsonObject(choice + ("days" to JsonPrimitive((1 - window.startOffset).coerceIn(1, LOAD_MAX_DAYS))))
            else -> JsonObject(choice)
        }
    }

    companion object {
        /** Jours de charge lus au plus (durée vérifiée avec COROS le 17/12/2026) ; les semaines d'avant sont déjà en base. */
        private const val LOAD_MAX_DAYS = 14

        /**
         * Sections retirées du contexte selon le mode, faute d'usage : santé du jour (pas, stress) hors check-in et
         * discussion ; activités brutes au débrief (la séance et les 7 derniers jours détaillés sont déjà joints) ; au bilan
         * du mois, activités, calendrier et santé du jour (le « Bilan chiffré » de l'app les remplace).
         */
        fun excludedFor(mode: AgentMode): Set<SnapshotSection> = when (mode) {
            AgentMode.CHAT, AgentMode.CHECKIN -> emptySet()
            AgentMode.DEBRIEF -> setOf(ACTIVITIES, DAILY_HEALTH)
            AgentMode.WEEKLY, AgentMode.PLAN, AgentMode.RACE -> setOf(DAILY_HEALTH)
            AgentMode.MONTHLY -> setOf(ACTIVITIES, SCHEDULE, DAILY_HEALTH)
        }
    }
}

/** Récupération, charge et forme, selon `section` (depuis le 17/12/2026). */
private const val EVO_LAB = "queryEvoLab"

/**
 * Instantané des données COROS joint au contexte du dernier message (sections filtrées selon le mode) : évite au LLM
 * plusieurs allers-retours d'outils pour les informations demandées à chaque fois.
 */
class ContextSnapshot(
    private val mcp: CorosMcpClient,
    private val db: CoachDatabase,
    /** Sections relues de COROS (check-in, analyse IA) : la récup du jour est gardée pour l'accueil. */
    private val onRefresh: (Map<SnapshotSection, String>) -> Unit = {},
    /** Tests : remplace la lecture des sections COROS. */
    private val collector: (suspend () -> Map<SnapshotSection, String>)? = null,
    /** Jour de référence des fenêtres de dates (J-14, J+14…) et de l'en-tête. */
    private val clock: Clock = Clock.systemDefaultZone(),
) {
    private val refreshMutex = Mutex()

    @Volatile
    private var shared: Pair<Long, Map<SnapshotSection, String>>? = null

    /**
     * Incrémenté par [invalidate] (écriture COROS) : une lecture partie avant l'écriture rend ses données à son appelant
     * mais ne les met pas en cache, sinon elles passeraient pour fraîches après l'écriture.
     */
    private val generation = java.util.concurrent.atomic.AtomicLong()

    /** Renvoie l'instantané en cache s'il est récent, sinon le reconstruit. `null` si COROS indisponible. */
    suspend fun get(maxAgeMs: Long = 2 * 60 * 60_000L, force: Boolean = false): String? {
        if (!force) {
            db.snapshots().get()?.let { cached ->
                if (System.currentTimeMillis() - cached.createdAt < maxAgeMs) return cached.text
            }
        }
        return runCatchingCancellable { refresh() }.getOrNull()?.takeIf { sections -> sections.values.any { !unavailable(it) } }?.let { format(it) }
    }

    private fun unavailable(body: String) = isUnavailable(body)

    /**
     * Interroge COROS, met à jour l'instantané en cache et renvoie le texte nettoyé (non tronqué)
     * de chaque section disponible — utilisé aussi par le check-in local, sans LLM.
     */
    suspend fun refresh(): Map<SnapshotSection, String> = refreshMutex.withLock {
        // Demandes simultanées (tour du coach, tâche de fond, Suivi) : un seul lot d'appels COROS, partagé.
        shared?.takeIf { System.currentTimeMillis() - it.first < SHARED_MS }?.let { return@withLock it.second }
        val start = generation.get()
        val sections = collector?.invoke() ?: collect()
        onRefresh(sections)
        if (generation.get() != start) return@withLock sections
        // Instantané surtout en échec (COROS ou réseau en panne) : pas mis en cache, le prochain tour réessaie
        // au lieu de servir « indisponible » pendant 2 h.
        val ok = sections.values.count { !unavailable(it) }
        if (ok > 0 && ok * 2 >= sections.size) db.snapshots().upsert(SnapshotEntity(text = format(sections)))
        shared = System.currentTimeMillis() to sections
        sections
    }

    /** Calendrier de l'écran Plan : date du jour, heure de lecture, réponse brute de COROS. */
    private data class PlanCache(val day: java.time.LocalDate, val at: Long, val text: String)

    /** Tranches de 4 semaines déjà lues (0 : aujourd'hui → J+27, 1 : J+28 → J+55…), et [PAST_PART] : lundi → hier. */
    private val plans = java.util.concurrent.ConcurrentHashMap<Int, PlanCache>()

    private fun cached(part: Int, today: java.time.LocalDate): String? =
        plans[part]?.takeIf { it.day == today && System.currentTimeMillis() - it.at < PLAN_TTL_MS }?.text

    /**
     * Réponse brute de queryTrainingSchedule pour l'écran Plan, tranche [part] de 4 semaines (la suivante seulement sur
     * demande), gardée 3 h en mémoire : changer d'onglet et revenir ne relit pas COROS. [force] : relit COROS.
     * Vidée après une écriture COROS ou par [dropPlan].
     */
    suspend fun planSchedule(force: Boolean = false, part: Int = 0): String {
        val today = LocalDate.now(clock)
        if (!force) cached(part, today)?.let { return it }
        val window = planWindow(part) ?: error("Au-delà de J+$PLAN_MAX_DAY, COROS ne planifie pas")
        val tool = mcp.listTools().firstOrNull { it.name == SnapshotSection.SCHEDULE.tool } ?: error("Outil queryTrainingSchedule indisponible")
        val start = generation.get()
        val outcome = call(tool, window)
        if (outcome.isError) error(outcome.text.take(300))
        if (generation.get() == start) plans[part] = PlanCache(today, System.currentTimeMillis(), outcome.text)
        return outcome.text
    }

    /**
     * Séances prévues des [days] derniers jours (lundi → hier) pour les statuts de l'écran Plan, dans le même cache que
     * [planSchedule] ; null si COROS n'a pas l'outil.
     */
    suspend fun pastSchedule(days: Int): String? {
        val today = LocalDate.now(clock)
        cached(PAST_PART, today)?.let { return it }
        val start = generation.get()
        val text = fetch(SnapshotSection.SCHEDULE, DateWindow(-days, -1)) ?: return null
        if (generation.get() == start) plans[PAST_PART] = PlanCache(today, System.currentTimeMillis(), text)
        return text
    }

    /** Bouton Rafraîchir de l'écran Plan : toutes les tranches seront relues. */
    fun dropPlan() = plans.clear()

    /** Heure de lecture du calendrier à venir affiché (« COROS lu il y a… ») ; null s'il n'a pas encore été lu. */
    fun planReadAt(): Long? = plans[0]?.at

    /**
     * Interroge une seule section (texte nettoyé, non tronqué) ; null si COROS n'a pas cet outil. Erreur de COROS :
     * [CorosUnavailableException], jamais confondue avec une réponse vide (« rien de nouveau »).
     */
    suspend fun fetch(section: SnapshotSection, window: DateWindow = section.window): String? {
        val tools = mcp.listTools()
        val tool = tools.firstOrNull { it.name == section.tool } ?: tools.firstOrNull { section.fallback(it.name) } ?: run {
            mcp.noteMissing(section.tool)
            return null
        }
        val outcome = call(tool, window, section)
        if (outcome.isError) throw CorosUnavailableException(outcome.text.take(200))
        return JsonCompactor.compact(outcome.text, Int.MAX_VALUE)
    }

    /** Forme et charge jour par jour du [from] au [to] inclus ([FitnessHistory]) ; null si COROS n'a pas cet outil. */
    suspend fun fitnessHistory(from: LocalDate, to: LocalDate): String? {
        if (mcp.listTools().none { it.name == EVO_LAB }) return null
        val outcome = mcp.callTool(EVO_LAB, historyArguments(from, to))
        if (outcome.isError) throw CorosUnavailableException(outcome.text.take(200))
        return JsonCompactor.compact(outcome.text, Int.MAX_VALUE)
    }

    /** Appel d'un outil COROS sur une période ([window] en jours depuis aujourd'hui), arguments déduits de son schéma. */
    private suspend fun call(tool: Tool, window: DateWindow, section: SnapshotSection = SnapshotSection.SCHEDULE) =
        mcp.callTool(tool.name, section.arguments(tool, window, LocalDate.now(clock)))

    /** Force la reconstruction au prochain [get] (ex. après une écriture dans COROS). */
    suspend fun invalidate() {
        generation.incrementAndGet()
        plans.clear()
        shared = null
        db.snapshots().get()?.let { db.snapshots().upsert(it.copy(createdAt = 0)) }
    }

    companion object {
        private const val PLAN_TTL_MS = 3 * 60 * 60_000L

        /** Clé du cache des jours passés de la semaine (les tranches à venir sont 0, 1, 2). */
        private const val PAST_PART = -1

        /** Un instantané lu il y a moins de 30 s sert aussi aux demandes qui attendaient. */
        private const val SHARED_MS = 30_000L

        /** Section que COROS n'a pas pu fournir (panne, délai, erreur), suivie de sa cause entre parenthèses. */
        const val UNAVAILABLE = "indisponible"

        /** Arguments de `queryEvoLab` pour l'historique de forme. */
        fun historyArguments(from: LocalDate, to: LocalDate): JsonObject = JsonObject(
            mapOf("section" to "overview", "startDate" to from, "endDate" to to)
                .mapValues { (_, v) -> JsonPrimitive(if (v is LocalDate) v.format(DateTimeFormatter.BASIC_ISO_DATE) else "$v") },
        )

        fun isUnavailable(body: String) = body.startsWith(UNAVAILABLE)

        /**
         * Section trop longue : coupée à la fin d'un enregistrement (ligne ou objet JSON), pas au milieu d'une valeur, avec
         * l'outil qui donne la suite. Un jour coupé au milieu passerait sinon pour un jour vide.
         */
        fun truncate(body: String, max: Int, tool: String): String {
            if (body.length <= max) return body
            val line = body.lastIndexOf('\n', max)
            val record = body.lastIndexOf("},", max).let { if (it >= 0) it + 1 else -1 }
            val end = maxOf(line, record).takeIf { it > max / 2 } ?: max
            return body.take(end).trimEnd(',', ' ') + "\n[… ${body.length - end} caractères coupés : appelle $tool pour la suite]"
        }

        /** Instantané mis en forme ([format]) privé des [sections] : chaque section commence par « ### libellé ». */
        fun without(text: String, sections: Set<SnapshotSection>): String {
            if (sections.isEmpty()) return text
            val starts = SnapshotSection.entries.mapNotNull { s -> text.indexOf("\n\n### ${s.label}\n").takeIf { it >= 0 }?.let { s to it } }
                .sortedBy { it.second }
            var out = text
            starts.asReversed().forEachIndexed { _, (section, start) ->
                if (section !in sections) return@forEachIndexed
                val next = starts.firstOrNull { it.second > start }?.second ?: text.length
                out = out.removeRange(start, next)
            }
            return out
        }

        /** Cause d'une section indisponible (« pas de réponse de COROS en 30 s »…), sinon null. */
        fun causeOf(body: String): String? = body.takeIf(::isUnavailable)?.substringAfter("(", "")?.substringBeforeLast(")")?.takeIf { it.isNotBlank() }

        /** COROS ne planifie pas au-delà de J+90. */
        const val PLAN_MAX_DAY = 89

        /** Jours de la tranche [part] du calendrier (4 semaines), null au-delà de [PLAN_MAX_DAY]. */
        fun planWindow(part: Int): DateWindow? {
            val start = 28 * part
            return if (part < 0 || start > PLAN_MAX_DAY) null else DateWindow(start, minOf(start + 27, PLAN_MAX_DAY))
        }
    }

    private suspend fun collect(): Map<SnapshotSection, String> = coroutineScope {
        val tools = mcp.listTools().associateBy { it.name }
        SnapshotSection.entries.map { section ->
            section to (tools[section.tool] ?: tools.values.firstOrNull { section.fallback(it.name) })
        }.map { (section, tool) ->
            async {
                if (tool == null) {
                    mcp.noteMissing(section.tool)
                    return@async section to "$UNAVAILABLE (COROS n'a plus l'outil ${section.tool})"
                }
                val result = withTimeoutOrNull(30_000) { runCatchingCancellable { call(tool, section.window, section) } }
                val outcome = result?.getOrNull()
                // La cause reste visible : une panne COROS ne passe pas pour une absence de données.
                val body = when {
                    result == null -> "$UNAVAILABLE (pas de réponse de COROS en 30 s)"
                    outcome == null -> "$UNAVAILABLE (${result.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }?.take(160)})"
                    outcome.isError -> "$UNAVAILABLE (${outcome.text.take(160)})"
                    else -> JsonCompactor.compact(outcome.text, Int.MAX_VALUE, JsonCompactor.SNAPSHOT_EXTRA_DROPS)
                }
                section to body
            }
        }.awaitAll().toMap()
    }

    private fun format(sections: Map<SnapshotSection, String>): String {
        val now = LocalDateTime.now(clock).format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy HH:mm", Locale.FRENCH))
        val parts = sections.entries.sortedBy { it.key.ordinal }.map { (section, body) ->
            "### ${section.label}\n${truncate(body, section.maxChars, section.tool)}"
        }
        return "Instantané du $now (peut être incomplet : appelle les outils si besoin).\n\n" + parts.joinToString("\n\n")
    }
}
