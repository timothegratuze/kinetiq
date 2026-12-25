package com.timot.coroscoach.data.db

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.DeleteColumn
import androidx.room.migration.AutoMigrationSpec
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ConversationEntity::class,
        MessageEntity::class,
        PendingActionEntity::class,
        AthleteProfileEntity::class,
        MemoryEntity::class,
        WeeklySummaryEntity::class,
        SnapshotEntity::class,
        WellnessEntity::class,
        DailyCheckEntity::class,
        ActivityDebriefEntity::class,
        RaceEntity::class,
        DailyMetricEntity::class,
        ActivityLogEntity::class,
        RunLogEntity::class,
        StrengthSessionEntity::class,
        RacePredictionEntity::class,
        AgendaConflictEntity::class,
        AthleteStatusEntity::class,
        ActivityDetailEntity::class,
        RunningFormEntity::class,
        SessionLabelEntity::class,
        PlanFrameEntity::class,
        FrameWeekEntity::class,
        SwimSessionEntity::class,
        AiUsageEntity::class,
        StrengthProgramEntity::class,
    ],
    version = 37,
    exportSchema = true,
    autoMigrations = [
        AutoMigration(from = 1, to = 2),
        AutoMigration(from = 2, to = 3),
        AutoMigration(from = 3, to = 4),
        AutoMigration(from = 4, to = 5),
        AutoMigration(from = 5, to = 6),
        AutoMigration(from = 6, to = 7),
        AutoMigration(from = 7, to = 8),
        AutoMigration(from = 8, to = 9),
        AutoMigration(from = 9, to = 10),
        AutoMigration(from = 10, to = 11),
        AutoMigration(from = 11, to = 12),
        AutoMigration(from = 12, to = 13),
        AutoMigration(from = 13, to = 14),
        AutoMigration(from = 14, to = 15),
        // Statut de l'athlète (nouvelle table) et habitudes du journal (colonnes à valeur par défaut) : rien d'existant ne change.
        AutoMigration(from = 15, to = 16),
        // Détail COROS des séances (nouvelle table) et santé du jour (colonnes facultatives) : rien d'existant ne change.
        AutoMigration(from = 16, to = 17),
        // Dynamiques de course par sortie (nouvelle table) : rien d'existant ne change.
        AutoMigration(from = 17, to = 18),
        // Tours gardés par séance et bilan de bloc d'une course (colonnes facultatives) : rien d'existant ne change.
        AutoMigration(from = 18, to = 19),
        // Type de séance déclaré au coach (nouvelle table) : rien d'existant ne change.
        AutoMigration(from = 19, to = 20),
        AutoMigration(from = 20, to = 21),
        // Index sur la date du journal des activités : rien d'existant ne change.
        AutoMigration(from = 21, to = 22),
        // Index des débriefs (date, statut) ; heure de signalement d'un conflit agenda, jamais lue, retirée.
        AutoMigration(from = 22, to = 23, spec = CoachDatabase.Migration22To23::class),
        // Points de vigilance du correcteur sur les propositions d'écriture.
        AutoMigration(from = 23, to = 24),
        // Propositions groupées par tour du coach.
        AutoMigration(from = 24, to = 25),
        // Charpente des préparations (calculée par l'app) et ses semaines.
        AutoMigration(from = 25, to = 26),
        // Ajustements des semaines de la charpente déclarés par Argon.
        AutoMigration(from = 26, to = 27),
        // Brief du dimanche relu par l'athlète (type de semaine, jours, agenda, notes) et son envoi à Argon.
        AutoMigration(from = 27, to = 28),
        // Séance remplacée (jamais modifiée) par une proposition, à supprimer à la main.
        AutoMigration(from = 28, to = 29),
        // Recalage des allures d'après les séances clés, gardé dans la charpente.
        AutoMigration(from = 29, to = 30),
        // Bilan hebdo rattaché au brief de la semaine qu'il prépare.
        AutoMigration(from = 30, to = 31),
        // Chaleur le jour d'une course passée (allures de référence et prédictions corrigées).
        AutoMigration(from = 31, to = 32),
        // Séances de piscine résumées (nouvelle table) : rien d'existant ne change.
        AutoMigration(from = 32, to = 33),
        // Horodatage de départ COROS (colonne facultative sur activity_log) : rien d'existant ne change.
        AutoMigration(from = 33, to = 34),
        // Consommation d'IA par jour et par modèle (nouvelle table) : rien d'existant ne change.
        AutoMigration(from = 34, to = 35),
        // Adaptation de la charpente au volume réalisé.
        AutoMigration(from = 35, to = 36),
        // Séances types de muscu (nouvelle table) : rien d'existant ne change.
        AutoMigration(from = 36, to = 37),
    ],
)
abstract class CoachDatabase : RoomDatabase() {
    @DeleteColumn(tableName = "agenda_conflicts", columnName = "notifiedAt")
    class Migration22To23 : AutoMigrationSpec

    abstract fun conversations(): ConversationDao
    abstract fun messages(): MessageDao
    abstract fun actions(): ActionDao
    abstract fun profile(): ProfileDao
    abstract fun memories(): MemoryDao
    abstract fun weeklySummaries(): WeeklySummaryDao
    abstract fun snapshots(): SnapshotDao
    abstract fun wellness(): WellnessDao
    abstract fun dailyChecks(): DailyCheckDao
    abstract fun debriefs(): DebriefDao
    abstract fun races(): RaceDao
    abstract fun metrics(): MetricsDao
    abstract fun runLog(): RunLogDao
    abstract fun strength(): StrengthDao
    abstract fun predictions(): PredictionDao
    abstract fun agenda(): AgendaDao
    abstract fun status(): AthleteStatusDao
    abstract fun details(): ActivityDetailDao
    abstract fun runningForm(): RunningFormDao
    abstract fun sessionLabels(): SessionLabelDao
    abstract fun frames(): FrameDao
    abstract fun swim(): SwimDao
    abstract fun aiUsage(): AiUsageDao
    abstract fun programs(): StrengthProgramDao

    companion object {
        fun build(context: Context): CoachDatabase =
            Room.databaseBuilder(context, CoachDatabase::class.java, "coach.db").build()
    }
}
