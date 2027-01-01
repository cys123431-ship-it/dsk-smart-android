package com.dskapp.data.audio

import java.util.Locale
import kotlin.math.roundToLong

data class Cue(val start: Double, val end: Double, val text: String, val speaker: String? = null)

object Subtitles {
    private val timestampRegex = Regex(
        """^(?:(\d+):)?(\d{1,3}):(\d{1,2})(?:[.,](\d{1,3}))?$"""
    )
    private val whitespaceRegex = Regex("""\s+""")
    /** WebVTT names the speaker in a tag: `<v Alice>Hello`. */
    private val voiceRegex = Regex("""<v(?:\.[^\s>]*)?\s+([^>]+)>""")
    private val markupRegex = Regex("""<[^>]*>""")
    private val speakerRegex = Regex("""^([^:\n]{0,40}):[ \t]?(.*)$""")

    fun srt(cues: List<Cue>): String = cues.mapIndexed { index, cue ->
        buildString {
            append(index + 1)
            append('\n')
            append(timestamp(cue.start, ','))
            append(" --> ")
            append(timestamp(cue.end, ','))
            append('\n')
            append(cueText(cue))
        }
    }.joinToString("\n\n")

    fun vtt(cues: List<Cue>): String {
        val body = cues.joinToString("\n\n") { cue ->
            buildString {
                append(timestamp(cue.start, '.'))
                append(" --> ")
                append(timestamp(cue.end, '.'))
                append('\n')
                append(cueText(cue))
            }
        }
        return if (body.isEmpty()) "WEBVTT" else "WEBVTT\n\n$body"
    }

    fun parse(text: String): List<Cue> {
        val lines = text.removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .split('\n')
        val result = mutableListOf<Cue>()
        var index = 0

        while (index < lines.size) {
            val times = parseTimingLine(lines[index])
            if (times == null) {
                index++
                continue
            }
            index++
            val body = mutableListOf<String>()
            while (index < lines.size && lines[index].isNotBlank()) {
                if (parseTimingLine(lines[index]) != null) break
                body.add(lines[index])
                index++
            }
            val clean = body.joinToString("\n") { markupRegex.replace(voiceRegex.replace(it, "$1: "), "") }.trim()
            val speakerMatch = speakerRegex.matchEntire(clean.substringBefore('\n'))
            if (speakerMatch == null) {
                result.add(Cue(times.first, times.second, clean))
            } else {
                val firstLineLength = clean.substringBefore('\n').length
                val remainder = clean.substring(firstLineLength)
                result.add(
                    Cue(
                        start = times.first,
                        end = times.second,
                        text = speakerMatch.groupValues[2] + remainder,
                        speaker = speakerMatch.groupValues[1]
                    )
                )
            }
        }
        return result
    }

    fun tidy(cues: List<Cue>, maxChars: Int = 42, maxSeconds: Double = 6.0): List<Cue> {
        require(maxChars > 0) { "한 줄의 글자 수는 0보다 커야 합니다." }
        require(maxSeconds.isFinite() && maxSeconds > 0.0) { "자막 길이는 0보다 커야 합니다." }

        val split = mutableListOf<Cue>()
        for (cue in cues) {
            val cleanText = cue.text.trim().replace(whitespaceRegex, " ")
            if (cleanText.isEmpty()) continue
            val start = cue.start.coerceAtLeast(0.0)
            val end = cue.end.coerceAtLeast(start)
            split.addAll(expandCue(Cue(start, end, cleanText, cue.speaker), maxChars, maxSeconds))
        }
        split.sortWith(compareBy<Cue> { it.start }.thenBy { it.end })

        for (index in 1 until split.size) {
            val previous = split[index - 1]
            val current = split[index]
            if (previous.end > current.start) {
                split[index - 1] = previous.copy(end = current.start)
            }
        }
        return split.map { cue ->
            cue.copy(text = wrapLines(cue.text, maxChars).joinToString("\n"))
        }
    }

    fun time(seconds: Double): String {
        val total = (seconds.coerceAtLeast(0.0) * 1000.0).roundToLong() / 1000L
        val hours = total / 3600L
        val minutes = total / 60L % 60L
        val remainingSeconds = total % 60L
        return if (hours > 0) {
            String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, remainingSeconds)
        } else {
            String.format(Locale.ROOT, "%d:%02d", total / 60L, remainingSeconds)
        }
    }

    fun shift(cues: List<Cue>, seconds: Double): List<Cue> = cues.mapNotNull { cue ->
        val end = cue.end + seconds
        if (end < 0.0) {
            null
        } else {
            cue.copy(start = (cue.start + seconds).coerceAtLeast(0.0), end = end)
        }
    }

    private fun cueText(cue: Cue): String = if (cue.speaker == null) {
        cue.text
    } else {
        "${cue.speaker}: ${cue.text}"
    }

    private fun timestamp(seconds: Double, separator: Char): String {
        val milliseconds = (seconds.coerceAtLeast(0.0) * 1000.0).roundToLong()
        val hours = milliseconds / 3_600_000L
        val minutes = milliseconds / 60_000L % 60L
        val wholeSeconds = milliseconds / 1000L % 60L
        val fraction = milliseconds % 1000L
        return String.format(
            Locale.ROOT,
            "%02d:%02d:%02d%c%03d",
            hours,
            minutes,
            wholeSeconds,
            separator,
            fraction
        )
    }

    private fun parseTimingLine(line: String): Pair<Double, Double>? {
        val arrow = line.indexOf("-->")
        if (arrow < 0) return null
        val startToken = line.substring(0, arrow).trim()
        val right = line.substring(arrow + 3).trim()
        if (right.isEmpty()) return null
        val endToken = right.split(whitespaceRegex, limit = 2)[0]
        val start = parseTimestamp(startToken) ?: return null
        val end = parseTimestamp(endToken) ?: return null
        return start to end
    }

    private fun parseTimestamp(value: String): Double? {
        val match = timestampRegex.matchEntire(value) ?: return null
        val hours = match.groupValues[1].toLongOrNull() ?: 0L
        val minutes = match.groupValues[2].toLongOrNull() ?: return null
        val seconds = match.groupValues[3].toLongOrNull() ?: return null
        val fractionText = match.groupValues[4]
        val milliseconds = if (fractionText.isEmpty()) {
            0L
        } else {
            (fractionText + "000").take(3).toLong()
        }
        return hours * 3600.0 + minutes * 60.0 + seconds + milliseconds / 1000.0
    }

    private fun expandCue(cue: Cue, maxChars: Int, maxSeconds: Double): List<Cue> {
        val duration = cue.end - cue.start
        val fitsText = wrapLines(cue.text, maxChars).size <= 2
        if (fitsText && duration <= maxSeconds + 1.0e-9) return listOf(cue)
        if (cue.text.length <= 1) {
            return listOf(cue.copy(end = minOf(cue.end, cue.start + maxSeconds)))
        }

        val capacity = maxChars * 2
        var splitAt = preferredSplit(cue.text, capacity, fitsText)
        var left = cue.text.substring(0, splitAt).trim()
        var right = cue.text.substring(splitAt).trim()
        if (left.isEmpty() || right.isEmpty()) {
            splitAt = (cue.text.length / 2).coerceIn(1, cue.text.length - 1)
            left = cue.text.substring(0, splitAt).trim()
            right = cue.text.substring(splitAt).trim()
        }
        if (left.isEmpty() || right.isEmpty()) {
            return listOf(cue.copy(end = minOf(cue.end, cue.start + maxSeconds)))
        }

        // Each piece receives time in proportion to its text length.
        val ratio = left.length.toDouble() / (left.length + right.length)
        val middle = cue.start + duration * ratio
        return expandCue(cue.copy(text = left, end = middle), maxChars, maxSeconds) +
            expandCue(cue.copy(text = right, start = middle), maxChars, maxSeconds)
    }

    private fun preferredSplit(text: String, capacity: Int, fitsText: Boolean): Int {
        val limit = if (text.length > capacity) {
            capacity.coerceAtMost(text.length - 1)
        } else {
            (text.length / 2).coerceAtLeast(1)
        }.coerceIn(1, text.length - 1)

        var best = -1
        var bestPriority = 0
        for (index in text.indices) {
            val character = text[index]
            val priority: Int
            val splitAt: Int
            when (character) {
                '.', '!', '?', '…' -> {
                    priority = 4
                    splitAt = index + 1
                }
                ',', ';' -> {
                    priority = 3
                    splitAt = index + 1
                }
                ' ', '\t' -> {
                    priority = 2
                    splitAt = index
                }
                else -> {
                    priority = 0
                    splitAt = -1
                }
            }
            if (priority > 0 && splitAt in 1..limit && priority >= bestPriority) {
                best = splitAt
                bestPriority = priority
            }
        }
        if (best > 0) return best
        if (fitsText) return limit

        val laterSpace = text.indices.firstOrNull {
            it > limit && it < text.length - 1 && text[it].isWhitespace()
        }
        return laterSpace ?: limit
    }

    private fun wrapLines(text: String, maxChars: Int): List<String> {
        if (text.isEmpty()) return emptyList()
        val lines = mutableListOf<String>()
        var remaining = text.trim()
        while (remaining.length > maxChars) {
            var splitAt = remaining.lastIndexOf(' ', maxChars.coerceAtMost(remaining.length - 1))
            if (splitAt <= 0) splitAt = maxChars
            lines.add(remaining.substring(0, splitAt).trimEnd())
            remaining = remaining.substring(splitAt).trimStart()
        }
        if (remaining.isNotEmpty()) lines.add(remaining)
        return lines
    }
}
