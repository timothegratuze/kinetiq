package com.timot.coroscoach.agent

/**
 * Conseil affiché avec le choix « Analyse IA / Non merci » après le RPE : l'athlète décide, l'app
 * signale seulement les séances où l'analyse a le plus d'intérêt.
 */
object DebriefAdvice {
    fun hint(keySession: Boolean, rpe: Int?, pain: Boolean): String? = when {
        pain -> "Douleur signalée : analyse conseillée."
        rpe != null && rpe >= 8 -> "Effort très élevé : analyse conseillée."
        keySession -> "Séance clé (fractionné, seuil, sortie longue…) : analyse conseillée."
        else -> null
    }
}
