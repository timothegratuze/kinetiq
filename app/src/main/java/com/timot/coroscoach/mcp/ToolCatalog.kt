package com.timot.coroscoach.mcp

import io.modelcontextprotocol.kotlin.sdk.types.Tool

/**
 * Classe les outils COROS : lecture (exécutée directement), écriture (soumise à validation)
 * ou masqué (jamais exposé au LLM).
 */
object ToolCatalog {
    enum class Kind { READ, WRITE, HIDDEN }

    val WRITE_TOOLS = setOf(
        "createSingleWorkout",
        "scheduleWorkout",
        "createScheduledWorkout",
        "updateScheduledWorkout",
        "updateWorkoutDetails",
        "createTrainingPlan",
        "updateTrainingPlan",
    )

    /**
     * Quota FIT limité (50 / 24 h), données hors sujet, analyse COROS générique (le coach fait mieux) et liste
     * d'appareils vide : jamais exposés, autant de jetons en moins à chaque appel. Avis envoyés à COROS et import de
     * fichiers d'activité : à l'athlète de le faire, pas au coach.
     */
    private val HIDDEN_TOOLS = setOf(
        "downloadActivityFitFiles",
        "queryActivityFitFileDownloadUrls",
        "queryMenstruationCycles",
        "analyzeActivityDetail",
        "queryDevices",
        "submitFeedback",
        "uploadActivityFile",
    )

    private val WRITE_PREFIXES = listOf("create", "update", "schedule", "delete", "remove", "quit", "set", "save", "add")
    private val READ_PREFIXES = listOf("query", "get", "analyze", "list", "fetch")

    fun classify(tool: Tool): Kind = classify(tool.name, tool.annotations?.readOnlyHint)

    fun classify(name: String, readOnlyHint: Boolean? = null): Kind = when {
        name in WRITE_TOOLS -> Kind.WRITE
        name in HIDDEN_TOOLS -> Kind.HIDDEN
        WRITE_PREFIXES.any { name.startsWith(it) } -> Kind.WRITE
        readOnlyHint == true -> Kind.READ
        READ_PREFIXES.any { name.startsWith(it) } -> Kind.READ
        // Outil inconnu : prudence, on intercepte comme une écriture.
        else -> Kind.WRITE
    }
}
