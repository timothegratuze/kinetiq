package com.timot.coroscoach.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

object ConversationKind {
    const val CHAT = "chat"
    const val CHECKIN = "checkin"
    const val WEEKLY = "weekly"
    const val PLAN = "plan"
    const val DEBRIEF = "debrief"
    const val RACE = "race"
    const val MONTHLY = "monthly"
}

@Serializable
@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val kind: String = ConversationKind.CHAT,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    /** Résumé des anciens échanges, envoyé au LLM à la place des messages jusqu'à [summaryUpTo] inclus. */
    val summary: String? = null,
    @ColumnInfo(defaultValue = "0") val summaryUpTo: Long = 0,
    /** Question posée depuis un écran (Plan, Suivi…) : données de cet écran, jointes au contexte du coach. */
    val focus: String? = null,
)

/** Messages d'évènement de la discussion : un échec commence par [FAILURE] (anciennes versions : symbole d'avertissement). */
object Events {
    const val FAILURE = "Échec : "
    const val LEGACY_FAILURE = "\u26A0"

    /** Réponse arrêtée par l'athlète : ni un échec, ni une réponse. */
    const val STOPPED = "Réponse arrêtée à ta demande."

    fun isFailure(text: String?): Boolean = text.orEmpty().let { it.startsWith(FAILURE) || it.startsWith(LEGACY_FAILURE) }

    /** Cause d'un échec, sans son préfixe. */
    fun cause(text: String): String = text.removePrefix(FAILURE).removePrefix(LEGACY_FAILURE).removePrefix("\uFE0F").trim()
}

object Role {
    const val USER = "user"
    const val ASSISTANT = "assistant"
    const val TOOL = "tool"

    /** Évènement affiché dans l'UI (erreur, info) mais jamais envoyé au LLM. */
    const val EVENT = "event"
}

@Serializable
@Entity(tableName = "messages", indices = [Index("conversationId")])
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: Long,
    val role: String,
    val content: String? = null,
    /** Tableau `tool_calls` brut renvoyé par le LLM (conservé tel quel, ex. thought signatures Gemini). */
    val toolCallsJson: String? = null,
    val toolCallId: String? = null,
    val toolName: String? = null,
    /** Message envoyé au LLM mais masqué dans l'UI (instructions système, résultats d'outils). */
    val hidden: Boolean = false,
    /** Fournisseur et modèle ayant produit la réponse (« Gemini · gemini-flash-latest »). */
    val model: String? = null,
    /** `reasoning_content` (MiMo) à renvoyer dans les tours suivants. */
    val reasoning: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
)

object ActionStatus {
    const val PENDING = "pending"
    const val EXECUTING = "executing"
    const val EXECUTED = "executed"
    const val REJECTED = "rejected"
    const val FAILED = "failed"

    /** Envoi parti sans réponse de COROS (délai dépassé, coupure) : peut-être appliqué, jamais renvoyé d'office. */
    const val UNKNOWN = "unknown"
}

@Serializable
@Entity(tableName = "pending_actions", indices = [Index("conversationId")])
data class PendingActionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: Long,
    val toolCallId: String,
    val toolName: String,
    /** Arguments envoyés à COROS (sans le bloc `coach_proposal`). */
    val argumentsJson: String,
    val title: String,
    val before: String? = null,
    val after: String? = null,
    val reason: String? = null,
    val status: String = ActionStatus.PENDING,
    val resultText: String? = null,
    /** Points de vigilance du correcteur des écritures (un par ligne), affichés sur la carte. */
    val warnings: String? = null,
    /** Tour du coach qui l'a proposée : plusieurs propositions d'un même tour se valident ensemble. */
    val batchId: Long? = null,
    /** Séance du calendrier que celle-ci remplace (jamais modifiée) : l'athlète la supprime à la main dans COROS. */
    val replacesIdInPlan: String? = null,
    val replacesLabel: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "athlete_profile")
data class AthleteProfileEntity(
    @PrimaryKey val id: Int = 1,
    val goals: String = "",
    val targetRace: String = "",
    val targetDate: String = "",
    val level: String = "",
    val weeklyVolume: String = "",
    val availability: String = "",
    val injuries: String = "",
    val preferences: String = "",
    val zones: String = "",
    val notes: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
) {
    fun isEmpty(): Boolean = listOf(
        goals, targetRace, targetDate, level, weeklyVolume, availability, injuries, preferences, zones, notes,
    ).all { it.isBlank() }
}

@Serializable
@Entity(tableName = "memories")
data class MemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "weekly_summaries")
data class WeeklySummaryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val weekStart: String,
    val summary: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "snapshot_cache")
data class SnapshotEntity(
    @PrimaryKey val id: Int = 1,
    val text: String,
    val createdAt: Long = System.currentTimeMillis(),
)

object Feeling {
    const val GOOD = "good"
    const val OK = "ok"
    const val BAD = "bad"
}

/** Journal de forme d'une journée (date ISO yyyy-MM-dd). Échelles 1 (très bien) à 5 (très mal). */
@Serializable
@Entity(tableName = "wellness")
data class WellnessEntity(
    @PrimaryKey val date: String,
    /** Réponse rapide depuis la notification ([Feeling]). */
    val feeling: String? = null,
    val fatigue: Int? = null,
    val soreness: Int? = null,
    val stress: Int? = null,
    val pain: Boolean = false,
    val painNote: String = "",
    val note: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
    /*
     * Habitudes de la veille au soir (avant la nuit mesurée ce matin), pour les constats de [HabitInsights].
     * [habitsLogged] distingue « rien de tout ça » d'une section non remplie.
     */
    @ColumnInfo(defaultValue = "0") val habitsLogged: Boolean = false,
    /** Sources de caféine de la veille, séparées par des virgules ([Caffeine]). */
    @ColumnInfo(defaultValue = "") val caffeineSources: String = "",
    /** Heure de la dernière prise de caféine la veille (0-23). */
    val caffeineLastHour: Int? = null,
    @ColumnInfo(defaultValue = "0") val lateMeal: Boolean = false,
    @ColumnInfo(defaultValue = "0") val lateScreens: Boolean = false,
    /** Verres d'alcool la veille (3 = 3 ou plus) ; null si non renseigné. */
    val alcoholDrinks: Int? = null,
)

object Caffeine {
    const val COFFEE = "cafe"
    const val TEA = "the"
    const val OTHER = "autre"
    val LABELS = linkedMapOf(COFFEE to "Café", TEA to "Thé", OTHER to "Autre (soda, boisson énergisante, gel)")
}

/**
 * Statut déclaré par l'athlète (malade, voyage, reprise) : adapte check-in, alertes et conseils du coach.
 * Statut en cours : [endDate] nulle.
 */
@Serializable
@Entity(tableName = "athlete_status")
data class AthleteStatusEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    val startDate: String,
    val endDate: String? = null,
    /** Voyage : nombre de fuseaux horaires traversés et sens. */
    val timezones: Int? = null,
    val eastward: Boolean? = null,
    val note: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

object DailyCheckStatus {
    /** Notification envoyée, en attente du ressenti. */
    const val AWAITING = "awaiting"

    /** Feu vert donné localement, sans LLM. */
    const val LOCAL = "local"

    /** Analyse confiée au coach (LLM). */
    const val COACH = "coach"
}

/** Check-in matinal : signaux COROS du jour et décision prise. */
@Serializable
@Entity(tableName = "daily_checks")
data class DailyCheckEntity(
    @PrimaryKey val date: String,
    val summary: String,
    /** Alertes objectives, une par ligne (vide = tout est au vert). */
    val alerts: String,
    val todayWorkouts: String,
    val status: String = DailyCheckStatus.AWAITING,
    val conversationId: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
)

object DebriefStatus {
    /** Activité déjà présente au premier passage : jamais notifiée. */
    const val BASELINE = "baseline"

    /** Notification envoyée, en attente du RPE. */
    const val AWAITING = "awaiting"

    /** RPE enregistré, l'athlète n'a pas encore dit s'il veut l'analyse IA. */
    const val CHOICE = "choice"

    /** RPE enregistré, sans analyse IA. */
    const val LOCAL = "local"

    /** Débrief confié au coach (LLM). */
    const val COACH = "coach"
}

/** Séance réalisée détectée sur COROS et son débrief (RPE, douleur, analyse du coach) ; lue par période et par statut. */
@Serializable
@Entity(tableName = "activity_debriefs", indices = [Index("date"), Index("status")])
data class ActivityDebriefEntity(
    @PrimaryKey val labelId: String,
    val date: String,
    val sport: String,
    val sportType: String = "",
    val title: String,
    /** Résumé lisible : distance · durée · allure · FC. */
    val stats: String,
    /** Bloc texte COROS de l'activité (sans coordonnées), donné au coach. */
    val details: String,
    val keySession: Boolean,
    val status: String,
    val rpe: Int? = null,
    val pain: Boolean = false,
    val painNote: String = "",
    val note: String = "",
    val conversationId: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
)

object RacePriority {
    const val A = "A"
    const val B = "B"
    const val C = "C"
}

/** Course (objectif ou préparation), détectée dans le calendrier COROS ou déclarée au coach. */
@Serializable
@Entity(tableName = "races")
data class RaceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    /** Date ISO yyyy-MM-dd. */
    val date: String,
    val distanceKm: Double? = null,
    val sport: String = "run",
    /** Objectif (temps visé, place, « finir », « accompagnement »…). */
    val goal: String = "",
    /** A = objectif, B = préparation, C = sortie / accompagnement (pas de briefing IA). */
    val priority: String = RacePriority.B,
    val notes: String = "",
    /** "coros" (calendrier) ou "manual" (écran / coach). */
    val source: String = "manual",
    /** Ignorée : ne sera plus re-détectée ni briefée. */
    val dismissed: Boolean = false,
    /** Briefing (ou simple rappel pour une priorité C) déjà envoyé. */
    val briefSent: Boolean = false,
    val briefConversationId: Long? = null,
    val debriefLabelId: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    /** Bilan de fin de bloc (course A ou B qui clôt un bloc) : discussion créée, pour ne pas le refaire. */
    val blockReviewConversationId: Long? = null,
    // --- Résultat (repris de l'activité COROS) ---
    val resultSeconds: Int? = null,
    val resultDistanceKm: Double? = null,
    val resultPace: String? = null,
    val resultAvgHr: Int? = null,
    /** Ralentissement dû à la chaleur le jour de la course (%, table de Hadley, 0 si négligeable), null tant qu'il n'est pas évalué ([com.timot.coroscoach.agent.RaceHeat]). */
    val resultHeatPct: Double? = null,
    // --- Questionnaire d'après-course ---
    /** oui / presque / non. */
    val goalMet: String? = null,
    /** trop rapide / bien / trop prudent. */
    val startFeeling: String? = null,
    /** régulier / coup de mou / explosé. */
    val pacingFeeling: String? = null,
    /** ok / insuffisant / souci digestif. */
    val fuelingFeeling: String? = null,
    val conditions: String? = null,
    /** Leçons retenues par le coach (save_race_lessons), réutilisées dans les briefings suivants. */
    val lessons: String? = null,
    // --- Historique ---
    /** Temps officiel (classement), saisi dans Courses › Passées ou par le coach : prime sur le temps montre [resultSeconds]. */
    val officialSeconds: Int? = null,
    /** Trail : dénivelé positif en mètres (km-effort = km + D+/100). */
    val elevationGainM: Int? = null,
    /** Triathlon : format (xs, s, m, l, xl, voir [com.timot.coroscoach.agent.RaceHistory.TriFormat]). */
    val triFormat: String? = null,
    /** Triathlon : temps intermédiaires facultatifs, en secondes. */
    val swimSeconds: Int? = null,
    val t1Seconds: Int? = null,
    val bikeSeconds: Int? = null,
    val t2Seconds: Int? = null,
    val runSeconds: Int? = null,
)

/** Métriques santé / charge d'une journée (date ISO), accumulées pour le tableau de bord. */
@Serializable
@Entity(tableName = "daily_metrics")
data class DailyMetricEntity(
    @PrimaryKey val date: String,
    val hrv: Int? = null,
    val hrvLow: Int? = null,
    val hrvHigh: Int? = null,
    val hrvBaseline: Int? = null,
    val restingHr: Int? = null,
    val sleepMinutes: Int? = null,
    val sleepScore: Int? = null,
    val shortLoad: Int? = null,
    val longLoad: Int? = null,
    val loadRatio: Double? = null,
    val loadComment: String? = null,
    val updatedAt: Long = System.currentTimeMillis(),
    /** Heure de coucher de la nuit (« HH:mm », fenêtre de sommeil principal COROS). */
    val sleepStart: String? = null,
    /** Santé du jour COROS (queryDailyHealthData) : stress moyen, pas, FC pendant le sommeil. */
    val stressAvg: Int? = null,
    val steps: Int? = null,
    val sleepHrAvg: Int? = null,
    val sleepHrMin: Int? = null,
)

/**
 * Détail COROS d'une séance (queryActivitySummary, et tours pour la course et le vélo), lu une fois puis gardé :
 * table à part, pour que la synchro des activités ne l'écrase jamais.
 */
@Serializable
@Entity(tableName = "activity_details", indices = [Index("date")])
data class ActivityDetailEntity(
    @PrimaryKey val labelId: String,
    val date: String,
    val sportType: String? = null,
    /** Charge d'entraînement COROS de la séance. */
    val corosLoad: Int? = null,
    val aerobicTe: Double? = null,
    val anaerobicTe: Double? = null,
    /** Type de séance selon COROS (« Base », « Threshold »…). */
    val focus: String? = null,
    /** Ressenti saisi dans l'app COROS après la séance (« Very Easy »…). */
    val perceivedEffort: String? = null,
    /** Forme du jour selon COROS (« Good »…). */
    val performance: String? = null,
    val avgCadence: Int? = null,
    val avgStrideM: Double? = null,
    val avgPower: Int? = null,
    /** Allure corrigée du dénivelé (s/km). */
    val adjustedPaceSec: Int? = null,
    /** Analyse des tours (texte pour l'écran et le coach), vide si non lue. */
    val lapSummary: String = "",
    /** Efficacité : vitesse corrigée du dénivelé (m/min) par battement (Vesterinen 2014), footings stables. */
    val efficiency: Double? = null,
    /** Découplage FC / allure corrigée entre 1re et 2e moitié (%), sorties d'au moins 45 min. */
    val decouplingPct: Double? = null,
    val fetchedAt: Long = System.currentTimeMillis(),
    /**
     * Tours gardés (JSON compact, [com.timot.coroscoach.agent.LapAnalysis.encode]) : tours de la séance structurée,
     * sinon tours au km. Comparaison avec la même séance, répartition de l'intensité et FC max observée ; null si pas
     * encore relus.
     */
    val laps: String? = null,
)

/**
 * Dynamiques de course d'une sortie, d'après ses tours au km (`queryActivityLapData`, 1er km exclu) : onglet Foulée
 * et outil get_running_form du coach. Une ligne par sortie lue, même sans dynamiques (pas de nouvelle lecture).
 */
@Entity(tableName = "running_form", indices = [Index("date")])
data class RunningFormEntity(
    @PrimaryKey val labelId: String,
    val date: String,
    val title: String = "",
    val minutes: Int = 0,
    /** Allure moyenne des tours retenus, corrigée du dénivelé quand COROS la donne (s/km). */
    val paceSec: Int? = null,
    /** Footing stable (ni fractionné ni séance clé) : base des tendances à allure comparable. */
    val steady: Boolean = false,
    val cadence: Int? = null,
    val groundMs: Int? = null,
    val oscillationMm: Int? = null,
    /** Ratio vertical (%) : oscillation rapportée à la longueur de foulée. */
    val verticalRatio: Double? = null,
    val strideCm: Int? = null,
    /** Tiers de fin moins tiers de début (sorties d'au moins 7 tours au km). */
    val groundDriftMs: Int? = null,
    val cadenceDrift: Int? = null,
    val fetchedAt: Long = System.currentTimeMillis(),
)

/** Activité réalisée (tous sports), pour le volume hebdomadaire du tableau de bord ; lue par période (index sur la date). */
@Serializable
@Entity(tableName = "activity_log", indices = [Index("date")])
data class ActivityLogEntity(
    @PrimaryKey val labelId: String,
    val date: String,
    val sport: String,
    val title: String,
    val durationSeconds: Int? = null,
    val distanceKm: Double? = null,
    val avgHr: Int? = null,
    /** Code de sport COROS (100 course, 200 vélo, 402 muscu…), utile pour interroger le détail. */
    val sportType: String? = null,
    /** Horodatage Unix de départ COROS (secondes UTC), extrait de `Time Window` ; null sur historique antérieur. */
    val startEpochSec: Long? = null,
)

/**
 * Type de séance déclaré au coach pour une course ou une sortie vélo (séance libre au nom COROS par défaut, ou nom
 * trompeur) : l'app renomme la séance chez elle ([com.timot.coroscoach.agent.SessionLabels]), jamais dans COROS.
 */
@Serializable
@Entity(tableName = "session_labels")
data class SessionLabelEntity(
    @PrimaryKey val labelId: String,
    val date: String,
    /** Clé de [com.timot.coroscoach.agent.SessionLabels.Kind]. */
    val kind: String,
    /** Structure déclarée (« 10 x 400 m r 200 m »), vide si aucune. */
    val structure: String = "",
    /** Nom COROS d'origine, rendu si l'étiquette est retirée. */
    val originalTitle: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

/**
 * Séance de muscu détaillée (tours de `queryActivityLapData`), pour le tonnage du tableau de bord.
 * Charge × répétitions des séries chargées ; les séries au poids du corps sont comptées à part.
 */
@Serializable
@Entity(tableName = "strength_sessions")
data class StrengthSessionEntity(
    @PrimaryKey val labelId: String,
    val date: String,
    val tonnageKg: Double,
    val sets: Int,
    val reps: Int,
    val bodyweightSets: Int,
    /** Volume par exercice nommé (JSON) ; vide pour une séance libre, où COROS ne nomme pas les exercices. */
    val exercises: String = "",
    val fetchedAt: Long = System.currentTimeMillis(),
    /** Version du calcul (StrengthParser.VERSION) : une séance calculée par une version antérieure est relue. */
    @ColumnInfo(defaultValue = "1")
    val parser: Int = 1,
    /** Exercices déclarés au coach pour une séance libre (JSON de StrengthLabel), réappliqués à chaque recalcul. */
    @ColumnInfo(defaultValue = "")
    val labels: String = "",
)

/**
 * Séance type de muscu de l'athlète : ses exercices dans l'ordre et leur nombre de séries
 * ([com.timot.coroscoach.agent.StrengthProgram]). Les charges n'y sont pas : elles viennent des séances faites.
 */
@Serializable
@Entity(tableName = "strength_programs")
data class StrengthProgramEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    /** Exercices et séries (JSON de [com.timot.coroscoach.agent.ProgramExercise]). */
    val exercises: String,
    /** Retirée par l'athlète : plus proposée, et ses séances passées ne la font pas revenir. */
    val archived: Boolean = false,
    /** Jours où elle a été suivie en salle (ISO, séparés par des virgules ; [com.timot.coroscoach.agent.StrengthProgram.days]). */
    val days: String = "",
    /** Début de la séance en salle qui l'a créée : un enregistrement relancé ne la crée pas deux fois. */
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

/**
 * Séance de piscine résumée (tours de `queryActivityLapData`), pour le suivi natation : SWOLF des longueurs de crawl
 * et plus longue distance nagée sans pause. Recalculable depuis COROS : pas dans la sauvegarde.
 */
@Entity(tableName = "swim_sessions")
data class SwimSessionEntity(
    @PrimaryKey val labelId: String,
    val date: String,
    /** Longueur du bassin en mètres (20, 25, 50…), ou null si COROS ne la donne pas. */
    val poolLengthM: Double? = null,
    val lengths: Int = 0,
    /** Longueurs estimées en crawl (SWOLF à 20 % de la référence : COROS ne donne pas le type de nage). */
    val crawlLengths: Int = 0,
    /** SWOLF de référence : médiane de la meilleure moitié des longueurs (le crawl tant qu'il domine) ; null sous 4 longueurs. */
    val swolfCrawl: Double? = null,
    /** Plus longue distance nagée sans pause en longueurs de crawl, en mètres. */
    val longestContinuousM: Double = 0.0,
    val fetchedAt: Long = System.currentTimeMillis(),
    /** Version du calcul (SwimParser.VERSION) : une séance calculée par une version antérieure est relue. */
    @ColumnInfo(defaultValue = "1")
    val parser: Int = 1,
)

/** Prédictions COROS du jour (queryEvoLab), pour la trajectoire vers la course objectif. */
@Serializable
@Entity(tableName = "race_predictions")
data class RacePredictionEntity(
    @PrimaryKey val date: String,
    val fiveKSec: Int? = null,
    val tenKSec: Int? = null,
    val halfSec: Int? = null,
    val marathonSec: Int? = null,
    val vo2max: Int? = null,
    val runningLevel: Int? = null,
    val thresholdPace: String? = null,
    val updatedAt: Long = System.currentTimeMillis(),
)

/** Conflit agenda / séance déjà signalé (pas de seconde notification pour le même conflit). */
@Entity(tableName = "agenda_conflicts")
data class AgendaConflictEntity(
    @PrimaryKey val key: String,
    val date: String,
)

/** Journal technique : issue de chaque tâche de fond (check-in, détection, briefing, widget…). */
@Entity(tableName = "run_log")
data class RunLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val at: Long = System.currentTimeMillis(),
    val task: String,
    /** ok, ignoré, erreur (nouvel essai), échec. */
    val status: String,
    val detail: String? = null,
    val durationMs: Long = 0,
)

/** Type de semaine choisi par l'athlète au brief du dimanche. */
object WeekKind {
    const val NORMAL = "NORMAL"
    /** Semaine chargée : −30 % de volume, une seule séance clé. */
    const val BUSY = "BUSY"
    /** Vacances : footings seulement. */
    const val HOLIDAY = "HOLIDAY"

    const val BUSY_FACTOR = 0.7
}

object FrameStatus {
    const val DRAFT = "draft"
    const val ACTIVE = "active"
    const val ARCHIVED = "archived"
}

/**
 * Charpente d'une préparation, calculée par l'app (jamais par l'IA) : modèle propre à la distance, semaines dans
 * [FrameWeekEntity]. Une seule active ; un brouillon est préparé après une course qui clôt un bloc.
 */
@Serializable
@Entity(tableName = "plan_frames")
data class PlanFrameEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val raceId: Long? = null,
    val raceName: String? = null,
    /** Date ISO de la course visée ; null pour une charpente de base sans course. */
    val raceDate: String? = null,
    /** Modèle (FIVE_K, TEN_K, HALF, MARATHON) ; null pour une base. */
    val distance: String? = null,
    val startDate: String,
    val status: String = FrameStatus.ACTIVE,
    val runDays: Int,
    val baseKm: Double,
    val peakKm: Double,
    /** Points signalés au calcul (préparation courte, distance non standard…), un par ligne. */
    val notes: String = "",
    /** Course dont le bilan de bloc a préparé ce brouillon (un seul par course). */
    val sourceRaceId: Long? = null,
    /** Recalage du seuil accepté d'après les séances clés (s/km, négatif = plus rapide), sa date, et le dernier écarté. */
    val paceOffsetSec: Int? = null,
    val paceOffsetDate: String? = null,
    val paceDriftDismissed: String? = null,
    /** Dernière adaptation du volume au réalisé (date ISO) : les semaines d'avant ne comptent plus dans l'écart. */
    val adaptedOn: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
)

/** Semaine d'une charpente : phase, volume de course visé, plafond de sortie longue, séances clés attendues. */
@Serializable
@Entity(tableName = "frame_weeks", primaryKeys = ["frameId", "weekStart"])
data class FrameWeekEntity(
    val frameId: Long,
    /** Lundi de la semaine (ISO). */
    val weekStart: String,
    /** BASE, SPECIFIC, TAPER, RECOVERY. */
    val phase: String,
    val deload: Boolean = false,
    val targetKm: Double,
    val longRunMaxMin: Int,
    /** Séances clés attendues (THRESHOLD, VO2…), séparées par des virgules. */
    val keys: String,
    val why: String,
    /** Course B ou C de la semaine, et sa consigne. */
    val raceNote: String? = null,
    /** Ajustements déclarés par Argon d'après la semaine d'avant (bornés par l'app), et leur raison. */
    val adjustedKm: Double? = null,
    val adjustedLongRunMin: Int? = null,
    val adjustedThresholdSec: Int? = null,
    val adjustmentReason: String? = null,
    /** Brief du dimanche relu par l'athlète : type de semaine, jours de course possibles (1 = lundi … 7), agenda, notes. */
    val weekKind: String? = null,
    val openDays: String? = null,
    val agendaSummary: String? = null,
    val athleteNotes: String? = null,
    /** Brief préparé (18 h) et envoyé à Argon (une fois), discussion de la génération. */
    val briefPreparedAt: Long? = null,
    val briefSentAt: Long? = null,
    val briefConversationId: Long? = null,
    /** Bilan hebdo de la semaine d'avant, fait avant le brief : notifié avec lui et joint au texte envoyé à Argon. */
    val reviewConversationId: Long? = null,
    /**
     * Chaleur prévue sur le créneau habituel d'au moins un jour (relevée au brief du dimanche) : la météo de chaque
     * séance n'est relue que ces semaines-là, ou si rien n'a été relevé.
     */
    val heatExpected: Boolean? = null,
) {
    /** Volume prévu avant ajustement d'Argon : celui de la charpente, réduit pour une semaine chargée. */
    val plannedKm: Double get() = if (weekKind == WeekKind.BUSY) targetKm * WeekKind.BUSY_FACTOR else targetKm
    val effectiveKm: Double get() = adjustedKm ?: plannedKm
    val effectiveLongRunMin: Int get() = adjustedLongRunMin ?: longRunMaxMin
    val adjusted: Boolean get() = adjustmentReason != null
}

/**
 * Consommation d'IA d'un jour pour un modèle : jetons annoncés par le fournisseur ([promptTokens] comprend
 * [cachedTokens]). Un appel sans décompte n'ajoute qu'à [calls].
 */
@Entity(tableName = "ai_usage", primaryKeys = ["day", "model"])
data class AiUsageEntity(
    /** Jour ISO. */
    val day: String,
    val model: String,
    val calls: Int = 0,
    val promptTokens: Long = 0,
    val cachedTokens: Long = 0,
    val outputTokens: Long = 0,
    /** Part (entrée + sortie) des analyses lancées par l'app, seule comptée dans le plafond du jour. */
    val automaticTokens: Long = 0,
) {
    val tokens: Long get() = promptTokens + outputTokens
}
