package com.dskapp.data.document

import com.dskapp.data.ai.ModelRouter

/** Picks the passages of a long source that belong to a topic. Runs on the phone, so nothing is sent or paid for it. */
object SourcePicker {

    private const val PASSAGE = 1_200

    fun isTooLong(text: String, maxTokens: Int): Boolean = ModelRouter.estimateTokens(text) > maxTokens

    /** [text] itself when it fits; otherwise the best passages in their original order, with "[…]" where text is left out. */
    fun pick(text: String, topic: String, maxTokens: Int): String {
        val total = ModelRouter.estimateTokens(text)
        if (total <= maxTokens) return text
        val passages = passages(text)
        val wanted = grams(topic)
        // Words that are everywhere in the source say nothing about a passage.
        val found = passages.map { passage -> grams(passage).filterTo(HashSet()) { it in wanted } }
        val spread = HashMap<String, Int>()
        found.forEach { set -> set.forEach { spread.merge(it, 1, Int::plus) } }
        val scores = found.map { set -> set.sumOf { 1.0 / spread.getValue(it) } }

        val room = (text.length.toLong() * maxTokens / total).toInt()
        val chosen = sortedSetOf<Int>()
        var used = 0
        fun take(index: Int) {
            if (index in passages.indices && index !in chosen && used + passages[index].length <= room) {
                chosen += index
                used += passages[index].length
            }
        }
        // The beginning names what the text is about.
        take(0)
        // Half for what matches the topic, the other half spread evenly, so that nothing is overlooked completely.
        for (index in passages.indices.sortedByDescending { scores[it] }) if (scores[index] > 0 && used < room / 2) take(index)
        val step = maxOf(1, passages.size * PASSAGE / maxOf(1, room - used))
        for (index in passages.indices step step) take(index)
        for (index in passages.indices) take(index)

        return buildString {
            var last = -1
            for (index in chosen) {
                if (index != last + 1) append("\n[… 생략 …]\n")
                append(passages[index])
                last = index
            }
            if (last != passages.lastIndex) append("\n[… 생략 …]")
        }
    }

    private fun passages(text: String): List<String> {
        val result = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            val limit = minOf(start + PASSAGE, text.length)
            val end = if (limit == text.length) limit else
                listOf("\n\n", "\n", ". ").firstNotNullOfOrNull { mark ->
                    (text.lastIndexOf(mark, limit - mark.length) + mark.length).takeIf { it > start + PASSAGE / 2 }
                } ?: limit
            result += text.substring(start, end)
            start = end
        }
        return result
    }

    /** Pairs of letters: Korean words change their endings, so whole words would rarely match. */
    private fun grams(text: String): Set<String> =
        Regex("[\\p{L}\\p{N}]{2,}").findAll(text.lowercase()).flatMap { it.value.windowedSequence(2) }.toHashSet()
}
