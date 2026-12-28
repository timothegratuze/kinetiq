package com.timot.coroscoach.data

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

enum class CorosRegion(val label: String, val baseUrl: String) {
    EU("Europe", "https://mcpeu.coros.com"),
    US("États-Unis", "https://mcpus.coros.com"),
    CN("Chine continentale", "https://mcpcn.coros.com"),
    GLOBAL("Global (redirection auto)", "https://mcp.coros.com"),
}

@Serializable
data class Settings(
    val llmBaseUrl: String = GEMINI_OPENAI_BASE_URL,
    val llmModel: String = "gemini-flash-latest",
    val llmPlanModel: String = "gemini-4-argon",
    /** Modèle léger (check-in). */
    val llmLightModel: String = "gemini-flash-lite-latest",
    /** Secours si le quota du principal est épuisé (MiMo pay-as-you-go ; Token Plan seulement si [allowTokenPlan]). */
    val fallbackBaseUrl: String = MIMO_BASE_URL,
    /**
     * Clé Token Plan MiMo (tp-…) acceptée pour des tests, à la demande explicite de l'athlète : ses conditions la
     * réservent aux outils de code, la clé peut être bloquée. Désactivé par défaut.
     */
    val allowTokenPlan: Boolean = false,
    val fallbackModel: String = "mimo-v2.6-flash",
    val fallbackPlanModel: String = "mimo-v2.6-pro",
    val fallbackLightModel: String = "mimo-v2.6-flash",
    val corosRegion: CorosRegion = CorosRegion.EU,
    val checkInEnabled: Boolean = true,
    val checkInHour: Int = 7,
    val checkInMinute: Int = 30,
    val weeklyEnabled: Boolean = true,
    /** 1 = lundi … 7 = dimanche (java.time.DayOfWeek). */
    val weeklyDay: Int = 7,
    val weeklyHour: Int = 19,
    /** Brief de la semaine le dimanche (charpente active) : agenda lu, notification, envoi à Argon (22 h sans envoi). */
    val planningEnabled: Boolean = true,
    val planningHour: Int = 18,
    /** Bilan du mois écoulé, le 1er du mois à l'heure du bilan hebdo (modèle principal). */
    val monthlyEnabled: Boolean = true,
    val maxToolIterations: Int = 10,
    /** Effort de réflexion pour chat / check-in / bilan ("" = défaut du modèle). Le plan garde le défaut. */
    val reasoningEffort: String = "low",
    /** Détection des nouvelles séances course/vélo et question RPE. */
    val debriefEnabled: Boolean = true,
    /** true = débrief IA de toutes les séances course/vélo ; false = séances clés, RPE ≥ 8 ou douleur. */
    val debriefAll: Boolean = false,
    /** Heure de la détection quotidienne des séances. */
    val debriefHour: Int = 22,
    /** Détection des courses dans le calendrier COROS et briefing J-2. */
    val racePrepEnabled: Boolean = true,
    /** Agenda du téléphone lu (lecture seule) pour repérer les indisponibilités. Désactivé par défaut. */
    val agendaEnabled: Boolean = false,
    val raceBriefHour: Int = 19,
    /** Météo la veille d'une séance clé course/vélo (à l'heure du briefing de course). */
    val keyWeatherEnabled: Boolean = true,
    /** Le soir, séance clé course/vélo du jour absente de COROS : proposer de l'adapter avec le coach. */
    val missedEnabled: Boolean = true,
    /** Discussions : noms des outils et ligne modèle / jetons sous chaque réponse (pour le développement). */
    val showTechDetails: Boolean = false,
    /**
     * Envoi des données au fournisseur d'IA accepté par l'athlète (écran « Données envoyées ») : sans lui, aucun appel
     * au coach ne part.
     */
    val aiConsent: Boolean = false,
    /** Analyses du coach en tâche de fond (check-in, débrief, bilans, semaine, briefing) : à activer explicitement. */
    val autoAi: Boolean = false,
    /** Jetons par jour des analyses automatiques, au-delà desquels elles s'arrêtent jusqu'au lendemain ; 0 = sans plafond ([AiUsage]). */
    val aiDailyCap: Long = AiUsage.DEFAULT_CAP,
    /** Heure habituelle de début des séances, en semaine et le week-end. */
    val keySlotWeekdayHour: Int = 18,
    val keySlotWeekendHour: Int = 9,
    /** Priorité de l'athlète entre course et force (« RUN » / « STRENGTH »), voir agent.StrengthTarget. */
    val strengthPriority: String = "RUN",
    /** Séances de muscu visées par semaine ; 0 = défaut de l'app selon la priorité. */
    val strengthSessions: Int = 0,
    /** Pas de charge choisi par exercice (kg, clé de agent.StrengthPlan.key) ; absent : règle de l'app ([com.timot.coroscoach.agent.StrengthRecords.next]). */
    val strengthSteps: Map<String, Double> = emptyMap(),
    /** Semaine type (agent.WeekShape) : courses, natations et sorties vélo par semaine. */
    val runSessions: Int = com.timot.coroscoach.agent.WeekShape.RUN_DEFAULT,
    val swimSessions: Int = com.timot.coroscoach.agent.WeekShape.SWIM_DEFAULT,
    val bikeSessions: Int = com.timot.coroscoach.agent.WeekShape.BIKE_DEFAULT,
    /** Repères COROS (seuil|VO2max) écartés : la carte de mise à jour ne revient qu'avec d'autres valeurs. */
    val zonesDismissed: String = "",
    /** FC max observée écartée (bpm) : la carte ne revient qu'avec une valeur plus haute. */
    val hrMaxDismissed: Int = 0,
    /** Version du calcul de la foulée déjà appliquée aux sorties enregistrées. */
    val runningFormVersion: Int = 0,
    /** Lieu de référence pour la météo (Open-Meteo). */
    val weatherPlaceName: String = "Paris",
    val weatherLatitude: Double = 48.85661,
    val weatherLongitude: Double = 2.35222,
    /** Export JSON automatique hebdomadaire, gardé dans l'app ([PrivateExports]) ; copie à la demande où l'on veut. */
    val autoExportEnabled: Boolean = true,
    /** 1 = lundi … 7 = dimanche. */
    val autoExportDay: Int = 7,
    val autoExportHour: Int = 19,
    val autoExportConversations: Boolean = false,
    /** Check-in et débriefs de séance gardés N mois (0 = toujours) : la base et l'export ne grossissent plus sans fin. */
    val retentionMonths: Int = 12,
) {
    /**
     * Réglages venus d'un fichier : valeurs ramenées à ce que l'app propose. Un choix hors liste (plafond IA, durée de
     * conservation, qui commande une purge) garde la valeur de [current], celle de ce téléphone.
     */
    fun bounded(current: Settings): Settings = copy(
        checkInHour = checkInHour.coerceIn(HOURS),
        checkInMinute = checkInMinute.coerceIn(0, 59),
        weeklyDay = weeklyDay.coerceIn(1, 7),
        weeklyHour = weeklyHour.coerceIn(HOURS),
        planningHour = planningHour.coerceIn(HOURS),
        debriefHour = debriefHour.coerceIn(HOURS),
        raceBriefHour = raceBriefHour.coerceIn(HOURS),
        keySlotWeekdayHour = keySlotWeekdayHour.coerceIn(HOURS),
        keySlotWeekendHour = keySlotWeekendHour.coerceIn(HOURS),
        autoExportDay = autoExportDay.coerceIn(1, 7),
        autoExportHour = autoExportHour.coerceIn(HOURS),
        maxToolIterations = maxToolIterations.coerceIn(1, MAX_TOOL_ITERATIONS),
        aiDailyCap = aiDailyCap.takeIf { it in AiUsage.CAPS } ?: current.aiDailyCap,
        retentionMonths = retentionMonths.takeIf { it in RETENTION_CHOICES } ?: current.retentionMonths,
    )

    val corosMcpUrl: String get() = "${corosRegion.baseUrl}/mcp"

    /**
     * Tâche du soir (courses, météo des séances clés, séance non faite, envoi du brief du dimanche) : planifiée dès
     * qu'une de ses options est active. L'agenda n'en fait plus partie : il est lu le dimanche, au brief de la semaine.
     */
    val eveningEnabled: Boolean get() = racePrepEnabled || keyWeatherEnabled || missedEnabled || planningEnabled

    companion object {
        private val HOURS = 0..23

        /** Appels d'outils par tour, au plus : chaque aller-retour est facturé. */
        const val MAX_TOOL_ITERATIONS = 20

        /** Durées de conservation proposées dans les Réglages, en mois ; 0 = toujours. */
        val RETENTION_CHOICES = listOf(6, 12, 24, 0)
        const val GEMINI_OPENAI_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/openai/"
        const val MIMO_BASE_URL = "https://api.xiaomimimo.com/v1"

        /** Token Plan, grappe Europe (Amsterdam) ; les clés tp-… ne passent pas par l'URL pay-as-you-go. */
        const val MIMO_TOKEN_PLAN_EU_URL = "https://token-plan-ams.xiaomimimo.com/v1"
    }
}

class SettingsRepository(context: Context) {

    private val dataStore = PreferenceDataStoreFactory.create {
        context.preferencesDataStoreFile("settings")
    }

    val flow: Flow<Settings> = dataStore.data.map { it.toSettings() }

    suspend fun current(): Settings = flow.first()

    suspend fun update(transform: (Settings) -> Settings) {
        dataStore.edit { prefs ->
            val s = transform(prefs.toSettings())
            prefs[K.baseUrl] = s.llmBaseUrl
            prefs[K.model] = s.llmModel
            prefs[K.planModel] = s.llmPlanModel
            prefs[K.lightModel] = s.llmLightModel
            prefs[K.fallbackBaseUrl] = s.fallbackBaseUrl
            prefs[K.allowTokenPlan] = s.allowTokenPlan
            prefs[K.fallbackModel] = s.fallbackModel
            prefs[K.fallbackPlanModel] = s.fallbackPlanModel
            prefs[K.fallbackLightModel] = s.fallbackLightModel
            prefs[K.region] = s.corosRegion.name
            prefs[K.checkInEnabled] = s.checkInEnabled
            prefs[K.checkInHour] = s.checkInHour
            prefs[K.checkInMinute] = s.checkInMinute
            prefs[K.weeklyEnabled] = s.weeklyEnabled
            prefs[K.weeklyDay] = s.weeklyDay
            prefs[K.weeklyHour] = s.weeklyHour
            prefs[K.planningEnabled] = s.planningEnabled
            prefs[K.planningHour] = s.planningHour
            prefs[K.monthlyEnabled] = s.monthlyEnabled
            prefs[K.maxIterations] = s.maxToolIterations
            prefs[K.reasoningEffort] = s.reasoningEffort
            prefs[K.debriefEnabled] = s.debriefEnabled
            prefs[K.debriefAll] = s.debriefAll
            prefs[K.debriefHour] = s.debriefHour
            prefs[K.racePrepEnabled] = s.racePrepEnabled
            prefs[K.agendaEnabled] = s.agendaEnabled
            prefs[K.raceBriefHour] = s.raceBriefHour
            prefs[K.keyWeatherEnabled] = s.keyWeatherEnabled
            prefs[K.missedEnabled] = s.missedEnabled
            prefs[K.showTechDetails] = s.showTechDetails
            prefs[K.aiConsent] = s.aiConsent
            prefs[K.autoAi] = s.autoAi
            prefs[K.aiDailyCap] = s.aiDailyCap
            prefs[K.keySlotWeekdayHour] = s.keySlotWeekdayHour
            prefs[K.keySlotWeekendHour] = s.keySlotWeekendHour
            prefs[K.strengthPriority] = s.strengthPriority
            prefs[K.strengthSessions] = s.strengthSessions
            prefs[K.strengthSteps] = Json.encodeToString(STEPS, s.strengthSteps)
            prefs[K.runSessions] = s.runSessions
            prefs[K.swimSessions] = s.swimSessions
            prefs[K.bikeSessions] = s.bikeSessions
            prefs[K.zonesDismissed] = s.zonesDismissed
            prefs[K.hrMaxDismissed] = s.hrMaxDismissed
            prefs[K.runningFormVersion] = s.runningFormVersion
            prefs[K.weatherPlace] = s.weatherPlaceName
            prefs[K.weatherLat] = s.weatherLatitude
            prefs[K.weatherLon] = s.weatherLongitude
            prefs[K.autoExportEnabled] = s.autoExportEnabled
            prefs[K.autoExportDay] = s.autoExportDay
            prefs[K.autoExportHour] = s.autoExportHour
            prefs[K.autoExportConversations] = s.autoExportConversations
            prefs[K.retentionMonths] = s.retentionMonths
        }
    }

    private fun Preferences.toSettings(): Settings {
        val d = Settings()
        return Settings(
            llmBaseUrl = this[K.baseUrl] ?: d.llmBaseUrl,
            llmModel = this[K.model] ?: d.llmModel,
            llmPlanModel = this[K.planModel] ?: d.llmPlanModel,
            llmLightModel = this[K.lightModel] ?: d.llmLightModel,
            fallbackBaseUrl = this[K.fallbackBaseUrl] ?: d.fallbackBaseUrl,
            allowTokenPlan = this[K.allowTokenPlan] ?: d.allowTokenPlan,
            fallbackModel = this[K.fallbackModel] ?: d.fallbackModel,
            fallbackPlanModel = this[K.fallbackPlanModel] ?: d.fallbackPlanModel,
            fallbackLightModel = this[K.fallbackLightModel] ?: d.fallbackLightModel,
            corosRegion = this[K.region]?.let { runCatching { CorosRegion.valueOf(it) }.getOrNull() } ?: d.corosRegion,
            checkInEnabled = this[K.checkInEnabled] ?: d.checkInEnabled,
            checkInHour = this[K.checkInHour] ?: d.checkInHour,
            checkInMinute = this[K.checkInMinute] ?: d.checkInMinute,
            weeklyEnabled = this[K.weeklyEnabled] ?: d.weeklyEnabled,
            weeklyDay = this[K.weeklyDay] ?: d.weeklyDay,
            weeklyHour = this[K.weeklyHour] ?: d.weeklyHour,
            planningEnabled = this[K.planningEnabled] ?: d.planningEnabled,
            planningHour = this[K.planningHour] ?: d.planningHour,
            monthlyEnabled = this[K.monthlyEnabled] ?: d.monthlyEnabled,
            maxToolIterations = this[K.maxIterations] ?: d.maxToolIterations,
            reasoningEffort = this[K.reasoningEffort] ?: d.reasoningEffort,
            debriefEnabled = this[K.debriefEnabled] ?: d.debriefEnabled,
            debriefAll = this[K.debriefAll] ?: d.debriefAll,
            debriefHour = this[K.debriefHour] ?: d.debriefHour,
            racePrepEnabled = this[K.racePrepEnabled] ?: d.racePrepEnabled,
            agendaEnabled = this[K.agendaEnabled] ?: d.agendaEnabled,
            raceBriefHour = this[K.raceBriefHour] ?: d.raceBriefHour,
            keyWeatherEnabled = this[K.keyWeatherEnabled] ?: d.keyWeatherEnabled,
            missedEnabled = this[K.missedEnabled] ?: d.missedEnabled,
            showTechDetails = this[K.showTechDetails] ?: d.showTechDetails,
            aiConsent = this[K.aiConsent] ?: d.aiConsent,
            autoAi = this[K.autoAi] ?: d.autoAi,
            aiDailyCap = this[K.aiDailyCap] ?: d.aiDailyCap,
            keySlotWeekdayHour = this[K.keySlotWeekdayHour] ?: d.keySlotWeekdayHour,
            keySlotWeekendHour = this[K.keySlotWeekendHour] ?: d.keySlotWeekendHour,
            strengthPriority = this[K.strengthPriority] ?: d.strengthPriority,
            strengthSessions = this[K.strengthSessions] ?: d.strengthSessions,
            strengthSteps = this[K.strengthSteps]?.let { text -> runCatching { Json.decodeFromString(STEPS, text) }.getOrNull() } ?: d.strengthSteps,
            runSessions = this[K.runSessions] ?: d.runSessions,
            swimSessions = this[K.swimSessions] ?: d.swimSessions,
            bikeSessions = this[K.bikeSessions] ?: d.bikeSessions,
            zonesDismissed = this[K.zonesDismissed] ?: d.zonesDismissed,
            hrMaxDismissed = this[K.hrMaxDismissed] ?: d.hrMaxDismissed,
            runningFormVersion = this[K.runningFormVersion] ?: d.runningFormVersion,
            weatherPlaceName = this[K.weatherPlace] ?: d.weatherPlaceName,
            weatherLatitude = this[K.weatherLat] ?: d.weatherLatitude,
            weatherLongitude = this[K.weatherLon] ?: d.weatherLongitude,
            autoExportEnabled = this[K.autoExportEnabled] ?: d.autoExportEnabled,
            autoExportDay = this[K.autoExportDay] ?: d.autoExportDay,
            autoExportHour = this[K.autoExportHour] ?: d.autoExportHour,
            autoExportConversations = this[K.autoExportConversations] ?: d.autoExportConversations,
            retentionMonths = this[K.retentionMonths] ?: d.retentionMonths,
        )
    }

    private companion object {
        val STEPS = MapSerializer(String.serializer(), Double.serializer())
    }

    private object K {
        val baseUrl = stringPreferencesKey("llm_base_url")
        val model = stringPreferencesKey("llm_model")
        val planModel = stringPreferencesKey("llm_plan_model")
        val lightModel = stringPreferencesKey("llm_light_model")
        val fallbackBaseUrl = stringPreferencesKey("fallback_base_url")
        val allowTokenPlan = booleanPreferencesKey("allow_token_plan")
        val fallbackModel = stringPreferencesKey("fallback_model")
        val fallbackPlanModel = stringPreferencesKey("fallback_plan_model")
        val fallbackLightModel = stringPreferencesKey("fallback_light_model")
        val region = stringPreferencesKey("coros_region")
        val checkInEnabled = booleanPreferencesKey("checkin_enabled")
        val checkInHour = intPreferencesKey("checkin_hour")
        val checkInMinute = intPreferencesKey("checkin_minute")
        val weeklyEnabled = booleanPreferencesKey("weekly_enabled")
        val weeklyDay = intPreferencesKey("weekly_day")
        val weeklyHour = intPreferencesKey("weekly_hour")
        val planningEnabled = booleanPreferencesKey("planning_enabled")
        val planningHour = intPreferencesKey("planning_hour")
        val maxIterations = intPreferencesKey("max_tool_iterations")
        val reasoningEffort = stringPreferencesKey("reasoning_effort")
        val debriefEnabled = booleanPreferencesKey("debrief_enabled")
        val debriefAll = booleanPreferencesKey("debrief_all")
        val debriefHour = intPreferencesKey("debrief_hour")
        val racePrepEnabled = booleanPreferencesKey("race_prep_enabled")
        val agendaEnabled = booleanPreferencesKey("agenda_enabled")
        val raceBriefHour = intPreferencesKey("race_brief_hour")
        val monthlyEnabled = booleanPreferencesKey("monthly_enabled")
        val keyWeatherEnabled = booleanPreferencesKey("key_weather_enabled")
        val missedEnabled = booleanPreferencesKey("missed_session_enabled")
        val showTechDetails = booleanPreferencesKey("show_tech_details")
        val aiConsent = booleanPreferencesKey("ai_consent")
        val autoAi = booleanPreferencesKey("auto_ai")
        val aiDailyCap = longPreferencesKey("ai_daily_cap")
        val keySlotWeekdayHour = intPreferencesKey("key_slot_weekday_hour")
        val keySlotWeekendHour = intPreferencesKey("key_slot_weekend_hour")
        val strengthPriority = stringPreferencesKey("strength_priority")
        val strengthSessions = intPreferencesKey("strength_sessions")
        val strengthSteps = stringPreferencesKey("strength_steps")
        val runSessions = intPreferencesKey("run_sessions")
        val swimSessions = intPreferencesKey("swim_sessions")
        val bikeSessions = intPreferencesKey("bike_sessions")
        val zonesDismissed = stringPreferencesKey("zones_dismissed")
        val hrMaxDismissed = intPreferencesKey("hr_max_dismissed")
        val runningFormVersion = intPreferencesKey("running_form_version")
        val weatherPlace = stringPreferencesKey("weather_place")
        val weatherLat = doublePreferencesKey("weather_lat")
        val weatherLon = doublePreferencesKey("weather_lon")
        val autoExportEnabled = booleanPreferencesKey("auto_export_enabled")
        val autoExportDay = intPreferencesKey("auto_export_day")
        val autoExportHour = intPreferencesKey("auto_export_hour")
        val autoExportConversations = booleanPreferencesKey("auto_export_conversations")
        val retentionMonths = intPreferencesKey("retention_months")
    }
}
