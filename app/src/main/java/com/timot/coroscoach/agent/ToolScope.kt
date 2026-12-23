package com.timot.coroscoach.agent

import com.timot.coroscoach.mcp.ToolCatalog

/**
 * Outils COROS envoyés au LLM selon le mode : chaque définition d'outil part à chaque appel (jetons et data),
 * on n'envoie donc que ceux dont le mode a besoin. La discussion libre et le plan gardent tout.
 */
object ToolScope {
    /** Création et modification de plans complets. */
    val PLAN_TOOLS = setOf("createTrainingPlan", "updateTrainingPlan", "queryTrainingPlanLibrary", "queryTrainingPlanDetails")

    /** Bibliothèque de séances (création, détail, planification d'une séance de la bibliothèque). */
    val LIBRARY_TOOLS = setOf("queryWorkoutLibrary", "queryWorkoutDetails", "createSingleWorkout", "scheduleWorkout", "updateWorkoutDetails")

    /** Rarement utiles au coaching courant. */
    val RARE_TOOLS = setOf(
        "analyzeVideo", "queryDevices", "queryHealthCheckTimeSeries", "queryStressTimeSeries", "queryCustomActivityLapData",
        "queryHeartRateTimeSeries", "querySleepStages", "queryActivityMarkers", "queryMapMarkers", "queryRoutes", "saveWeight",
    )

    /**
     * Outils locaux (app) selon le mode. Les tours automatiques restent ouverts aux réponses de l'athlète
     * (course, profil, mémoire) : seuls les outils propres à un autre mode sont retirés.
     */
    fun allowsLocal(mode: AgentMode, name: String): Boolean = when (mode) {
        AgentMode.CHAT, AgentMode.PLAN -> true
        AgentMode.CHECKIN -> name !in setOf(LocalTools.SAVE_WEEKLY, LocalTools.SAVE_RACE_LESSONS, LocalTools.GET_RUNNING_FORM, LocalTools.FIND_RACES, LocalTools.BUILD_FRAME, LocalTools.ADJUST_WEEK, LocalTools.ADAPT_FRAME)
        AgentMode.DEBRIEF -> name !in setOf(LocalTools.SAVE_WEEKLY, LocalTools.LABEL_STRENGTH, LocalTools.HYDRATION, LocalTools.FIND_RACES, LocalTools.BUILD_FRAME, LocalTools.ADJUST_WEEK, LocalTools.ADAPT_FRAME)
        AgentMode.RACE -> name !in setOf(LocalTools.SAVE_WEEKLY, LocalTools.SAVE_RACE_LESSONS, LocalTools.LABEL_STRENGTH, LocalTools.LABEL_SESSION, LocalTools.GET_RUNNING_FORM, LocalTools.FIND_RACES, LocalTools.BUILD_FRAME, LocalTools.ADJUST_WEEK, LocalTools.ADAPT_FRAME)
        AgentMode.WEEKLY -> name !in setOf(LocalTools.SAVE_RACE_LESSONS, LocalTools.LABEL_STRENGTH, LocalTools.HYDRATION, LocalTools.FIND_RACES, LocalTools.BUILD_FRAME)
        // Bilan du mois : lecture seule (plus une note durable si besoin).
        AgentMode.MONTHLY -> name in setOf(LocalTools.GET_WEEKLY, LocalTools.GET_STRENGTH, LocalTools.GET_RUNNING_FORM, LocalTools.REFRESH_SNAPSHOT, LocalTools.REMEMBER)
    }

    /**
     * Jamais proposés : une séance du calendrier n'est jamais modifiée (choix de l'athlète, et la plupart des séances
     * créées dans l'app COROS ne sont pas modifiables par MCP) ; la nouvelle est créée, l'athlète supprime l'ancienne.
     */
    val NEVER = setOf("updateScheduledWorkout")

    /**
     * Consultation du modèle approfondi (lent, jusqu'à 30 min) : seulement là où il conçoit (plan, briefing de course,
     * réorganisation demandée en discussion). Pas au check-in (modèle léger), ni au débrief, ni aux bilans : ils
     * proposent eux-mêmes les ajustements des prochains jours.
     */
    fun allowsDeep(mode: AgentMode): Boolean = mode == AgentMode.CHAT || mode == AgentMode.PLAN || mode == AgentMode.RACE

    fun allows(mode: AgentMode, name: String): Boolean = name !in NEVER && when (mode) {
        // Discussion : pas de plan COROS complet non plus (des dizaines de séances hors correcteur) ; une préparation
        // passe par la charpente de l'app (mode préparation).
        AgentMode.CHAT -> name != "createTrainingPlan" && name != "updateTrainingPlan"
        // Plan : l'app calcule la charpente, les séances s'écrivent une à une ; plus de plan COROS complet.
        AgentMode.PLAN -> name != "createTrainingPlan" && name != "updateTrainingPlan"
        AgentMode.WEEKLY -> name !in PLAN_TOOLS && name !in RARE_TOOLS
        AgentMode.CHECKIN, AgentMode.DEBRIEF, AgentMode.RACE -> name !in PLAN_TOOLS && name !in LIBRARY_TOOLS && name !in RARE_TOOLS
        // Bilan du mois : chiffres fournis par l'app, ni création ni modification.
        AgentMode.MONTHLY -> name !in PLAN_TOOLS && name !in LIBRARY_TOOLS && name !in RARE_TOOLS && ToolCatalog.classify(name) == ToolCatalog.Kind.READ
    }
}
