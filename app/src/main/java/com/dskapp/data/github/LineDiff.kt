package com.dskapp.data.github

/** A line of a comparison. Line numbers start at 1; null on the side that lacks the line. */
data class DiffLine(val kind: Kind, val text: String, val oldNumber: Int?, val newNumber: Int?) {
    enum class Kind { SAME, ADDED, REMOVED }
}

/** Changes close to each other, with a few unchanged lines around them. */
data class DiffHunk(val lines: List<DiffLine>)

/** Compares two texts line by line, and applies only the parts the user chose. */
object LineDiff {

    private const val CONTEXT = 3
    private const val MAX_CELLS = 16_000_000L

    fun lines(old: String, new: String): List<DiffLine> {
        val a = split(old)
        val b = split(new)
        var start = 0
        while (start < a.size && start < b.size && a[start] == b[start]) start++
        var endA = a.size
        var endB = b.size
        while (endA > start && endB > start && a[endA - 1] == b[endB - 1]) {
            endA--
            endB--
        }
        return buildList {
            for (i in 0 until start) add(DiffLine(DiffLine.Kind.SAME, a[i], i + 1, i + 1))
            middle(a, b, start, endA, endB, this)
            for (i in endA until a.size) add(DiffLine(DiffLine.Kind.SAME, a[i], i + 1, i - endA + endB + 1))
        }
    }

    private fun middle(a: List<String>, b: List<String>, start: Int, endA: Int, endB: Int, out: MutableList<DiffLine>) {
        val n = endA - start
        val m = endB - start
        // A rewritten huge file: comparing every pair would not fit in a phone's memory.
        if (n.toLong() * m > MAX_CELLS) {
            for (i in start until endA) out.add(DiffLine(DiffLine.Kind.REMOVED, a[i], i + 1, null))
            for (j in start until endB) out.add(DiffLine(DiffLine.Kind.ADDED, b[j], null, j + 1))
            return
        }
        // Longest common subsequence, filled from the end so it can be read forwards.
        val width = m + 1
        val common = IntArray((n + 1) * width)
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
            common[i * width + j] = if (a[start + i] == b[start + j]) {
                common[(i + 1) * width + j + 1] + 1
            } else {
                maxOf(common[(i + 1) * width + j], common[i * width + j + 1])
            }
        }
        var i = 0
        var j = 0
        while (i < n || j < m) {
            when {
                i < n && j < m && a[start + i] == b[start + j] -> {
                    out.add(DiffLine(DiffLine.Kind.SAME, a[start + i], start + i + 1, start + j + 1))
                    i++
                    j++
                }
                i < n && (j == m || common[(i + 1) * width + j] >= common[i * width + j + 1]) -> {
                    out.add(DiffLine(DiffLine.Kind.REMOVED, a[start + i], start + i + 1, null))
                    i++
                }
                else -> {
                    out.add(DiffLine(DiffLine.Kind.ADDED, b[start + j], null, start + j + 1))
                    j++
                }
            }
        }
    }

    fun hunks(old: String, new: String): List<DiffHunk> {
        val all = lines(old, new)
        return group(all).map { (from, to) -> DiffHunk(all.subList(from, to)) }
    }

    /** Ranges of [all] that belong together. */
    private fun group(all: List<DiffLine>): List<Pair<Int, Int>> {
        val ranges = mutableListOf<Pair<Int, Int>>()
        all.forEachIndexed { index, line ->
            if (line.kind == DiffLine.Kind.SAME) return@forEachIndexed
            val from = maxOf(0, index - CONTEXT)
            val to = minOf(all.size, index + CONTEXT + 1)
            val last = ranges.lastOrNull()
            if (last != null && from <= last.second) ranges[ranges.lastIndex] = last.first to to else ranges += from to to
        }
        return ranges
    }

    /** The text with only the hunks in [chosen] changed; the others stay as they were. */
    fun apply(old: String, new: String, chosen: Set<Int>): String {
        val all = lines(old, new)
        val ranges = group(all)
        if (chosen.containsAll(ranges.indices.toList())) return new
        if (chosen.isEmpty()) return old
        val kept = ArrayList<String>(all.size)
        all.forEachIndexed { index, line ->
            val hunk = ranges.indexOfFirst { index >= it.first && index < it.second }
            val take = hunk in chosen
            when (line.kind) {
                DiffLine.Kind.SAME -> kept += line.text
                DiffLine.Kind.ADDED -> if (take) kept += line.text
                DiffLine.Kind.REMOVED -> if (!take) kept += line.text
            }
        }
        return kept.joinToString("\n")
    }

    // The end of the last line is a line of its own ("a\n" is "a", ""), so a missing final
    // newline shows up as a change and survives apply().
    private fun split(text: String): List<String> = if (text.isEmpty()) emptyList() else text.split('\n')
}
