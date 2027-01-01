package com.dskapp.data.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartSpecTest {

    @Test
    fun parseAcceptsValidChart() {
        val spec = ChartSpec.parse(
            """
            {
              "type": "line",
              "title": "매출",
              "unit": "원",
              "labels": ["1월", "2월"],
              "series": [{"name": "국내", "values": [1, 2.5]}]
            }
            """.trimIndent()
        )

        assertNotNull(spec)
        assertEquals("line", spec?.type)
        assertEquals(listOf("1월", "2월"), spec?.labels)
        assertEquals(listOf(1.0, 2.5), spec?.series?.single()?.values)
    }

    @Test
    fun parseRejectsSeriesWhoseLengthsDoNotMatchLabels() {
        val tooShort = ChartSpec.parse(
            """
            {
              "type": "bar",
              "labels": ["1월", "2월"],
              "series": [{"name": "매출", "values": [10]}]
            }
            """.trimIndent()
        )
        val oneSeriesTooLong = ChartSpec.parse(
            """
            {
              "type": "bar",
              "labels": ["1월", "2월"],
              "series": [
                {"name": "국내", "values": [10, 20]},
                {"name": "해외", "values": [5, 6, 7]}
              ]
            }
            """.trimIndent()
        )

        assertNull(tooShort)
        assertNull(oneSeriesTooLong)
    }

    @Test
    fun parseRejectsUnknownChartType() {
        val spec = ChartSpec.parse(
            """
            {
              "type": "scatter",
              "labels": ["1월"],
              "series": [{"name": "매출", "values": [10]}]
            }
            """.trimIndent()
        )

        assertNull(spec)
    }

    @Test
    fun markdownParserTurnsValidChartFenceIntoChartBlock() {
        val blocks = MarkdownParser.parse(
            """
            ```chart
            {"type":"bar","title":"매출","labels":["1월"],"series":[{"name":"국내","values":[10]}]}
            ```
            """.trimIndent()
        )

        val chart = blocks.single() as MdBlock.Chart
        assertEquals("매출", chart.chart.title)
        assertEquals(listOf("1월"), chart.chart.labels)
    }

    @Test
    fun markdownParserKeepsBrokenChartFenceAsCode() {
        val blocks = MarkdownParser.parse(
            """
            ```chart
            {"type":"bar","labels":["1월","2월"],"series":[{"name":"국내","values":[10]}]}
            ```
            """.trimIndent()
        )

        val code = blocks.single() as MdBlock.Code
        assertEquals("chart", code.language)
        assertTrue(code.code.contains("\"labels\""))
        assertTrue(code.code.contains("\"values\""))
    }

    @Test
    fun markdownParserKeepsOnlyLocalImageFileName() {
        val local = MarkdownParser.parse("![그림](dsk-image:abc.png)").single()
        val remote = MarkdownParser.parse("![x](https://evil/x.png)").single()

        assertEquals(MdBlock.Image("그림", "abc.png"), local)
        assertEquals(MdBlock.Image("x", null), remote)
    }
}
