package com.timot.coroscoach.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Lien de bilan de bloc d'une discussion supprimée par l'athlète : le bilan est fait, il n'est pas refait. */
const val BLOCK_REVIEW_DELETED = -1L

@Dao
interface ConversationDao {
    @Query("SELECT * FROM conversations ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE id = :id")
    fun observe(id: Long): Flow<ConversationEntity?>

    @Query("SELECT * FROM conversations ORDER BY id")
    suspend fun all(): List<ConversationEntity>

    @Query("SELECT * FROM conversations WHERE id = :id")
    suspend fun get(id: Long): ConversationEntity?

    @Insert
    suspend fun insert(conversation: ConversationEntity): Long

    @Query("UPDATE conversations SET updatedAt = :ts WHERE id = :id")
    suspend fun touch(id: Long, ts: Long = System.currentTimeMillis())

    @Query("UPDATE conversations SET summary = :summary, summaryUpTo = :upTo WHERE id = :id")
    suspend fun setSummary(id: Long, summary: String, upTo: Long)

    @Query("UPDATE conversations SET title = :title WHERE id = :id")
    suspend fun rename(id: Long, title: String)

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun deleteRow(id: Long)

    @Query("DELETE FROM messages WHERE conversationId = :id")
    suspend fun deleteMessages(id: Long)

    @Query("DELETE FROM pending_actions WHERE conversationId = :id")
    suspend fun deleteActions(id: Long)

    /** Check-in et débriefs de séance non touchés depuis [before], sauf le débrief d'une course (rétention). */
    @Query(
        "SELECT id FROM conversations WHERE kind IN ('checkin', 'debrief') AND updatedAt < :before " +
            "AND id NOT IN (SELECT d.conversationId FROM activity_debriefs d JOIN races r ON r.debriefLabelId = d.labelId " +
            "WHERE d.conversationId IS NOT NULL)",
    )
    suspend fun purgeable(before: Long): List<Long>

    @Query("UPDATE daily_checks SET conversationId = NULL WHERE conversationId = :id")
    suspend fun unlinkCheck(id: Long)

    @Query("UPDATE activity_debriefs SET conversationId = NULL WHERE conversationId = :id")
    suspend fun unlinkDebrief(id: Long)

    @Query("UPDATE races SET briefConversationId = NULL WHERE briefConversationId = :id")
    suspend fun unlinkBrief(id: Long)

    /** Bilan de bloc dont l'athlète supprime la discussion : marqué fait ([BLOCK_REVIEW_DELETED]), jamais refait. */
    @Query("UPDATE races SET blockReviewConversationId = -1 WHERE blockReviewConversationId = :id")
    suspend fun markBlockReviewDeleted(id: Long)

    /** Brief de la semaine dont l'athlète supprime la discussion : lien effacé, la semaine reste envoyée. */
    @Query("UPDATE frame_weeks SET briefConversationId = NULL WHERE briefConversationId = :id")
    suspend fun unlinkWeekBrief(id: Long)

    /** Bilan hebdo dont l'athlète supprime la discussion : marqué fait ([BLOCK_REVIEW_DELETED]), jamais refait. */
    @Query("UPDATE frame_weeks SET reviewConversationId = -1 WHERE reviewConversationId = :id")
    suspend fun markWeekReviewDeleted(id: Long)

    /**
     * Supprime la discussion, ses messages et ses propositions, et délie dans la même transaction ce qui la désigne
     * (check-in, débrief, briefing et bilan de bloc d'une course, brief et bilan d'une semaine de la charpente) : aucun
     * lien vers une discussion absente.
     */
    @Transaction
    suspend fun delete(id: Long) {
        unlinkCheck(id)
        unlinkDebrief(id)
        unlinkBrief(id)
        markBlockReviewDeleted(id)
        unlinkWeekBrief(id)
        markWeekReviewDeleted(id)
        deleteMessages(id)
        deleteActions(id)
        deleteRow(id)
    }
}

/** Aperçu d'une discussion : début de la dernière réponse du coach. */
data class ReplyPreview(val conversationId: Long, val content: String)

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY id")
    fun observe(conversationId: Long): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY id")
    suspend fun list(conversationId: Long): List<MessageEntity>

    // Tests d'existence et derniers messages : sans charger la discussion entière (résultats d'outils compris).

    @Query("SELECT EXISTS(SELECT 1 FROM messages WHERE conversationId = :conversationId)")
    suspend fun exists(conversationId: Long): Boolean

    /** Vrai si l'athlète a écrit dans la discussion (message visible, pas un déclencheur caché). */
    @Query("SELECT EXISTS(SELECT 1 FROM messages WHERE conversationId = :conversationId AND role = 'user' AND hidden = 0)")
    suspend fun hasVisibleUser(conversationId: Long): Boolean

    /** Vrai si la discussion montre un échange (message visible de l'athlète ou du coach). */
    @Query("SELECT EXISTS(SELECT 1 FROM messages WHERE conversationId = :conversationId AND hidden = 0 AND role IN ('user', 'assistant'))")
    suspend fun hasVisibleExchange(conversationId: Long): Boolean

    /** Dernière réponse visible du coach dont le texte n'est pas vide. */
    @Query(
        "SELECT content FROM messages WHERE conversationId = :conversationId AND role = 'assistant' AND hidden = 0 " +
            "AND trim(content, ' ' || char(9) || char(10) || char(13)) != '' ORDER BY id DESC LIMIT 1",
    )
    suspend fun lastVisibleReply(conversationId: Long): String?

    /** Dernier évènement commençant par [prefix] ou [legacy] (échec affiché, ancien format compris). */
    @Query(
        "SELECT content FROM messages WHERE conversationId = :conversationId AND role = 'event' " +
            "AND (substr(content, 1, length(:prefix)) = :prefix OR substr(content, 1, length(:legacy)) = :legacy) ORDER BY id DESC LIMIT 1",
    )
    suspend fun lastEvent(conversationId: Long, prefix: String, legacy: String): String?

    /**
     * Début ([chars] caractères) de la dernière réponse du coach (texte non vide) des discussions demandées : aperçu
     * des 3 discussions de l'accueil.
     */
    @Query(
        "SELECT conversationId, substr(content, 1, :chars) AS content FROM messages WHERE id IN (SELECT MAX(id) FROM messages " +
            "WHERE role = 'assistant' AND content != '' AND conversationId IN (:conversationIds) GROUP BY conversationId)",
    )
    fun observeLastReplies(conversationIds: List<Long>, chars: Int): Flow<List<ReplyPreview>>

    /** Même aperçu pour toutes les discussions, sans liste d'identifiants (SQLite en limite le nombre jusqu'à Android 11). */
    @Query(
        "SELECT conversationId, substr(content, 1, :chars) AS content FROM messages WHERE id IN (SELECT MAX(id) FROM messages " +
            "WHERE role = 'assistant' AND content != '' GROUP BY conversationId)",
    )
    fun observeAllLastReplies(chars: Int): Flow<List<ReplyPreview>>

    @Insert
    suspend fun insert(message: MessageEntity): Long

    /** Résultats d'outils anciens raccourcis (gain de place ; le LLM ne les reçoit déjà plus qu'abrégés). */
    /** Jetons réels des dernières réponses (légende « … jetons en entrée »), avec le type de discussion. */
    @Query("SELECT c.kind || ' · ' || m.model FROM messages m JOIN conversations c ON c.id = m.conversationId WHERE m.role = 'assistant' AND m.model LIKE '%jetons en entrée%' ORDER BY m.id DESC LIMIT :limit")
    suspend fun recentCaptions(limit: Int): List<String>

    /** Taille des résultats d'outils par outil depuis [since] (mesure des requêtes, Outils). */
    @Query("SELECT toolName, COUNT(*) AS count, AVG(LENGTH(content)) AS avgChars, MAX(LENGTH(content)) AS maxChars FROM messages WHERE role = 'tool' AND createdAt >= :since GROUP BY toolName ORDER BY COUNT(*) * AVG(LENGTH(content)) DESC")
    suspend fun toolResultSizes(since: Long): List<ToolResultSize>

    @Query("UPDATE messages SET content = substr(content, 1, 1500) || '…[ancien résultat raccourci]' WHERE role = 'tool' AND createdAt < :before AND length(content) > 1600")
    suspend fun shrinkToolResults(before: Long): Int

    /** Raisonnement ancien : jamais renvoyé au modèle, inutile en base (rétention). */
    @Query("UPDATE messages SET reasoning = NULL WHERE createdAt < :before AND reasoning IS NOT NULL")
    suspend fun dropReasoningBefore(before: Long): Int

    /** Export : tous les messages en une requête (au lieu d'une par discussion). */
    @Query("SELECT * FROM messages ORDER BY conversationId, id")
    suspend fun all(): List<MessageEntity>
}

@Dao
interface ActionDao {
    @Query("SELECT * FROM pending_actions WHERE conversationId = :conversationId ORDER BY id")
    fun observe(conversationId: Long): Flow<List<PendingActionEntity>>

    @Query("SELECT * FROM pending_actions WHERE id = :id")
    suspend fun get(id: Long): PendingActionEntity?

    @Query("SELECT * FROM pending_actions WHERE conversationId = :conversationId ORDER BY id")
    suspend fun list(conversationId: Long): List<PendingActionEntity>

    @Query("SELECT * FROM pending_actions WHERE conversationId = :conversationId AND status = 'pending' ORDER BY id")
    suspend fun pending(conversationId: Long): List<PendingActionEntity>

    /** Échanges de jours proposés depuis Plan, les plus récents d'abord. */
    @Query("SELECT * FROM pending_actions WHERE toolCallId LIKE 'swap-%' ORDER BY id DESC")
    suspend fun swaps(): List<PendingActionEntity>

    /** Export : toutes les propositions en une requête. */
    @Query("SELECT * FROM pending_actions ORDER BY conversationId, id")
    suspend fun all(): List<PendingActionEntity>

    /** Séances écrites dans COROS (les plus récentes d'abord), pour retrouver leur raison. */
    @Query("SELECT * FROM pending_actions WHERE status = 'executed' AND toolName IN ('createScheduledWorkout', 'scheduleWorkout', 'updateScheduledWorkout') ORDER BY id DESC LIMIT 300")
    suspend fun executedWrites(): List<PendingActionEntity>

    /** Prend la main sur une proposition à exécuter : 1 si c'est fait, 0 si un autre tap l'a déjà prise. */
    @Query("UPDATE pending_actions SET status = 'executing', updatedAt = :now WHERE id = :id AND status IN ('pending', 'failed')")
    suspend fun claim(id: Long, now: Long = System.currentTimeMillis()): Int

    /** Refus atomique : 1 si la proposition était encore à valider. */
    @Query("UPDATE pending_actions SET status = 'rejected', updatedAt = :now WHERE id = :id AND status = 'pending'")
    suspend fun claimReject(id: Long, now: Long = System.currentTimeMillis()): Int

    /** Issue inconnue tranchée par l'athlète : 1 si la proposition était encore en issue inconnue. */
    @Query("UPDATE pending_actions SET status = :status, updatedAt = :now WHERE id = :id AND status = 'unknown'")
    suspend fun resolveUnknown(id: Long, status: String, now: Long = System.currentTimeMillis()): Int

    /** Envois pris en main avant [before] et jamais terminés (processus tué pendant l'envoi). */
    @Query("SELECT * FROM pending_actions WHERE status = 'executing' AND updatedAt < :before ORDER BY id")
    suspend fun executingBefore(before: Long): List<PendingActionEntity>

    /** Envoi interrompu passé en issue inconnue : 1 si c'est fait. */
    @Query("UPDATE pending_actions SET status = 'unknown', updatedAt = :now WHERE id = :id AND status = 'executing'")
    suspend fun markUnknown(id: Long, now: Long = System.currentTimeMillis()): Int

    @Insert
    suspend fun insert(action: PendingActionEntity): Long

    @Update
    suspend fun update(action: PendingActionEntity)
}

@Dao
interface ProfileDao {
    @Query("SELECT * FROM athlete_profile WHERE id = 1")
    fun observe(): Flow<AthleteProfileEntity?>

    @Query("SELECT * FROM athlete_profile WHERE id = 1")
    suspend fun get(): AthleteProfileEntity?

    @Upsert
    suspend fun upsert(profile: AthleteProfileEntity)
}

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memories ORDER BY id DESC")
    fun observeAll(): Flow<List<MemoryEntity>>

    @Query("SELECT * FROM memories ORDER BY id DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<MemoryEntity>

    @Query("SELECT * FROM memories ORDER BY id")
    suspend fun all(): List<MemoryEntity>

    @Insert
    suspend fun insert(memory: MemoryEntity): Long

    @Query("DELETE FROM memories WHERE id = :id")
    suspend fun delete(id: Long): Int
}

@Dao
interface WeeklySummaryDao {
    @Query("SELECT * FROM weekly_summaries ORDER BY weekStart DESC, id DESC")
    fun observeAll(): Flow<List<WeeklySummaryEntity>>

    @Query("SELECT * FROM weekly_summaries ORDER BY weekStart DESC, id DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<WeeklySummaryEntity>

    @Query("SELECT * FROM weekly_summaries ORDER BY weekStart, id")
    suspend fun all(): List<WeeklySummaryEntity>

    @Insert
    suspend fun insert(summary: WeeklySummaryEntity): Long
}

@Dao
interface SnapshotDao {
    @Query("SELECT * FROM snapshot_cache WHERE id = 1")
    suspend fun get(): SnapshotEntity?

    @Upsert
    suspend fun upsert(snapshot: SnapshotEntity)
}

@Dao
interface WellnessDao {
    @Query("SELECT * FROM wellness WHERE date = :date")
    suspend fun get(date: String): WellnessEntity?

    @Query("SELECT * FROM wellness WHERE date = :date")
    fun observe(date: String): Flow<WellnessEntity?>

    @Query("SELECT * FROM wellness ORDER BY date DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<WellnessEntity>

    @Query("SELECT * FROM wellness ORDER BY date")
    suspend fun all(): List<WellnessEntity>

    @Query("SELECT * FROM wellness WHERE date >= :from ORDER BY date")
    suspend fun since(from: String): List<WellnessEntity>

    @Query("SELECT * FROM wellness ORDER BY date DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<WellnessEntity>>

    @Upsert
    suspend fun upsert(entry: WellnessEntity)

    /** Ressenti seul (notification de check-in) : 0 si le journal du jour n'existe pas encore. */
    @Query("UPDATE wellness SET feeling = :feeling, updatedAt = :now WHERE date = :date")
    suspend fun setFeeling(date: String, feeling: String, now: Long): Int
}

@Dao
interface ActivityDetailDao {
    @Query("SELECT * FROM activity_details WHERE labelId = :labelId")
    suspend fun get(labelId: String): ActivityDetailEntity?

    @Query("SELECT * FROM activity_details WHERE date >= :from AND date <= :to ORDER BY date")
    suspend fun between(from: String, to: String): List<ActivityDetailEntity>

    @Query("SELECT * FROM activity_details WHERE date >= :from ORDER BY date")
    fun observeSince(from: String): Flow<List<ActivityDetailEntity>>

    @Query("SELECT * FROM activity_details ORDER BY date")
    suspend fun all(): List<ActivityDetailEntity>

    @Query("SELECT labelId FROM activity_details")
    suspend fun ids(): List<String>

    /** Date de la plus ancienne fiche avec sa charge COROS : jusqu'où remontent les moyennes. */
    @Query("SELECT MIN(date) FROM activity_details WHERE corosLoad IS NOT NULL")
    suspend fun firstDate(): String?

    @Upsert
    suspend fun upsert(detail: ActivityDetailEntity)

    /** Tours gardés [before] remplacés par [after], sans toucher au reste ; rien si la séance a été relue entre-temps. */
    @Query("UPDATE activity_details SET laps = :after WHERE labelId = :labelId AND laps = :before")
    suspend fun replaceLaps(labelId: String, before: String, after: String): Int
}

@Dao
interface AthleteStatusDao {
    @Query("SELECT * FROM athlete_status WHERE endDate IS NULL ORDER BY id DESC LIMIT 1")
    suspend fun current(): AthleteStatusEntity?

    @Query("SELECT * FROM athlete_status WHERE endDate IS NULL ORDER BY id DESC LIMIT 1")
    fun observeCurrent(): Flow<AthleteStatusEntity?>

    @Query("SELECT * FROM athlete_status ORDER BY id DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<AthleteStatusEntity>

    @Query("SELECT * FROM athlete_status ORDER BY id")
    suspend fun all(): List<AthleteStatusEntity>

    @Insert
    suspend fun insert(status: AthleteStatusEntity): Long

    @Update
    suspend fun update(status: AthleteStatusEntity)

    /** Termine le statut en cours (s'il y en a un) à [date]. */
    @Query("UPDATE athlete_status SET endDate = :date WHERE endDate IS NULL")
    suspend fun endCurrent(date: String)

    /** Statut démarré par erreur puis annulé aussitôt (« Annuler ») : retiré, sans trace dans l'historique. */
    @Query("DELETE FROM athlete_status WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface DailyCheckDao {
    /** Lien vers une discussion supprimée (rétention, suppression) : effacé. */
    @Query("UPDATE daily_checks SET conversationId = NULL WHERE conversationId IS NOT NULL AND conversationId NOT IN (SELECT id FROM conversations)")
    suspend fun unlinkMissingConversations(): Int

    @Query("SELECT * FROM daily_checks WHERE date = :date")
    suspend fun get(date: String): DailyCheckEntity?

    @Query("SELECT * FROM daily_checks WHERE date = :date")
    fun observe(date: String): Flow<DailyCheckEntity?>

    @Upsert
    suspend fun upsert(check: DailyCheckEntity)
}

@Dao
interface SessionLabelDao {
    @Query("SELECT * FROM session_labels WHERE labelId = :labelId")
    suspend fun get(labelId: String): SessionLabelEntity?

    @Query("SELECT * FROM session_labels ORDER BY date")
    suspend fun all(): List<SessionLabelEntity>

    @Upsert
    suspend fun upsert(label: SessionLabelEntity)

    @Upsert
    suspend fun upsert(labels: List<SessionLabelEntity>)

    @Query("DELETE FROM session_labels WHERE labelId = :labelId")
    suspend fun delete(labelId: String)
}

@Dao
interface DebriefDao {
    /** Lien vers une discussion supprimée (rétention, suppression) : effacé. */
    @Query("UPDATE activity_debriefs SET conversationId = NULL WHERE conversationId IS NOT NULL AND conversationId NOT IN (SELECT id FROM conversations)")
    suspend fun unlinkMissingConversations(): Int

    /** Débriefs anciens : RPE, douleur et note gardés, texte brut de COROS effacé (rétention). */
    @Query("UPDATE activity_debriefs SET details = '' WHERE date < :before AND details != ''")
    suspend fun shrinkDetailsBefore(before: String): Int

    /** Mesures relues dans COROS seules : un ressenti ou une analyse enregistrés entre-temps ne sont pas écrasés. */
    @Query("UPDATE activity_debriefs SET stats = :stats, details = :details WHERE labelId = :labelId")
    suspend fun setMeasures(labelId: String, stats: String, details: String)

    @Query("SELECT * FROM activity_debriefs WHERE labelId = :labelId")
    suspend fun get(labelId: String): ActivityDebriefEntity?

    @Query("SELECT * FROM activity_debriefs WHERE labelId = :labelId")
    fun observe(labelId: String): Flow<ActivityDebriefEntity?>

    @Query("SELECT labelId FROM activity_debriefs")
    suspend fun allIds(): List<String>

    @Query("SELECT * FROM activity_debriefs ORDER BY date")
    suspend fun all(): List<ActivityDebriefEntity>

    @Query("SELECT * FROM activity_debriefs WHERE date >= :from ORDER BY date")
    suspend fun since(from: String): List<ActivityDebriefEntity>

    @Query("SELECT * FROM activity_debriefs WHERE date >= :from ORDER BY date")
    fun observeSince(from: String): Flow<List<ActivityDebriefEntity>>

    @Query("SELECT * FROM activity_debriefs WHERE status IN ('awaiting', 'choice') ORDER BY date DESC, createdAt DESC")
    fun observeAwaiting(): Flow<List<ActivityDebriefEntity>>

    @Query("SELECT * FROM activity_debriefs WHERE rpe IS NOT NULL ORDER BY date DESC, createdAt DESC LIMIT :limit")
    suspend fun recentWithRpe(limit: Int): List<ActivityDebriefEntity>

    @Upsert
    suspend fun upsert(debrief: ActivityDebriefEntity)
}

@Dao
interface RaceDao {
    @Query("SELECT * FROM races WHERE id = :id")
    suspend fun get(id: Long): RaceEntity?

    @Query("SELECT * FROM races ORDER BY date")
    fun observeAll(): Flow<List<RaceEntity>>

    @Query("SELECT * FROM races ORDER BY date")
    suspend fun all(): List<RaceEntity>

    @Query("SELECT * FROM races WHERE debriefLabelId = :labelId LIMIT 1")
    fun observeByActivity(labelId: String): Flow<RaceEntity?>

    @Query("SELECT * FROM races WHERE dismissed = 0 AND date >= :from AND date <= :to ORDER BY date")
    suspend fun between(from: String, to: String): List<RaceEntity>

    @Query("SELECT * FROM races WHERE dismissed = 0 AND date >= :from ORDER BY date LIMIT 1")
    fun observeNext(from: String): Flow<RaceEntity?>

    @Query("SELECT * FROM races WHERE dismissed = 0 AND date = :date ORDER BY priority LIMIT 1")
    suspend fun on(date: String): RaceEntity?

    @Insert
    suspend fun insert(race: RaceEntity): Long

    @Update
    suspend fun update(race: RaceEntity)

    /** Chaleur du jour de course seule : n'écrase pas une modification faite pendant l'appel météo. */
    @Query("UPDATE races SET resultHeatPct = :pct WHERE id = :id")
    suspend fun setHeat(id: Long, pct: Double)
}

@Dao
interface MetricsDao {
    @Query("SELECT * FROM daily_metrics WHERE date >= :from ORDER BY date")
    fun observeSince(from: String): Flow<List<DailyMetricEntity>>

    @Query("SELECT * FROM daily_metrics WHERE date >= :from AND date <= :to ORDER BY date")
    suspend fun between(from: String, to: String): List<DailyMetricEntity>

    @Query("SELECT * FROM daily_metrics WHERE date = :date")
    suspend fun get(date: String): DailyMetricEntity?

    @Query("SELECT * FROM daily_metrics ORDER BY date")
    suspend fun allMetrics(): List<DailyMetricEntity>

    /** Toute la table (export) ; ailleurs, lire par période ([activitiesSince], [activitiesBetween]) ou par [activity]. */
    @Query("SELECT * FROM activity_log ORDER BY date")
    suspend fun allActivities(): List<ActivityLogEntity>

    @Upsert
    suspend fun upsert(metric: DailyMetricEntity)

    @Query("SELECT * FROM activity_log WHERE date >= :from ORDER BY date")
    fun observeActivitiesSince(from: String): Flow<List<ActivityLogEntity>>

    @Query("SELECT * FROM activity_log WHERE date >= :from AND date <= :to ORDER BY date")
    suspend fun activitiesBetween(from: String, to: String): List<ActivityLogEntity>

    @Query("SELECT * FROM activity_log WHERE date >= :from ORDER BY date")
    suspend fun activitiesSince(from: String): List<ActivityLogEntity>

    @Query("SELECT * FROM activity_log WHERE labelId = :labelId")
    suspend fun activity(labelId: String): ActivityLogEntity?

    @Query("SELECT COUNT(*) FROM activity_log WHERE date >= :from AND date <= :to")
    suspend fun countActivities(from: String, to: String): Int

    @Upsert
    suspend fun upsertActivities(activities: List<ActivityLogEntity>)
}

@Dao
interface PredictionDao {
    @Query("SELECT * FROM race_predictions WHERE date >= :from ORDER BY date")
    fun observeSince(from: String): Flow<List<RacePredictionEntity>>

    @Query("SELECT * FROM race_predictions WHERE date >= :from ORDER BY date")
    suspend fun since(from: String): List<RacePredictionEntity>

    @Query("SELECT * FROM race_predictions ORDER BY date")
    suspend fun all(): List<RacePredictionEntity>

    /** Prédictions de [from] inclus à [until] exclu. */
    @Query("SELECT * FROM race_predictions WHERE date >= :from AND date < :until ORDER BY date")
    suspend fun between(from: String, until: String): List<RacePredictionEntity>

    /** Toutes les prédictions (une par jour) : celles de la veille des courses passées servent à [PredictionCheck]. */
    @Query("SELECT * FROM race_predictions ORDER BY date")
    fun observeAll(): Flow<List<RacePredictionEntity>>

    @Upsert
    suspend fun upsert(predictions: List<RacePredictionEntity>)
}

@Dao
interface RunningFormDao {
    @Query("SELECT * FROM running_form WHERE date >= :from ORDER BY date")
    fun observeSince(from: String): Flow<List<RunningFormEntity>>

    @Query("SELECT * FROM running_form WHERE date >= :from ORDER BY date")
    suspend fun since(from: String): List<RunningFormEntity>

    @Query("SELECT labelId FROM running_form")
    suspend fun ids(): List<String>

    /** Nouveau calcul ([RunningForm.VERSION]) : les sorties seront relues à la synchro suivante. */
    @Query("DELETE FROM running_form")
    suspend fun clear()

    @Upsert
    suspend fun upsert(form: RunningFormEntity)
}

@Dao
interface AgendaDao {
    @Query("SELECT `key` FROM agenda_conflicts")
    suspend fun keys(): List<String>

    @Upsert
    suspend fun upsert(conflicts: List<AgendaConflictEntity>)

    /** Conflits passés : inutile de les garder. */
    @Query("DELETE FROM agenda_conflicts WHERE date < :before")
    suspend fun purge(before: String)
}

@Dao
interface StrengthDao {
    @Query("SELECT * FROM strength_sessions WHERE date >= :from ORDER BY date")
    suspend fun since(from: String): List<StrengthSessionEntity>

    @Query("SELECT * FROM strength_sessions WHERE date >= :from ORDER BY date")
    fun observeSince(from: String): Flow<List<StrengthSessionEntity>>

    /** Séances calculées par la version [version] du calcul ou une plus récente. */
    @Query("SELECT labelId FROM strength_sessions WHERE parser >= :version")
    suspend fun ids(version: Int): List<String>

    @Query("SELECT * FROM strength_sessions ORDER BY date")
    suspend fun all(): List<StrengthSessionEntity>

    @Query("SELECT * FROM strength_sessions ORDER BY date DESC")
    fun observeAll(): Flow<List<StrengthSessionEntity>>

    @Query("SELECT * FROM strength_sessions WHERE labelId = :labelId")
    suspend fun get(labelId: String): StrengthSessionEntity?

    @Query("SELECT * FROM strength_sessions WHERE date = :date ORDER BY labelId")
    suspend fun on(date: String): List<StrengthSessionEntity>

    @Upsert
    suspend fun upsert(sessions: List<StrengthSessionEntity>)

    /** Séance saisie dans l'app remplacée par la séance COROS du même jour ([com.timot.coroscoach.agent.StrengthSync]). */
    @Query("DELETE FROM strength_sessions WHERE labelId = :labelId")
    suspend fun delete(labelId: String)

    /** Séances enregistrées et séances saisies dans l'app qu'elles reprennent, supprimées dans la même transaction. */
    @Transaction
    suspend fun upsertReplacing(sessions: List<StrengthSessionEntity>, replaced: List<String>) {
        upsert(sessions)
        replaced.forEach { delete(it) }
    }
}

@Dao
interface StrengthProgramDao {
    @Query("SELECT * FROM strength_programs ORDER BY id")
    suspend fun all(): List<StrengthProgramEntity>

    @Query("SELECT * FROM strength_programs ORDER BY id")
    fun observeAll(): Flow<List<StrengthProgramEntity>>

    @Insert
    suspend fun insert(program: StrengthProgramEntity): Long

    @Update
    suspend fun update(program: StrengthProgramEntity)
}

@Dao
interface SwimDao {
    @Query("SELECT * FROM swim_sessions WHERE date >= :from ORDER BY date")
    suspend fun since(from: String): List<SwimSessionEntity>

    @Query("SELECT * FROM swim_sessions WHERE date >= :from ORDER BY date")
    fun observeSince(from: String): Flow<List<SwimSessionEntity>>

    /** Séances calculées par la version [version] du calcul ou une plus récente. */
    @Query("SELECT labelId FROM swim_sessions WHERE parser >= :version")
    suspend fun ids(version: Int): List<String>

    @Upsert
    suspend fun upsert(sessions: List<SwimSessionEntity>)
}

@Dao
interface RunLogDao {
    @Query("SELECT * FROM run_log ORDER BY id DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<RunLogEntity>>

    @Query("SELECT * FROM run_log WHERE task = :task ORDER BY id DESC LIMIT 1")
    fun observeLast(task: String): Flow<RunLogEntity?>

    @Insert
    suspend fun insert(entry: RunLogEntity): Long

    /** Ne garde que les [keep] dernières entrées. */
    @Query("DELETE FROM run_log WHERE id NOT IN (SELECT id FROM run_log ORDER BY id DESC LIMIT :keep)")
    suspend fun prune(keep: Int)
}

/** Taille des résultats d'un outil (requête agrégée, hors schéma). */
data class ToolResultSize(val toolName: String?, val count: Int, val avgChars: Double, val maxChars: Int)

@Dao
interface FrameDao {
    @Insert
    suspend fun insert(frame: PlanFrameEntity): Long

    @Insert
    suspend fun insertWeeks(weeks: List<FrameWeekEntity>)

    @Query("SELECT * FROM plan_frames WHERE status = 'active' ORDER BY id DESC LIMIT 1")
    suspend fun active(): PlanFrameEntity?

    @Query("SELECT * FROM plan_frames WHERE status = 'active' ORDER BY id DESC LIMIT 1")
    fun observeActive(): Flow<PlanFrameEntity?>

    @Query("SELECT * FROM plan_frames WHERE status = 'draft' ORDER BY id DESC LIMIT 1")
    suspend fun draft(): PlanFrameEntity?

    @Query("SELECT * FROM plan_frames WHERE status = 'draft' ORDER BY id DESC LIMIT 1")
    fun observeDraft(): Flow<PlanFrameEntity?>

    @Query("SELECT * FROM plan_frames WHERE sourceRaceId = :raceId LIMIT 1")
    suspend fun fromRace(raceId: Long): PlanFrameEntity?

    @Query("SELECT * FROM plan_frames ORDER BY id")
    suspend fun all(): List<PlanFrameEntity>

    @Query("SELECT * FROM frame_weeks WHERE frameId = :frameId ORDER BY weekStart")
    suspend fun weeks(frameId: Long): List<FrameWeekEntity>

    @Query("SELECT * FROM frame_weeks WHERE frameId = :frameId ORDER BY weekStart")
    fun observeWeeks(frameId: Long): Flow<List<FrameWeekEntity>>

    @Query("SELECT * FROM frame_weeks ORDER BY frameId, weekStart")
    suspend fun allWeeks(): List<FrameWeekEntity>

    @Query("UPDATE plan_frames SET status = :status WHERE id = :id")
    suspend fun setStatus(id: Long, status: String)

    /** Charpente active (et brouillons) archivés : une nouvelle prend la place. */
    @Query("UPDATE plan_frames SET status = 'archived' WHERE status IN ('active', 'draft')")
    suspend fun archiveCurrent()

    @Query("UPDATE plan_frames SET status = 'archived' WHERE status = 'active'")
    suspend fun archiveActive()

    @Query("UPDATE plan_frames SET status = 'archived' WHERE status = 'draft'")
    suspend fun archiveDrafts()

    @Update
    suspend fun updateWeek(week: FrameWeekEntity)

    // Mises à jour ciblées : une copie de la semaine lue avant un appel réseau, ou à chaque frappe, n'écrase pas le reste.

    @Query("UPDATE frame_weeks SET briefSentAt = :at, briefConversationId = :conversationId WHERE frameId = :frameId AND weekStart = :weekStart")
    suspend fun markBriefSent(frameId: Long, weekStart: String, at: Long, conversationId: Long)

    /** Envoi resté sans réponse du coach : la semaine redevient à envoyer, si elle est encore liée à cette discussion. */
    @Query("UPDATE frame_weeks SET briefSentAt = NULL, briefConversationId = NULL WHERE frameId = :frameId AND weekStart = :weekStart AND briefConversationId = :conversationId")
    suspend fun unmarkBriefSent(frameId: Long, weekStart: String, conversationId: Long)

    @Query("UPDATE frame_weeks SET athleteNotes = :notes WHERE frameId = :frameId AND weekStart = :weekStart")
    suspend fun updateNotes(frameId: Long, weekStart: String, notes: String?)

    @Update
    suspend fun updateFrame(frame: PlanFrameEntity)
}

@Dao
interface AiUsageDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun create(row: AiUsageEntity): Long

    @Query(
        "UPDATE ai_usage SET calls = calls + 1, promptTokens = promptTokens + :prompt, cachedTokens = cachedTokens + :cached, " +
            "outputTokens = outputTokens + :output, automaticTokens = automaticTokens + :automatic WHERE day = :day AND model = :model",
    )
    suspend fun increment(day: String, model: String, prompt: Long, cached: Long, output: Long, automatic: Long)

    @Transaction
    suspend fun add(day: String, model: String, prompt: Long, cached: Long, output: Long, automatic: Boolean = false) {
        create(AiUsageEntity(day, model))
        increment(day, model, prompt, cached, output, if (automatic) prompt + output else 0)
    }

    @Query("SELECT COALESCE(SUM(automaticTokens), 0) FROM ai_usage WHERE day = :day")
    suspend fun automaticOn(day: String): Long

    @Query("SELECT * FROM ai_usage WHERE day >= :since ORDER BY day, model")
    fun observeSince(since: String): Flow<List<AiUsageEntity>>
}
