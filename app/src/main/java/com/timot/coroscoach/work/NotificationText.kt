package com.timot.coroscoach.work

/**
 * Texte déplié des notifications : Android limite sa hauteur (HyperOS encore plus, et les boutons d'action en
 * prennent), donc au-delà la fin disparaît sans signe. On garde les lignes les plus utiles, dans l'ordre donné, et
 * « Détail dans l'app. » dit qu'il y a une suite.
 */
object NotificationText {
    /** Environ 7 lignes affichées à 40 caractères : ce qu'HyperOS montre avec 3 boutons. */
    const val MAX_LINES = 6
    const val MAX_CHARS = 280
    const val MORE = "Détail dans l'app."

    /** En dessous, une ligne coupée n'apporte plus rien : on s'arrête. */
    private const val MIN_PIECE = 24

    private val HEADING = Regex("""^#{1,6}\s*""")
    private val BULLET = Regex("""^[-*+]\s+""")
    private val LINK = Regex("""\[([^\]]+)]\([^)]*\)""")
    private val RULE = Regex("""^[-*_]{3,}$""")

    /** Réponse du coach en Markdown → texte simple : sans titres, gras, liens ni lignes vides ; puces « • ». */
    fun plain(markdown: String): String = markdown.lineSequence()
        .map { it.trim() }
        .filterNot { it.isEmpty() || RULE.matches(it) }
        .map { line ->
            LINK.replace(BULLET.replace(HEADING.replace(line, ""), "• ")) { it.groupValues[1] }
                .replace("**", "")
                .replace("__", "")
                .replace("`", "")
                .trim()
        }
        .filter { it.isNotEmpty() }
        .joinToString("\n")

    /** Première ligne utile d'une réponse en Markdown (résumé d'une notification ou d'une carte). */
    fun firstLine(markdown: String): String = plain(markdown).lineSequence().firstOrNull() ?: markdown.trim()

    fun fits(lines: List<String>, maxLines: Int = MAX_LINES, maxChars: Int = MAX_CHARS): Boolean {
        val clean = clean(lines)
        return clean.size <= maxLines && clean.sumOf { it.length } + (clean.size - 1).coerceAtLeast(0) <= maxChars
    }

    /**
     * Lignes gardées par ordre de priorité ([lines] : la plus importante d'abord) tant qu'elles tiennent dans
     * [maxLines] lignes et [maxChars] caractères. Une ligne trop longue est coupée au mot (« … ») ; s'il a fallu
     * couper ou retirer, [MORE] termine le texte.
     */
    fun fit(lines: List<String>, maxLines: Int = MAX_LINES, maxChars: Int = MAX_CHARS): String {
        val clean = clean(lines)
        if (fits(clean, maxLines, maxChars)) return clean.joinToString("\n")
        val budget = maxChars - MORE.length - 1
        val kept = mutableListOf<String>()
        var used = 0
        for (line in clean) {
            if (kept.size >= maxLines - 1) break
            val room = budget - used - kept.size
            if (line.length <= room) {
                kept += line
                used += line.length
                continue
            }
            if (room >= MIN_PIECE) kept += cut(line, room)
            break
        }
        return (kept + MORE).joinToString("\n")
    }

    /** Une seule chaîne (plusieurs lignes) : même règle, lignes dans l'ordre. */
    fun fit(text: String): String = fit(listOf(text))

    private fun clean(lines: List<String>): List<String> =
        lines.flatMap { it.lines() }.map { it.trim() }.filter { it.isNotEmpty() }

    private fun cut(line: String, room: Int): String {
        val head = line.take(room - 1)
        val atWord = head.substringBeforeLast(' ', head).trimEnd(' ', ',', ';', ':', '·', '—', '-')
        return "$atWord…"
    }
}
