package com.timot.coroscoach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.timot.coroscoach.ui.theme.Space

/** Rendu Markdown minimal (titres, listes, gras, italique, code) suffisant pour les réponses du coach. */
@Composable
fun MarkdownText(markdown: String, modifier: Modifier = Modifier) {
    // Analysé une fois par texte : un défilement ou un nouveau message ne relit pas les réponses déjà affichées.
    val blocks = remember(markdown) { markdownBlocks(markdown) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Gap -> Spacer(Modifier.height(block.dp.dp))
                is MdBlock.Heading -> {
                    val style = when (block.level) {
                        1 -> MaterialTheme.typography.titleLarge
                        2 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    }
                    Text(block.text, style = style, modifier = Modifier.padding(top = Space.xs))
                }
                is MdBlock.Item -> Row(Modifier.padding(start = Space.m * block.indent)) {
                    Text("${block.marker} ", style = MaterialTheme.typography.bodyMedium)
                    Text(block.text, style = MaterialTheme.typography.bodyMedium)
                }
                is MdBlock.Paragraph -> Text(block.text, style = MaterialTheme.typography.bodyMedium)
                is MdBlock.Code -> Text(block.text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** Bloc d'un texte Markdown, déjà mis en forme. */
internal sealed interface MdBlock {
    data class Gap(val dp: Int) : MdBlock
    data class Heading(val level: Int, val text: AnnotatedString) : MdBlock
    data class Item(val marker: String, val text: AnnotatedString, val indent: Int) : MdBlock
    data class Paragraph(val text: AnnotatedString) : MdBlock
    data class Code(val text: String) : MdBlock
}

private val NUMBERED = Regex("""^\d+[.)] """)

/** Découpe le Markdown en blocs (une passe, sans Compose). */
internal fun markdownBlocks(markdown: String): List<MdBlock> = buildList {
    var inCode = false
    val code = StringBuilder()
    for (raw in markdown.lines()) {
        val line = raw.trimEnd()
        if (line.trimStart().startsWith("```")) {
            if (inCode) {
                add(MdBlock.Code(code.toString().trimEnd()))
                code.clear()
            }
            inCode = !inCode
            continue
        }
        if (inCode) {
            code.appendLine(line)
            continue
        }
        val trimmed = line.trimStart()
        val indent = ((line.length - trimmed.length) / 2).coerceAtMost(3)
        when {
            trimmed.isEmpty() -> add(MdBlock.Gap(4))
            trimmed.startsWith("#") -> {
                val level = trimmed.takeWhile { it == '#' }.length
                add(MdBlock.Heading(level, inline(trimmed.drop(level).trim())))
            }
            trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ") ->
                add(MdBlock.Item("•", inline(trimmed.drop(2)), indent))
            NUMBERED.containsMatchIn(trimmed) -> add(MdBlock.Item(trimmed.substringBefore(' '), inline(trimmed.substringAfter(' ')), indent))
            trimmed == "---" || trimmed == "***" -> add(MdBlock.Gap(6))
            else -> add(MdBlock.Paragraph(inline(trimmed)))
        }
    }
    if (inCode && code.isNotEmpty()) add(MdBlock.Code(code.toString().trimEnd()))
}

private val INLINE = Regex("""\*\*(.+?)\*\*|__(.+?)__|`([^`]+)`|\*(?!\s)(.+?)\*|(?<!\w)_(?!\s)(.+?)_(?!\w)""")

internal fun inline(text: String): AnnotatedString = buildAnnotatedString {
    var last = 0
    for (match in INLINE.findAll(text)) {
        append(text.substring(last, match.range.first))
        val g = match.groupValues
        when {
            g[1].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(g[1]) }
            g[2].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(g[2]) }
            g[3].isNotEmpty() -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(g[3]) }
            g[4].isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(g[4]) }
            g[5].isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(g[5]) }
        }
        last = match.range.last + 1
    }
    append(text.substring(last))
}
