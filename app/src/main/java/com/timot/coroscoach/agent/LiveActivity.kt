package com.timot.coroscoach.agent

/**
 * Séance encore en cours sur la montre : COROS en donne déjà une partie (distance, durée, séries jusqu'au dernier envoi)
 * sous l'identifiant qu'aura la séance complète. La liste des activités ne la distingue pas d'une séance finie ; seules
 * la fiche (« Status: in progress. Metrics reflect data uploaded so far… ») et les tours (champ `activityStatus`) le
 * disent, depuis le 16/11/2026 (dépôt coroslab/COROS-MCP, ticket 32 : 6 courses sur 36 d'abord lues tronquées, 1,9 km
 * pour 9 km par exemple).
 *
 * Rien n'est gardé de ces lectures partielles : la séance est relue à la synchro suivante, une fois finie.
 */
object LiveActivity {
    private val SUMMARY = Regex("""^\s*Status:\s*in progress\b""", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE))
    private val LAPS = Regex(""""activityStatus"\s*:\s*"[^"]*in progress""", RegexOption.IGNORE_CASE)

    /** Vrai pour une fiche ou des tours d'une séance pas encore finie. */
    fun inProgress(text: String): Boolean = SUMMARY.containsMatchIn(text) || LAPS.containsMatchIn(text)
}
