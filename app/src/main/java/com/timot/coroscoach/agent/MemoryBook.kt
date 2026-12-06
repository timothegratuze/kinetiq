package com.timot.coroscoach.agent

import com.timot.coroscoach.data.db.MemoryEntity
import java.text.Normalizer

/**
 * Mémoire du coach : notes durables seulement, numérotées 1, 2, 3… dans l'ordre d'ajout (les numéros se resserrent
 * après une suppression), sans doublon, plafonnée à [MAX] notes pour rester utile et légère dans chaque requête.
 */
object MemoryBook {
    const val MAX = 40

    /** Notes avec leur numéro affiché (1 = la plus ancienne). */
    fun numbered(all: List<MemoryEntity>): List<Pair<Int, MemoryEntity>> =
        all.sortedBy { it.id }.mapIndexed { i, m -> (i + 1) to m }

    /** Note correspondant au numéro affiché. */
    fun byNumber(all: List<MemoryEntity>, number: Int): MemoryEntity? = numbered(all).firstOrNull { it.first == number }?.second

    private fun normalize(text: String): String =
        plainText(text).replace(NOT_ALNUM, "") // sans espaces ni ponctuation : « 8h » = « 8 h »

    private val NOT_ALNUM = Regex("""[^a-z0-9]+""")

    /** Note déjà présente (même texte, ou l'une contient l'autre), avec son numéro. */
    fun duplicate(all: List<MemoryEntity>, note: String): Pair<Int, MemoryEntity>? {
        val n = normalize(note)
        if (n.isEmpty()) return null
        return numbered(all).firstOrNull { (_, m) ->
            val o = normalize(m.text)
            o == n || (o.length >= 12 && n.contains(o)) || (n.length >= 12 && o.contains(n))
        }
    }

    /** Bloc du contexte : les [MAX] dernières notes, avec leur numéro. */
    fun describe(all: List<MemoryEntity>): String = numbered(all).takeLast(MAX).joinToString("\n") { (n, m) -> "- [#$n] ${m.text}" }
}
