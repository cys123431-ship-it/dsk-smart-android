package com.dskapp.data.document

import com.dskapp.data.work.WorkStep

/** Finds gaps, repetitions and cut-off text without asking a model. */
object DocumentChecker {

    fun check(steps: List<WorkStep>, wantedLength: Int?): List<DocumentOutline.Problem> = buildList {
        val perSection = wantedLength?.let { it / steps.size.coerceAtLeast(1) }
        val seen = HashMap<String, Int>()
        steps.forEachIndexed { index, step ->
            val text = step.result.trim()
            if (text.isEmpty()) {
                add(DocumentOutline.Problem(index, "본문이 비어 있습니다."))
                return@forEachIndexed
            }
            if (perSection != null && text.length < perSection * TOO_SHORT) {
                add(DocumentOutline.Problem(index, "분량이 ${text.length}자로 목표(약 ${perSection}자)보다 많이 짧습니다."))
            }
            if (FENCE.findAll(text).count() % 2 == 1) {
                add(DocumentOutline.Problem(index, "코드나 표 묶음이 닫히지 않은 채 끝났습니다."))
            } else if (endsMidSentence(text)) {
                add(DocumentOutline.Problem(index, "글이 문장 중간에서 끊겼습니다: …${text.takeLast(30)}"))
            }
            missingNumbers(text).takeIf { it.isNotEmpty() }?.let {
                add(DocumentOutline.Problem(index, "번호가 건너뛰었습니다: ${it.take(10).joinToString(", ")}번이 없습니다."))
            }
            for (paragraph in paragraphs(text)) {
                val first = seen.putIfAbsent(paragraph, index) ?: continue
                val where = if (first == index) "같은 장 안" else "${first + 1}장 \"${steps[first].title}\""
                add(DocumentOutline.Problem(index, "$where 에 있는 문단이 되풀이됩니다: ${paragraph.take(40)}…"))
            }
        }
    }.distinct()

    /** Numbers missing between the first and last item of a long "1. 2. 3." run. */
    fun missingNumbers(text: String): List<Int> {
        val outsideCode = text.split(FENCE).filterIndexed { i, _ -> i % 2 == 0 }.joinToString("\n")
        val numbers = ITEM.findAll(outsideCode).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
        // Lists that start over several times are separate lists, not one with gaps.
        if (numbers.size < MIN_RUN || numbers.zipWithNext().any { (a, b) -> b <= a }) return emptyList()
        val present = numbers.toHashSet()
        return (numbers.first()..numbers.last()).filterNot { it in present }.takeIf { it.size <= numbers.size }.orEmpty()
    }

    private fun paragraphs(text: String): List<String> = text.split(Regex("\\n\\s*\\n"))
        .map { it.replace(Regex("\\s+"), " ").trim() }
        .filter { it.length >= MIN_PARAGRAPH && !it.startsWith("|") && !it.startsWith("```") }

    private fun endsMidSentence(text: String): Boolean {
        val last = text.lines().last { it.isNotBlank() }.trim()
        // Headings, list items and table rows often end without punctuation.
        if (last.length < 20 || last.startsWith("#") || last.startsWith("|") || last.startsWith("-") ||
            last.startsWith("*") || last.startsWith("!") || ITEM.containsMatchIn(last)
        ) return false
        val end = last.trimEnd('*', '_', '`', ' ').lastOrNull() ?: return false
        return end == ',' || end == '(' || end == '·' || (end in '가'..'힣' && PARTICLE.containsMatchIn(last))
    }

    private val FENCE = Regex("(?m)^\\s*```")
    private val ITEM = Regex("(?m)^\\s*(?:#+\\s*|\\*\\*)?(?:문제\\s*)?(\\d{1,4})[.)번]\\s")
    private val PARTICLE = Regex("(?:은|는|을|를|의|와|과|에서|으로|하고|하며|하여|그리고|또는|및)[*_`]*$")
    private const val TOO_SHORT = 0.4
    private const val MIN_PARAGRAPH = 80
    private const val MIN_RUN = 5
}
