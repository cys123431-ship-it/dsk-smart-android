package com.dskapp.data.export

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A chart as the model describes it in a ```chart block. */
@Serializable
data class ChartSpec(
    val type: String = "bar",
    val title: String = "",
    val unit: String = "",
    val labels: List<String> = emptyList(),
    val series: List<ChartSeries> = emptyList()
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

        /** Null when there is nothing that can be drawn; the text then stays visible as code. */
        fun parse(text: String): ChartSpec? {
            val spec = runCatching { json.decodeFromString(serializer(), text) }.getOrNull() ?: return null
            val usable = spec.labels.isNotEmpty() && spec.series.isNotEmpty() &&
                spec.series.all { it.values.size == spec.labels.size && it.values.all { v -> v.isFinite() } }
            return spec.takeIf { usable && it.type in TYPES }
        }

        private val TYPES = setOf("bar", "line", "pie")
    }

    /** For formats without pictures, and as the text alternative. */
    fun asTable(): MdBlock.Table = MdBlock.Table(
        header = listOf(title.ifBlank { "항목" }) + series.map { it.name + if (unit.isBlank()) "" else " ($unit)" },
        rows = labels.mapIndexed { i, label -> listOf(label) + series.map { number(it.values[i]) } }
    )

    private fun number(value: Double): String =
        if (value == Math.floor(value) && Math.abs(value) < 1e15) value.toLong().toString() else value.toString()
}

@Serializable
data class ChartSeries(val name: String = "", val values: List<Double> = emptyList())
