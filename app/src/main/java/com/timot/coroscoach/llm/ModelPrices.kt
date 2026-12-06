package com.timot.coroscoach.llm

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Prix publics des modèles texte, en $ par million de jetons (tarif payant standard, prompts ≤ 200 k).
 * Relevés le 14/10/2026 : ai.google.dev/gemini-api/docs/pricing pour Gemini, sources tierces (LiteLLM)
 * pour MiMo. Famille Gemini 4 complétée le 19/11/2026 (page de prix de Google, recoupée avec Artificial Analysis) :
 * Carbon au tarif de lancement d'Argon jusqu'au 30/11, Neon et Hydrogen sans changement annoncé.
 * L'API ne renvoie pas les prix : la table est à tenir à jour.
 */
object ModelPrices {
    data class Price(
        val input: Double,
        val output: Double,
        /** Nouveau tarif (entrée, sortie) à partir de [changesOn], ex. fin d'un prix de lancement. */
        val next: Pair<Double, Double>? = null,
        val changesOn: LocalDate? = null,
        val freeTier: Boolean = true,
    ) {
        fun at(date: LocalDate): Pair<Double, Double> =
            if (next != null && changesOn != null && !date.isBefore(changesOn)) next else input to output
    }

    const val CHECKED_ON = "19/11/2026"

    private val PRICES = mapOf(
        "gemini-4-argon" to Price(2.00, 10.00, 4.00 to 20.00, LocalDate.of(2026, 12, 1), freeTier = false),
        "gemini-4-carbon" to Price(2.00, 10.00, 4.00 to 20.00, LocalDate.of(2026, 12, 1), freeTier = false),
        "gemini-4-neon" to Price(3.00, 15.00, freeTier = false),
        "gemini-4-hydrogen" to Price(1.50, 7.50),
        "gemini-3.8-flash" to Price(0.75, 3.75, 1.50 to 7.50, LocalDate.of(2027, 1, 1)),
        "gemini-3.6-flash" to Price(0.75, 3.75, 1.50 to 7.50, LocalDate.of(2027, 1, 1)),
        "gemini-3.5-flash-lite" to Price(0.30, 2.50),
        "gemini-3.1-flash-lite" to Price(0.25, 1.50),
        "gemini-3.1-pro-preview" to Price(2.00, 12.00, freeTier = false),
        "gemini-3.1-pro-preview-customtools" to Price(2.00, 12.00, freeTier = false),
        "gemini-3-flash-preview" to Price(0.50, 3.00),
        "gemini-2.5-pro" to Price(1.25, 10.00),
        "gemini-2.5-flash" to Price(0.30, 2.50),
        "gemini-2.5-flash-lite" to Price(0.10, 0.40),
        "mimo-v2.6-flash" to Price(0.14, 0.28),
        "mimo-v2.6-pro" to Price(0.435, 0.87),
    )

    /** Modèles hors sujet pour un coach texte : image, audio, vidéo, embeddings… */
    private val NON_TEXT = listOf(
        "embedding", "image", "imagen", "veo", "tts", "audio", "live", "robotics", "aqa", "lyria", "music", "speech", "translate", "banana",
        "transcribe", "computer-use",
    )

    /** Appel type pour comparer les coûts : 20 k jetons en entrée, 2 k en sortie (réflexion comprise). */
    const val TYPICAL_IN = 20_000
    const val TYPICAL_OUT = 2_000

    fun of(model: String): Price? {
        val id = model.removePrefix("models/").lowercase()
        return PRICES[id] ?: PRICES[id.replace(Regex("""-\d{3}$"""), "")]
    }

    fun isText(model: String): Boolean {
        val id = model.lowercase()
        return (id.startsWith("gemini") || id.startsWith("mimo")) && NON_TEXT.none { it in id }
    }

    fun typicalCost(price: Price, date: LocalDate): Double {
        val (i, o) = price.at(date)
        return (TYPICAL_IN * i + TYPICAL_OUT * o) / 1_000_000
    }

    private val DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy")
    private fun money(v: Double) = String.format(Locale.FRANCE, if (v < 0.1) "%.3f" else "%.2f", v)

    fun label(price: Price, date: LocalDate): String {
        val (i, o) = price.at(date)
        return buildString {
            append("${money(i)} / ${money(o)} $")
            val next = price.next
            val on = price.changesOn
            if (next != null && on != null && date.isBefore(on)) append(" (${money(next.first)} / ${money(next.second)} $ dès le ${on.format(DATE)})")
            if (!price.freeTier) append(", sans palier gratuit")
        }
    }

    /**
     * Compte rendu du test : modèles de la configuration (réponse réelle, modèle servi, prix, coût d'un appel
     * type), puis modèles texte de la clé triés par prix. Un appel absent de [probes] (ou [available] null)
     * est encore en cours : le compte rendu se complète au fil des réponses.
     */
    fun report(
        available: Result<List<String>>?,
        configured: List<Pair<String, String>>,
        probes: Map<String, Result<RoutingLlmProvider.Probe>>,
        date: LocalDate,
    ): String = buildString {
        appendLine("Ta configuration :")
        configured.forEach { (role, model) ->
            val probe = probes[model]
            val served = probe?.getOrNull()?.servedModel?.takeIf { it.isNotBlank() && it != model }
            val price = of(served ?: model) ?: of(model)
            val line = probe?.fold(
                onSuccess = { p -> "✓ $role · $model" + (served?.let { " (→ $it)" } ?: "") + " · répond en ${String.format(Locale.FRANCE, "%.1f", p.ms / 1000.0)} s" },
                onFailure = { "✗ $role · $model : ${it.message.orEmpty().take(200)}" },
            ) ?: "… $role · $model : test en cours" + if (role == "approfondi") " (jusqu'à 2 min)" else ""
            append(line)
            if (price != null) {
                append(" · ${label(price, date)} · ≈ ${money(typicalCost(price, date))} $ l'appel type")
            } else if (probe?.isSuccess == true) {
                append(if (model.endsWith("-latest")) " · alias : modèle visé non communiqué, prix inconnu" else " · prix non référencé")
            }
            appendLine()
        }
        appendLine()
        if (available == null) appendLine("Liste des modèles : en cours…")
        available?.fold(
            onSuccess = { models ->
                val text = models.filter { isText(it) }.distinct()
                val (priced, unpriced) = text.partition { of(it) != null }
                val (aliases, others) = unpriced.partition { it.endsWith("-latest") }
                appendLine("Modèles texte de ta clé (${text.size} sur ${models.size}), $ par million de jetons entrée / sortie, tarif payant au $CHECKED_ON :")
                priced.sortedBy { of(it)!!.at(date).first }.forEach { appendLine("• $it — ${label(of(it)!!, date)}") }
                if (aliases.isNotEmpty()) appendLine("Alias (prix du modèle visé, voir ci-dessus) : ${aliases.sorted().joinToString()}")
                if (others.isNotEmpty()) appendLine("Sans prix référencé : ${others.sorted().take(15).joinToString()}" + if (others.size > 15) "…" else "")
            },
            onFailure = { appendLine("Liste des modèles indisponible : ${it.message.orEmpty().take(200)}") },
        )
        append("Appel type = ${TYPICAL_IN / 1000} k jetons en entrée + ${TYPICAL_OUT / 1000} k en sortie, réflexion comprise.")
    }
}
