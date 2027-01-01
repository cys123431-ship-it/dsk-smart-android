package com.dskapp.data.ai

/** Goes on with an answer that was cut off. Servers cannot resume a stream, so the app asks again. */
object Continuation {

    const val MAX_ROUNDS = 5

    private const val WINDOW = 2000

    /** Shorter matches are usually chance (", 그리고 "), not repeated text. */
    private const val MIN_OVERLAP = 8

    val PROMPT: String = """
        바로 앞의 네 답변이 중간에 끊겼다. 끊긴 바로 다음 글자부터 이어서 써라.
        이미 쓴 내용을 다시 쓰지 말고, 사과나 인사나 설명을 덧붙이지 말고, 처음부터 다시 시작하지도 마라.
        같은 언어와 같은 형식을 유지해라. 코드 블록 안에서 끊겼으면 ``` 를 새로 열지 말고 코드의 다음 글자부터 써라.
        남은 내용이 없으면 아무것도 쓰지 마라.
    """.trimIndent()

    fun shouldContinue(stop: StopReason, rounds: Int, answer: String): Boolean =
        (stop == StopReason.LENGTH || stop == StopReason.INTERRUPTED) &&
            rounds < MAX_ROUNDS && answer.isNotBlank()

    /** Joins two parts; text repeated at the seam is kept once. */
    fun merge(previous: String, next: String): String {
        if (next.isBlank()) return previous
        if (previous.isBlank()) return next

        val lead = next.indexOfFirst { !it.isWhitespace() }
        val overlap = overlap(previous, next, lead)
        if (overlap > 0) return previous + next.substring(lead + overlap)

        // The model often reopens the fence it was cut off in; that would end the code block.
        if (next.startsWith("```", lead) && insideFence(previous)) {
            val lineEnd = next.indexOf('\n', lead)
            if (closesFence(next, lead, lineEnd)) {
                return if (previous.endsWith('\n')) previous + next.substring(lead) else previous + "\n" + next.substring(lead)
            }
            // While streaming, the rest of the opener line may not have arrived yet.
            if (lineEnd < 0) return previous
            val body = next.substring(lineEnd + 1)
            val again = overlap(previous, body, 0)
            return previous + (if (previous.endsWith('\n') || again > 0) "" else "\n") + body.substring(again)
        }
        return previous + next
    }

    /** Longest suffix of [previous] that [next] repeats from [from] on (prefix function, linear). */
    private fun overlap(previous: String, next: String, from: Int): Int {
        val head = next.substring(from, minOf(next.length, from + WINDOW))
        if (head.length < MIN_OVERLAP) return 0
        val tail = previous.takeLast(WINDOW)

        val fail = IntArray(head.length)
        for (i in 1 until head.length) {
            var k = fail[i - 1]
            while (k > 0 && head[i] != head[k]) k = fail[k - 1]
            fail[i] = if (head[i] == head[k]) k + 1 else 0
        }
        var matched = 0
        for (c in tail) {
            if (matched == head.length) matched = fail[matched - 1]
            while (matched > 0 && c != head[matched]) matched = fail[matched - 1]
            if (c == head[matched]) matched++
        }
        return if (matched >= MIN_OVERLAP) matched else 0
    }

    /**
     * A bare ``` either ends the open block or opens it again. Reopened blocks are closed later,
     * so then the fences of [next] come in pairs; a fence with a language always opens.
     */
    private fun closesFence(next: String, lead: Int, lineEnd: Int): Boolean {
        val firstLine = if (lineEnd < 0) next.substring(lead) else next.substring(lead, lineEnd)
        return firstLine.trim() == "```" && insideFence(next)
    }

    private fun insideFence(text: String): Boolean =
        text.lineSequence().count { it.trimStart().startsWith("```") } % 2 == 1
}
