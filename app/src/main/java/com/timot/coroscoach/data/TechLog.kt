package com.timot.coroscoach.data

import com.timot.coroscoach.data.db.CoachDatabase
import com.timot.coroscoach.data.db.RunLogEntity

/**
 * Journal technique (Réglages → Outils), même table que les tâches de fond : connexion COROS, erreurs COROS déclenchées
 * hors tâches, passage au premier plan. Détail tronqué et sans secret ([redact]) ; une exception garde sa classe et la
 * chaîne de ses causes ([describe]), pour distinguer délai dépassé, réseau, authentification et refus de COROS.
 */
class TechLog(private val db: CoachDatabase) {
    suspend fun note(task: String, status: String, detail: String? = null, durationMs: Long = 0) {
        runCatchingCancellable {
            db.runLog().insert(RunLogEntity(task = task, status = status, detail = detail?.let(::redact)?.take(500), durationMs = durationMs))
            db.runLog().prune(KEEP)
        }
    }

    companion object {
        const val KEEP = 300

        /** « SocketTimeoutException: timeout ← IOException: … » : classe et message de chaque cause (4 au plus). */
        fun describe(e: Throwable): String =
            generateSequence(e) { current -> current.cause?.takeIf { it !== current } }.take(4)
                .joinToString(" ← ") { "${it.javaClass.simpleName}: ${it.message.orEmpty().take(160)}".trimEnd(' ', ':') }

        private val SECRETS = listOf(
            Regex("""(?i)\bbearer\s+[\w\-.~+/=]+""") to "Bearer ***",
            Regex("""eyJ[\w-]+\.[\w-]+\.[\w-]*""") to "***",
            Regex("""(?i)\b(access[_-]?token|refresh[_-]?token|id[_-]?token|client[_-]?secret|code[_-]?verifier|api[_-]?key|password)("?\s*[=:]\s*"?)[\w\-.~+/]{4,}""") to "$1$2***",
            // Paramètres d'URL seulement : « code: 429 » ou « state = … » dans un message d'erreur restent lisibles.
            Regex("""(?i)([?&](?:code|state|key|token)=)[^&\s"']+""") to "$1***",
            Regex("""\b(sk|tp)-[\w-]{8,}""") to "$1-***",
            Regex("""AIza[\w-]{20,}""") to "***",
        )

        /** Masque ce qui ressemble à un jeton ou une clé (en-tête Bearer, JWT, champs OAuth, clés sk-/tp-/AIza). */
        fun redact(text: String): String = SECRETS.fold(text) { acc, (pattern, replacement) -> pattern.replace(acc, replacement) }
    }
}
