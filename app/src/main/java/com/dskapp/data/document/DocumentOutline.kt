package com.dskapp.data.document

import com.dskapp.data.work.WorkStep
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** Reads the model's outline and review answers; models wrap JSON in prose or fences. */
object DocumentOutline {

    data class Outline(val title: String, val steps: List<WorkStep>)
    data class Problem(val section: Int, val text: String)

    private val json = Json { isLenient = true; ignoreUnknownKeys = true }
    private val NUMBERING = Regex("^(?:제?\\s*\\d+\\s*[.)장절]\\s*|[IVX]+\\.\\s+)+")

    fun parse(answer: String): Outline? {
        val root = jsonObject(answer)
        if (root != null) {
            val steps = (root["sections"] as? JsonArray).orEmpty().mapNotNull { entry ->
                when (entry) {
                    is JsonObject -> text(entry["title"])?.let { WorkStep(clean(it), text(entry["brief"]).orEmpty()) }
                    is JsonPrimitive -> entry.contentOrNull?.let { WorkStep(clean(it)) }
                    else -> null
                }
            }.filter { it.title.isNotBlank() }
            if (steps.isNotEmpty()) return Outline(text(root["title"]).orEmpty().trim(), steps)
        }
        return fromHeadings(answer)
    }

    /** Some models answer with a plain list of headings in spite of the instructions. */
    private fun fromHeadings(answer: String): Outline? {
        val lines = answer.lines().map { it.trim() }
        val title = lines.firstOrNull { it.startsWith("# ") }?.drop(2)?.trim().orEmpty()
        val steps = lines.mapNotNull { line ->
            val heading = when {
                line.startsWith("## ") -> line.drop(3)
                Regex("^\\d+[.)]\\s+\\S.*").matches(line) -> line
                else -> return@mapNotNull null
            }.replace("**", "")
            WorkStep(clean(heading.substringBefore(" - ").substringBefore(": ")), heading.substringAfter(": ", ""))
        }.filter { it.title.isNotBlank() }
        return if (steps.size >= 2) Outline(title, steps) else null
    }

    /** Section numbers in the answer start at 1; the result starts at 0. */
    fun parseProblems(answer: String, sections: Int): List<Problem> {
        val root = jsonObject(answer) ?: return emptyList()
        return (root["problems"] as? JsonArray).orEmpty().mapNotNull { entry ->
            val problem = entry as? JsonObject ?: return@mapNotNull null
            val number = (problem["section"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
            val text = text(problem["problem"])?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Problem(number - 1, text).takeIf { it.section in 0 until sections }
        }
    }

    fun jsonObject(answer: String): JsonObject? {
        val start = answer.indexOf('{')
        val end = answer.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching { json.parseToJsonElement(answer.substring(start, end + 1)) as? JsonObject }.getOrNull()
    }

    private fun text(element: Any?): String? = (element as? JsonPrimitive)?.contentOrNull
    private fun clean(title: String): String = title.trim().replace(NUMBERING, "").trim()
}
