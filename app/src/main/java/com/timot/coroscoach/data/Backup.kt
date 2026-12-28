package com.timot.coroscoach.data

import androidx.room.withTransaction
import com.timot.coroscoach.data.db.BLOCK_REVIEW_DELETED
import com.timot.coroscoach.data.db.ActionStatus
import com.timot.coroscoach.agent.MetricsParser
import com.timot.coroscoach.agent.RaceDuplicates
import com.timot.coroscoach.agent.StrengthPrograms
import com.timot.coroscoach.agent.freeTitle
import com.timot.coroscoach.data.db.ActivityDebriefEntity
import com.timot.coroscoach.data.db.ActivityLogEntity
import com.timot.coroscoach.data.db.AthleteProfileEntity
import com.timot.coroscoach.data.db.AthleteStatusEntity
import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.ConversationEntity
import com.timot.coroscoach.data.db.DailyMetricEntity
import com.timot.coroscoach.data.db.FrameStatus
import com.timot.coroscoach.data.db.FrameWeekEntity
import com.timot.coroscoach.data.db.MemoryEntity
import com.timot.coroscoach.data.db.MessageEntity
import com.timot.coroscoach.data.db.PendingActionEntity
import com.timot.coroscoach.data.db.PlanFrameEntity
import com.timot.coroscoach.data.db.RaceEntity
import com.timot.coroscoach.data.db.RacePredictionEntity
import com.timot.coroscoach.data.db.SessionLabelEntity
import com.timot.coroscoach.data.db.StrengthProgramEntity
import com.timot.coroscoach.data.db.StrengthSessionEntity
import com.timot.coroscoach.data.db.WeeklySummaryEntity
import com.timot.coroscoach.data.db.WellnessEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.LocalDateTime

@Serializable
data class ConversationBackup(
    val conversation: ConversationEntity,
    val messages: List<MessageEntity>,
    val actions: List<PendingActionEntity>,
)

/** Charpente et ses semaines. */
@Serializable
data class FrameBackup(val frame: PlanFrameEntity, val weeks: List<FrameWeekEntity>)

/**
 * Sauvegarde JSON des données de l'app. Ne contient JAMAIS de secret
 * (clés API, tokens COROS : stockés à part, chiffrés) — après une réinstallation, il suffit de se reconnecter.
 */
@Serializable
data class BackupFile(
    val app: String = APP,
    val format: Int = FORMAT,
    val exportedAt: String,
    val settings: Settings? = null,
    val profile: AthleteProfileEntity? = null,
    val memories: List<MemoryEntity> = emptyList(),
    val weeklySummaries: List<WeeklySummaryEntity> = emptyList(),
    val wellness: List<WellnessEntity> = emptyList(),
    val debriefs: List<ActivityDebriefEntity> = emptyList(),
    val races: List<RaceEntity> = emptyList(),
    val dailyMetrics: List<DailyMetricEntity> = emptyList(),
    val activities: List<ActivityLogEntity> = emptyList(),
    val strengthSessions: List<StrengthSessionEntity> = emptyList(),
    val predictions: List<RacePredictionEntity> = emptyList(),
    val conversations: List<ConversationBackup> = emptyList(),
    /** Statuts déclarés (malade, voyage, reprise). */
    val statuses: List<AthleteStatusEntity> = emptyList(),
    /** Types de séance déclarés au coach. */
    val sessionLabels: List<SessionLabelEntity> = emptyList(),
    /** Charpentes des préparations (calculées par l'app). */
    val frames: List<FrameBackup> = emptyList(),
    /** Séances types de muscu. */
    val strengthPrograms: List<StrengthProgramEntity> = emptyList(),
) {
    companion object {
        const val APP = "coros-coach"
        const val FORMAT = 1
    }
}

data class ImportReport(
    val profile: Boolean,
    val memories: Int,
    val weeklySummaries: Int,
    val wellness: Int,
    val debriefs: Int,
    val races: Int,
    val dailyMetrics: Int,
    val activities: Int,
    val conversations: Int,
    val settings: Boolean,
) {
    fun describe(): String = listOfNotNull(
        "profil".takeIf { profile },
        "$memories note(s) de mémoire",
        "$weeklySummaries bilan(s)",
        "$wellness jour(s) de journal",
        "$debriefs débrief(s)",
        "$races course(s)",
        "$dailyMetrics jour(s) de métriques",
        "$activities activité(s)",
        "$conversations discussion(s)",
        "réglages".takeIf { settings },
    ).joinToString(", ")
}

class BackupManager(
    private val db: CoachDatabase,
    private val settings: SettingsRepository,
) {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }

    companion object {
        /** Bien au-dessus d'un export complet ; un fichier plus gros n'est pas une sauvegarde et épuiserait la mémoire. */
        const val MAX_BYTES = 64 * 1024 * 1024

        fun read(input: java.io.InputStream, max: Int = MAX_BYTES): String {
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(out.size() + n <= max) { "fichier trop volumineux (plus de ${max / (1024 * 1024)} Mo)" }
                out.write(buffer, 0, n)
            }
            return out.toByteArray().toString(Charsets.UTF_8)
        }
    }

    /** Une seule transaction de lecture : une tâche qui écrit pendant l'export ne rend pas l'instantané incohérent. */
    suspend fun export(includeConversations: Boolean, now: LocalDateTime = LocalDateTime.now()): String {
        val backup = db.withTransaction { snapshot(includeConversations, now) }
        return json.encodeToString(BackupFile.serializer(), backup)
    }

    private suspend fun snapshot(includeConversations: Boolean, now: LocalDateTime): BackupFile {
        val messages = if (includeConversations) db.messages().all().groupBy { it.conversationId } else emptyMap()
        val actions = if (includeConversations) db.actions().all().groupBy { it.conversationId } else emptyMap()
        return BackupFile(
            exportedAt = now.toString(),
            settings = settings.current(),
            profile = db.profile().get(),
            memories = db.memories().all(),
            weeklySummaries = db.weeklySummaries().all(),
            wellness = db.wellness().all(),
            debriefs = db.debriefs().all(),
            races = db.races().all(),
            dailyMetrics = db.metrics().allMetrics(),
            activities = db.metrics().allActivities(),
            strengthSessions = db.strength().all(),
            predictions = db.predictions().all(),
            statuses = db.status().all(),
            sessionLabels = db.sessionLabels().all(),
            strengthPrograms = db.programs().all(),
            frames = db.frames().allWeeks().groupBy { it.frameId }.let { weeks -> db.frames().all().map { FrameBackup(it, weeks[it.id].orEmpty()) } },
            conversations = if (includeConversations) {
                db.conversations().all().map { c -> ConversationBackup(c, messages[c.id].orEmpty(), actions[c.id].orEmpty()) }
            } else {
                emptyList()
            },
        )
    }

    /**
     * Fusionne une sauvegarde dans les données actuelles, sans doublon : le profil et les réglages sont remplacés,
     * le reste est ajouté ou mis à jour (les discussions importées deviennent de nouvelles discussions).
     * Tout ou rien : un fichier abîmé au milieu n'importe rien. Les propositions en attente sont archivées (jamais
     * réexécutables) ; les adresses des fournisseurs IA et la région COROS restent celles de cet appareil.
     */
    suspend fun import(text: String, applySettings: Boolean = true): ImportReport {
        val backup = json.decodeFromString(BackupFile.serializer(), text)
        require(backup.app == BackupFile.APP) { "Ce fichier n'est pas une sauvegarde de Cap ou KINÉTIQ." }
        require(backup.format >= 1) { "Sauvegarde illisible (format ${backup.format})." }
        require(backup.format <= BackupFile.FORMAT) { "Sauvegarde d'une version plus récente de l'app (format ${backup.format})." }

        val report = db.withTransaction { importData(backup) }

        val settingsApplied = applySettings && backup.settings != null
        if (settingsApplied) {
            // Un fichier reçu ne peut pas rediriger la clé IA vers un autre serveur, réactiver le Token Plan ni changer
            // la région COROS (ce qui couperait la session). Il ne vaut pas non plus accord d'envoi des données.
            settings.update { current ->
                backup.settings!!.copy(
                    llmBaseUrl = current.llmBaseUrl,
                    fallbackBaseUrl = current.fallbackBaseUrl,
                    allowTokenPlan = current.allowTokenPlan,
                    corosRegion = current.corosRegion,
                    aiConsent = current.aiConsent,
                    autoAi = current.autoAi,
                ).bounded(current)
            }
        }
        return report.copy(settings = settingsApplied)
    }

    private suspend fun importData(backup: BackupFile): ImportReport {
        backup.profile?.let { db.profile().upsert(it) }

        val knownMemories = db.memories().all().map { it.text }.toSet()
        val newMemories = backup.memories.filter { it.text !in knownMemories }
        newMemories.forEach { db.memories().insert(it.copy(id = 0)) }

        val knownWeeks = db.weeklySummaries().all().map { it.weekStart to it.summary }.toSet()
        val newWeeks = backup.weeklySummaries.filter { (it.weekStart to it.summary) !in knownWeeks }
        newWeeks.forEach { db.weeklySummaries().insert(it.copy(id = 0)) }

        backup.wellness.forEach { db.wellness().upsert(it) }

        // Discussions d'abord : une discussion déjà présente (même titre, même date de création) n'est pas dupliquée, et
        // les liens des débriefs et des courses suivent les discussions sur leurs numéros dans cette base.
        val known = db.conversations().all().associateBy { it.createdAt to it.title }
        val ids = mutableMapOf<Long, Long>()
        val newConversations = backup.conversations.filter { c ->
            known[c.conversation.createdAt to c.conversation.title]?.let { ids[c.conversation.id] = it.id } == null
        }
        newConversations.forEach { c ->
            val newId = db.conversations().insert(c.conversation.copy(id = 0))
            ids[c.conversation.id] = newId
            c.messages.forEach { db.messages().insert(it.copy(id = 0, conversationId = newId)) }
            c.actions.forEach { db.actions().insert(archived(it).copy(id = 0, conversationId = newId)) }
        }
        // Discussion absente du fichier : lien de cette base gardé s'il existe (sauvegarde sans discussions), sinon
        // effacé (l'ancien numéro désignerait une autre discussion de cette base).
        backup.debriefs.forEach { d ->
            val linked = d.conversationId?.let(ids::get) ?: db.debriefs().get(d.labelId)?.conversationId
            db.debriefs().upsert(d.copy(conversationId = linked))
        }

        val existingRaces = db.races().all()
        val knownRaces = existingRaces.map { it.date to it.name }.toSet()
        // Même course sous un autre nom ou à un jour près (historique Strava, séance du calendrier COROS) : celle de cette
        // base est complétée, pas ajoutée une seconde fois. Courses ignorées en dernier : le doublon écarté d'une
        // sauvegarde ne prend pas la place de la course gardée.
        val activeRaces = existingRaces.filter { !it.dismissed }.toMutableList()
        var addedRaces = 0
        backup.races.filter { (it.date to it.name) !in knownRaces }.sortedWith(compareBy({ it.dismissed }, { it.id })).forEach { saved ->
            val race = saved.copy(
                id = 0,
                briefConversationId = saved.briefConversationId?.let(ids::get),
                blockReviewConversationId = saved.blockReviewConversationId?.let { if (it == BLOCK_REVIEW_DELETED) it else ids[it] },
            )
            val twin = if (race.dismissed) -1 else activeRaces.indexOfFirst { RaceDuplicates.same(it, race) }
            if (twin >= 0) {
                activeRaces[twin] = RaceDuplicates.completed(activeRaces[twin], race).also { db.races().update(it) }
            } else {
                val id = db.races().insert(race)
                addedRaces++
                if (!race.dismissed) activeRaces += race.copy(id = id)
            }
        }

        backup.dailyMetrics.forEach { db.metrics().upsert(MetricsParser.merge(db.metrics().get(it.date), it)) }
        if (backup.activities.isNotEmpty()) db.metrics().upsertActivities(backup.activities)
        if (backup.strengthSessions.isNotEmpty()) db.strength().upsert(backup.strengthSessions)
        if (backup.predictions.isNotEmpty()) db.predictions().upsert(backup.predictions)
        val knownStatuses = db.status().all().map { it.kind to it.startDate }.toSet()
        backup.statuses.filter { (it.kind to it.startDate) !in knownStatuses }.forEach { db.status().insert(it.copy(id = 0)) }
        if (backup.sessionLabels.isNotEmpty()) db.sessionLabels().upsert(backup.sessionLabels)
        importFrames(backup.frames, ids)
        importPrograms(backup.strengthPrograms)

        return ImportReport(
            profile = backup.profile != null,
            memories = newMemories.size,
            weeklySummaries = newWeeks.size,
            wellness = backup.wellness.size,
            debriefs = backup.debriefs.size,
            races = addedRaces,
            dailyMetrics = backup.dailyMetrics.size,
            activities = backup.activities.size,
            conversations = newConversations.size,
            settings = false,
        )
    }

    /**
     * Séances types : la version la plus récente gagne quand elles ont la même date de création (jours suivis réunis), les
     * autres sont ajoutées, sous un nom qui les distingue.
     */
    private suspend fun importPrograms(programs: List<StrengthProgramEntity>) {
        val known = db.programs().all()
        val titles = known.filter { !it.archived }.mapTo(mutableListOf()) { it.title }
        programs.forEach { p ->
            val mine = known.firstOrNull { it.createdAt == p.createdAt }
            if (mine != null) {
                val last = if (p.updatedAt > mine.updatedAt) p.copy(id = mine.id) else mine
                db.programs().update(last.copy(days = StrengthPrograms.joinDays(mine.days, p.days)))
            } else {
                val title = if (p.archived) p.title else freeTitle(p.title, titles).also { titles += it }
                db.programs().insert(p.copy(id = 0, title = title))
            }
        }
    }

    /**
     * Charpentes absentes (même date de création) ajoutées : une active ne le reste que s'il n'y en a pas déjà une, les
     * autres sont archivées ; la course visée est retrouvée dans cette base par son nom et sa date. Brief et bilan de
     * chaque semaine suivent leurs discussions ([ids] : numéro du fichier → numéro dans cette base) ; discussion absente
     * du fichier : brief délié (la semaine reste envoyée), bilan marqué fait ([BLOCK_REVIEW_DELETED]).
     */
    private suspend fun importFrames(frames: List<FrameBackup>, ids: Map<Long, Long>) {
        val known = db.frames().all().map { it.createdAt }.toSet()
        var hasActive = db.frames().active() != null
        val races = db.races().all()
        frames.filter { it.frame.createdAt !in known }.forEach { b ->
            val active = b.frame.status == FrameStatus.ACTIVE && !hasActive
            if (active) hasActive = true
            val raceId = races.firstOrNull { it.name == b.frame.raceName && it.date == b.frame.raceDate }?.id
            val id = db.frames().insert(
                b.frame.copy(id = 0, status = if (active) FrameStatus.ACTIVE else FrameStatus.ARCHIVED, raceId = raceId, sourceRaceId = null),
            )
            db.frames().insertWeeks(
                b.weeks.map { w ->
                    w.copy(
                        frameId = id,
                        briefConversationId = w.briefConversationId?.let(ids::get),
                        reviewConversationId = w.reviewConversationId?.let { if (it == BLOCK_REVIEW_DELETED) it else ids[it] ?: BLOCK_REVIEW_DELETED },
                    )
                },
            )
        }
    }

    /** Une proposition non exécutée d'une sauvegarde reste lisible mais ne peut plus partir vers COROS. */
    private fun archived(action: PendingActionEntity): PendingActionEntity =
        if (action.status == ActionStatus.EXECUTED || action.status == ActionStatus.REJECTED) action
        else action.copy(status = ActionStatus.REJECTED)
}
