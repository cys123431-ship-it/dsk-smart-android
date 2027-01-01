package com.dskapp.ui.components

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle

/** Emphasis inside emphasis deeper than this is shown as plain text. */
private const val MAX_DEPTH = 4

/**
 * Converts inline markdown to an [AnnotatedString]: **bold**, *italic*, `code`,
 * ~~strike~~ and [links](url) (links are shown underlined but not clickable, since the
 * model's URLs are often placeholders).
 *
 * Implemented as a small scanner rather than regex-replace so nested emphasis and the
 * "no matches inside code spans" rule behave predictably. Plain text is appended in runs and
 * nothing is copied per character: this runs again for every update of a streamed answer.
 */
internal fun inlineAnnotated(raw: String): AnnotatedString = buildAnnotatedString { appendInline(raw, 0) }

private fun AnnotatedString.Builder.appendInline(raw: String, depth: Int) {
    var index = 0
    var plainFrom = 0
    // Markers known to have no partner further on, so an unmatched one is searched for once.
    val unmatched = HashSet<String>()

    fun flush(until: Int) {
        if (until > plainFrom) append(raw, plainFrom, until)
    }

    fun closing(marker: String, from: Int): Int {
        if (marker in unmatched) return -1
        var at = raw.indexOf(marker, from)
        // An underscore inside a word (snake_case) is not emphasis.
        while (at >= 0 && marker[0] == '_' && raw.getOrNull(at + marker.length)?.isLetterOrDigit() == true) {
            at = raw.indexOf(marker, at + marker.length)
        }
        if (at < 0) unmatched += marker
        return at
    }

    while (index < raw.length) {
        val marker = when (raw[index]) {
            '`' -> "`"
            '*' -> if (raw.startsWith("**", index)) "**" else "*"
            '_' -> if (raw.startsWith("__", index)) "__" else "_"
            '~' -> if (raw.startsWith("~~", index)) "~~" else null
            '[' -> "["
            else -> null
        }
        if (marker == null) {
            index++
            continue
        }

        if (marker == "[") {
            val closeBracket = closing("]", index)
            val closeParen = if (closeBracket > 0 && raw.getOrNull(closeBracket + 1) == '(') {
                matchingParen(raw, closeBracket + 1)
            } else {
                -1
            }
            if (closeParen < 0) {
                index++
                continue
            }
            flush(index)
            withStyle(SpanStyle(textDecoration = TextDecoration.Underline, fontWeight = FontWeight.Medium)) {
                append(raw, index + 1, closeBracket)
            }
            index = closeParen + 1
            plainFrom = index
            continue
        }

        val insideWord = marker[0] == '_' && raw.getOrNull(index - 1)?.isLetterOrDigit() == true
        val start = index + marker.length
        // "2 * 3 * 4" is a calculation, not emphasis.
        val loose = marker != "`" && raw.getOrNull(start)?.isWhitespace() == true
        val end = if (insideWord || loose) -1 else closing(marker, start)
        if (end <= start) {
            index = start
            continue
        }
        flush(index)
        val style = when (marker) {
            "`" -> SpanStyle(fontFamily = FontFamily.Monospace)
            "**", "__" -> SpanStyle(fontWeight = FontWeight.Bold)
            "~~" -> SpanStyle(textDecoration = TextDecoration.LineThrough)
            else -> SpanStyle(fontStyle = FontStyle.Italic)
        }
        withStyle(style) {
            // Code is literal; other spans may hold further emphasis.
            if (marker == "`" || depth >= MAX_DEPTH) append(raw, start, end) else appendInline(raw.substring(start, end), depth + 1)
        }
        index = end + marker.length
        plainFrom = index
    }
    flush(raw.length)
}

/** Index of the parenthesis closing the one at [open], so URLs may contain pairs of them. */
private fun matchingParen(raw: String, open: Int): Int {
    var depth = 0
    for (i in open until raw.length) {
        when (raw[i]) {
            '(' -> depth++
            ')' -> if (--depth == 0) return i
            '\n' -> return -1
        }
    }
    return -1
}
