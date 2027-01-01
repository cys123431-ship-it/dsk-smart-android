package com.dskapp.data.export

/**
 * Parses the markdown the assistant emits into [MdBlock]s.
 *
 * This is intentionally not a full CommonMark implementation: it handles headings, bullets,
 * numbered lists, fenced code, pipe tables, quotes and horizontal rules, which is what the
 * system prompt asks the model to produce. Anything else becomes a paragraph.
 */
object MarkdownParser {

    private val headingRegex = Regex("^(#{1,6})\\s+(.*)$")
    private val bulletRegex = Regex("^(\\s*)[-*+]\\s+(.*)$")
    private val orderedRegex = Regex("^(\\s*)(\\d{1,9})[.)]\\s+(.*)$")
    private val taskRegex = Regex("^\\[([ xX])]\\s+")
    // Three or more of the same marker, optionally spaced ("---", "* * *"). A back-reference
    // cannot appear inside a character class, so the repetition is spelled out as a group.
    private val ruleRegex = Regex("^\\s*([-*_])(?:\\s*\\1){2,}\\s*$")
    private val tableSeparatorRegex = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$")

    private val imageRegex = Regex("^\\s*!\\[([^\\]]*)]\\(([^)]*)\\)\\s*$")

    /** Prefix of picture targets written by the app; the rest is a file name in the library folder. */
    const val LOCAL_IMAGE = "dsk-image:"

    fun parse(markdown: String): List<MdBlock> = blocks(joinFormulas(markdown)).map { block ->
        when (block) {
            is MdBlock.Heading -> block.copy(text = MathText.inText(block.text))
            is MdBlock.Paragraph -> block.copy(text = MathText.inText(block.text))
            is MdBlock.Quote -> block.copy(text = MathText.inText(block.text))
            is MdBlock.Bullet -> block.copy(items = block.items.map(MathText::inText))
            is MdBlock.Table -> block.copy(header = block.header.map(MathText::inText), rows = block.rows.map { it.map(MathText::inText) })
            else -> block
        }
    }

    /** A formula over several lines becomes one line, so that it is not taken for a list or a rule. */
    private fun joinFormulas(markdown: String): String {
        if ("$$" !in markdown && "\\[" !in markdown) return markdown
        // Fenced code is at the odd positions.
        return markdown.split("```").mapIndexed { index, part ->
            if (index % 2 == 1) part else MULTILINE_FORMULA.replace(part) { it.value.replace('\n', ' ') }
        }.joinToString("```")
    }

    private val MULTILINE_FORMULA = Regex("\\$\\$[^$]+?\\$\\$|\\\\\\[.+?\\\\]", RegexOption.DOT_MATCHES_ALL)

    private fun blocks(markdown: String): List<MdBlock> {
        val blocks = mutableListOf<MdBlock>()
        val lines = markdown.replace("\r\n", "\n").split('\n')
        var index = 0

        while (index < lines.size) {
            val line = lines[index]

            when {
                line.isBlank() -> index++

                line.trimStart().startsWith("```") -> {
                    val language = line.trim().removePrefix("```").trim()
                    val code = StringBuilder()
                    index++
                    var closed = false
                    while (index < lines.size) {
                        if (lines[index].trimStart().startsWith("```")) {
                            closed = true
                            break
                        }
                        code.appendLine(lines[index])
                        index++
                    }
                    // An unclosed fence keeps every remaining line instead of dropping them.
                    if (closed) index++ // skip the closing fence
                    val body = code.toString().trimEnd()
                    val chart = if (language.equals("chart", ignoreCase = true)) ChartSpec.parse(body) else null
                    blocks += if (chart != null) MdBlock.Chart(chart) else MdBlock.Code(language, body)
                }

                headingRegex.matches(line) -> {
                    val match = headingRegex.find(line)!!
                    blocks += MdBlock.Heading(
                        level = match.groupValues[1].length,
                        text = match.groupValues[2].trim()
                    )
                    index++
                }

                imageRegex.matches(line) -> {
                    val (alt, target) = imageRegex.find(line)!!.destructured
                    // Only files the app itself drew: a path or link from a model is never opened.
                    blocks += MdBlock.Image(alt.trim(), target.takeIf { it.startsWith(LOCAL_IMAGE) }?.removePrefix(LOCAL_IMAGE))
                    index++
                }

                ruleRegex.matches(line) -> {
                    blocks += MdBlock.Rule
                    index++
                }

                line.trimStart().startsWith(">") -> {
                    val quote = StringBuilder()
                    while (index < lines.size && lines[index].trimStart().startsWith(">")) {
                        if (quote.isNotEmpty()) quote.append(' ')
                        quote.append(lines[index].trimStart().removePrefix(">").trim())
                        index++
                    }
                    blocks += MdBlock.Quote(quote.toString())
                }

                isTableStart(lines, index) -> {
                    val header = splitRow(lines[index])
                    index += 2
                    val rows = mutableListOf<List<String>>()
                    while (index < lines.size && lines[index].contains('|') && lines[index].isNotBlank()) {
                        rows += splitRow(lines[index])
                        index++
                    }
                    blocks += MdBlock.Table(header, rows)
                }

                listItem(line) != null -> {
                    val first = listItem(line)!!
                    val items = mutableListOf<String>()
                    var indent = first.indent
                    while (index < lines.size) {
                        val item = listItem(lines[index])
                        if (item != null && !ruleRegex.matches(lines[index])) {
                            if (item.ordered != first.ordered || level(item.indent) != level(first.indent)) break
                            items += item.text
                            indent = item.indent
                            index++
                        } else if (lines[index].isNotBlank() && lines[index].takeWhile { it == ' ' || it == '\t' }.length > indent && !endsParagraph(lines, index)) {
                            // An indented line without a marker goes on with the item above it.
                            items[items.lastIndex] = items.last() + " " + lines[index].trim()
                            index++
                        } else {
                            break
                        }
                    }
                    blocks += MdBlock.Bullet(items, first.ordered, first.number, level(first.indent))
                }

                else -> {
                    // Always consume the first line, then stop as soon as the next line starts
                    // another block, so a rule or table below cannot be swallowed as text.
                    val paragraph = StringBuilder(lines[index].trim())
                    index++
                    while (index < lines.size && !endsParagraph(lines, index)) {
                        paragraph.append(' ').append(lines[index].trim())
                        index++
                    }
                    blocks += MdBlock.Paragraph(paragraph.toString())
                }
            }
        }

        return blocks
    }

    private class ListItem(val indent: Int, val ordered: Boolean, val number: Int, val text: String)

    private fun listItem(line: String): ListItem? {
        orderedRegex.find(line)?.let { match ->
            val (indent, number, text) = match.destructured
            return ListItem(width(indent), true, number.toInt(), text.trim())
        }
        val (indent, text) = (bulletRegex.find(line) ?: return null).destructured
        val task = taskRegex.find(text)
        val shown = if (task == null) text.trim() else (if (task.groupValues[1].isBlank()) "☐ " else "☑ ") + text.substring(task.range.last + 1).trim()
        return ListItem(width(indent), false, 1, shown)
    }

    private fun width(indent: String): Int = indent.sumOf { (if (it == '\t') 4 else 1).toInt() }

    private fun level(indent: Int): Int = ((indent + 1) / 3).coerceAtMost(4)

    /** Strips inline markdown (bold/italic/code markers) for plain-text output targets. */
    fun stripInline(text: String): String = text
        .replace(Regex("\\*\\*(.+?)\\*\\*"), "$1")
        .replace(Regex("__(.+?)__"), "$1")
        .replace(Regex("(?<!\\*)\\*(?!\\*)(.+?)(?<!\\*)\\*(?!\\*)"), "$1")
        .replace(Regex("`([^`]+)`"), "$1")
        .replace(Regex("\\[([^]]+)]\\(([^)]+)\\)"), "$1")
        .trim()

    /**
     * True when the line at [index] cannot continue the paragraph above it.
     *
     * A rule or a table start ends the paragraph: without a blank line before it the marker
     * would otherwise be pasted into the text ("설명\n---" stays a rule, never text).
     */
    private fun endsParagraph(lines: List<String>, index: Int): Boolean {
        val line = lines[index]
        return line.isBlank() ||
            headingRegex.matches(line) ||
            bulletRegex.matches(line) ||
            orderedRegex.matches(line) ||
            line.trimStart().startsWith("```") ||
            line.trimStart().startsWith(">") ||
            ruleRegex.matches(line) ||
            imageRegex.matches(line) ||
            isTableStart(lines, index)
    }

    private fun isTableStart(lines: List<String>, index: Int): Boolean =
        index + 1 < lines.size &&
            lines[index].contains('|') &&
            tableSeparatorRegex.matches(lines[index + 1])

    private fun splitRow(line: String): List<String> =
        // "\\|" is a bar inside a cell. Only one bar is taken off each end: an empty first cell counts.
        line.trim().removePrefix("|").removeSuffix("|").replace("\\|", "\u0000").split('|').map { it.trim().replace('\u0000', '|').replace(Regex("<br\\s*/?>"), " ") }
}
