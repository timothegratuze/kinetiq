package com.timot.coroscoach.llm

import java.net.URI

/**
 * URL de base d'un fournisseur LLM, saisie à la main dans les Réglages : la clé API part vers cet hôte. Exige https et
 * un hôte, sans identifiants ni paramètres. Le fournisseur se reconnaît à l'hôte analysé, jamais à une sous-chaîne
 * (`https://autre.example/generativelanguage.googleapis.com` n'est pas Gemini).
 */
object LlmUrl {
    const val GEMINI_HOST = "generativelanguage.googleapis.com"
    private const val MIMO_DOMAIN = "xiaomimimo.com"

    /** Pourquoi l'URL est inutilisable, ou null si elle convient. */
    fun problem(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return "URL vide"
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return "URL illisible"
        return when {
            !uri.scheme.equals("https", ignoreCase = true) -> "https:// obligatoire, la clé API ne part pas en clair"
            uri.host.isNullOrBlank() -> "hôte manquant ou illisible"
            uri.rawUserInfo != null -> "identifiants dans l'URL refusés"
            uri.rawQuery != null || uri.rawFragment != null -> "paramètres (?…, #…) refusés"
            else -> null
        }
    }

    /** Hôte en minuscules d'une URL utilisable, sinon null. */
    fun host(url: String): String? = if (problem(url) != null) null else URI(url.trim()).host.lowercase()

    fun isGemini(url: String): Boolean = host(url) == GEMINI_HOST

    fun isMimo(url: String): Boolean = host(url)?.let { it == MIMO_DOMAIN || it.endsWith(".$MIMO_DOMAIN") } == true
}
