package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.ConversationKind

/**
 * Libellés des discussions pour l'athlète (calculs purs, testables) : ce que le coach a consulté, en clair, au lieu
 * des noms d'outils ; réponses suggérées sous la dernière réponse du coach.
 */
object ChatLabels {
    private val TOOLS = mapOf(
        "querySportRecords" to "activités COROS",
        "getActivityDetail" to "fiche de la séance",
        "queryActivityLapData" to "tours de la séance",
        "queryCustomActivityLapData" to "tours de la séance",
        "analyzeActivityDetail" to "analyse COROS de la séance",
        "querySleepOverview" to "sommeil",
        "querySleepHrv" to "VFC",
        "queryRestingHeartRate" to "FC de repos",
        "queryDailyHealthData" to "santé du jour",
        "queryStressLevel" to "stress",
        "queryStressTimeSeries" to "stress",
        "queryAvgHeartRate" to "fréquence cardiaque",
        "queryHealthCheckTimeSeries" to "mesures de santé",
        "queryRecoveryStatus" to "récupération",
        "queryTrainingLoadAssessment" to "charge",
        "queryFitnessAssessmentOverview" to "forme et prédictions",
        "queryTrainingSchedule" to "calendrier",
        "queryScheduledWorkoutDetails" to "séance prévue",
        "queryWorkoutLibrary" to "bibliothèque de séances",
        "queryWorkoutDetails" to "bibliothèque de séances",
        "queryTrainingPlanLibrary" to "plans d'entraînement",
        "queryTrainingPlanDetails" to "plans d'entraînement",
        "queryUserInfo" to "profil COROS",
        "queryDevices" to "montre",
        LocalTools.WEATHER to "météo",
        LocalTools.HYDRATION to "hydratation",
        LocalTools.UPDATE_PROFILE to "profil",
        LocalTools.REMEMBER to "mémoire",
        LocalTools.FORGET to "mémoire",
        LocalTools.ADD_RACE to "courses",
        LocalTools.UPDATE_RACE to "courses",
        LocalTools.FIND_RACES to "historique COROS",
        LocalTools.BUILD_FRAME to "charpente",
        LocalTools.ADJUST_WEEK to "charpente",
        LocalTools.SAVE_RACE_LESSONS to "leçons de course",
        LocalTools.GET_WEEKLY to "bilans",
        LocalTools.SAVE_WEEKLY to "bilans",
        LocalTools.GET_STRENGTH to "muscu",
        LocalTools.LABEL_STRENGTH to "muscu",
        LocalTools.LABEL_SESSION to "type de séance",
        LocalTools.GET_RUNNING_FORM to "foulée",
        LocalTools.REFRESH_SNAPSHOT to "données COROS",
    )

    /** Écritures COROS (propositions à valider). */
    private val WRITE = Regex("""^(create|update|schedule)""")

    /** « Consulté : tours de la séance, météo » ; noms techniques gardés pour un outil inconnu. */
    fun tools(names: List<String>): String {
        val labels = names.map { name ->
            TOOLS[name] ?: when {
                WRITE.containsMatchIn(name) -> if (name.contains("Plan")) "proposition de plan" else "proposition de séance"
                name == "consult_deep_model" -> "modèle approfondi"
                else -> name
            }
        }.distinct()
        return "Consulté : " + labels.joinToString(", ")
    }

    /** Réponses suggérées sous la dernière réponse du coach, selon le type de discussion (elles préremplissent le message). */
    fun suggestions(kind: String): List<String> = when (kind) {
        ConversationKind.DEBRIEF -> listOf(
            "Adapte la séance de demain en conséquence",
            "Que dois-je retenir pour la prochaine fois ?",
            "Explique-moi un chiffre de ton analyse",
        )
        ConversationKind.CHECKIN -> listOf("Je suis fatigué, allège la séance du jour", "Je me sens bien : je peux en faire plus ?")
        ConversationKind.WEEKLY -> listOf("Ajuste la semaine prochaine", "Qu'est-ce qui a le mieux marché ?")
        ConversationKind.RACE -> listOf("Détaille la stratégie d'allure", "Que manger la veille et le matin ?")
        else -> emptyList()
    }

    /** Titre d'un débrief : « Débrief · 4 x 1000 m @ 4:22-4:28 », 48 caractères au plus. */
    fun debriefTitle(session: String): String {
        val title = "Débrief · " + session.trim()
        return if (title.length <= 48) title else title.take(47).trimEnd() + "…"
    }
}
