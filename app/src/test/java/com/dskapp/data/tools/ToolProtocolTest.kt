package com.dskapp.data.tools

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolProtocolTest {

    private val known = setOf("search", "read")

    @Test
    fun instructionsNameEveryToolAndDescribeLimits() {
        val text = ToolProtocol.instructions(
            listOf(
                spec("search", "인터넷에서 자료를 찾습니다."),
                spec("read", "파일 내용을 읽습니다.")
            )
        )

        assertTrue(text.contains("<tool name=\"tool_name\">"))
        assertTrue(text.contains(ToolProtocol.MAX_CALLS_PER_ROUND.toString()))
        assertTrue(text.contains("- search (앱): 인터넷에서 자료를 찾습니다."))
        assertTrue(text.contains("- read (앱): 파일 내용을 읽습니다."))
        assertTrue(text.contains("""{"type":"object"}"""))
        assertTrue(text.contains("may refuse a call"))
    }

    @Test
    fun parseFindsCallsAndReadsJsonArguments() {
        val answer = """
            먼저 찾아보겠습니다.
            <tool name="search">{"query":"날씨"}</tool>
            <tool name='read'>```json
            {"path":"memo.txt"}
            ```</tool>
            <tool name="unknown">{"value":1}</tool>
        """.trimIndent()

        val calls = ToolProtocol.parse(answer, known)

        assertNotNull(calls)
        assertEquals(2, calls!!.size)
        assertEquals("search", calls[0].name)
        assertEquals("날씨", argument(calls[0], "query"))
        assertEquals("read", calls[1].name)
        assertEquals("memo.txt", argument(calls[1], "path"))
        assertNull(calls[0].problem)
        assertNull(calls[1].problem)
    }

    @Test
    fun parseTreatsEmptyArgumentsAsAnEmptyObject() {
        val calls = ToolProtocol.parse("""<tool name="search"></tool>""", known)

        assertNotNull(calls)
        assertEquals(1, calls!!.size)
        assertEquals(JsonObject(emptyMap()), calls[0].args)
        assertNull(calls[0].problem)
    }

    @Test
    fun parseReportsBrokenOrNonObjectJsonWithoutThrowing() {
        val broken = ToolProtocol.parse("""<tool name="search">{잘못된 JSON}</tool>""", known)
        val scalar = ToolProtocol.parse("""<tool name="search">42</tool>""", known)

        assertEquals("인자가 올바른 JSON 객체가 아닙니다.", broken!!.single().problem)
        assertEquals(JsonObject(emptyMap()), broken.single().args)
        assertEquals("인자가 올바른 JSON 객체가 아닙니다.", scalar!!.single().problem)
    }

    @Test
    fun parseIgnoresUnknownToolsAndMalformedForms() {
        assertNull(ToolProtocol.parse("도구 없이 답합니다.", known))
        assertNull(ToolProtocol.parse("""<tool name="unknown">{}</tool>""", known))
        assertNull(ToolProtocol.parse("""<tool search>{}</tool>""", known))
        assertNull(ToolProtocol.parse("""<tool name=>{}</tool>""", known))
    }

    @Test
    fun parseRemovesExactDuplicatesAndLimitsOneRound() {
        val repeated = buildString {
            repeat(3) { append("""<tool name="search">{"query":"same"}</tool>""") }
            repeat(ToolProtocol.MAX_CALLS_PER_ROUND + 1) { index ->
                append("""<tool name="search">{"query":"$index"}</tool>""")
            }
        }

        val calls = ToolProtocol.parse(repeated, known)

        assertNotNull(calls)
        assertEquals(ToolProtocol.MAX_CALLS_PER_ROUND, calls!!.size)
        assertEquals("same", argument(calls[0], "query"))
        assertEquals("0", argument(calls[1], "query"))
    }

    @Test
    fun isCutOffOnlyReportsAnUnclosedKnownCall() {
        assertTrue(ToolProtocol.isCutOff("""답변<tool name="search">{"query":""", known))
        assertFalse(ToolProtocol.isCutOff("""답변<tool name="search">{}</tool>""", known))
        assertFalse(ToolProtocol.isCutOff("""답변<tool name="unknown">{}""", known))
        assertFalse(ToolProtocol.isCutOff("일반적인 답변입니다.", known))
    }

    @Test
    fun visibleKeepsOnlyTextBeforeTheFirstCall() {
        val text = """설명입니다.
            |<tool name="search">{}</tool>
            |실행 뒤에 이어지는 말""".trimMargin()

        assertEquals("설명입니다.", ToolProtocol.visible(text, known))
        assertEquals("도구를 쓰지 않습니다.", ToolProtocol.visible("도구를 쓰지 않습니다.", known))
        assertEquals(
            """<tool name="unknown">{}</tool>""",
            ToolProtocol.visible("""<tool name="unknown">{}</tool>""", known)
        )
    }

    @Test
    fun visibleHidesAPartiallyArrivingTagButNotAnOrdinaryLessThanSign() {
        assertEquals("설명입니다.", ToolProtocol.visible("설명입니다.\n<tool name=", known))
        assertEquals("1 < 2", ToolProtocol.visible("1 < 2", known))
    }

    @Test
    fun resultsMessageContainsResultsAndTheCorrectNextInstruction() {
        val call = ToolCall("search", buildJsonObject { put("query", "날씨") })
        val emptyCall = ToolCall("read", JsonObject(emptyMap()))
        val results = listOf(
            call to ToolResult("맑습니다."),
            emptyCall to ToolResult("", isError = true)
        )

        val continuing = ToolProtocol.resultsMessage(results, finalRound = false)
        val last = ToolProtocol.resultsMessage(results, finalRound = true)

        assertTrue(continuing.contains("[도구 실행 결과]"))
        assertTrue(continuing.contains("### search"))
        assertTrue(continuing.contains("맑습니다."))
        assertTrue(continuing.contains("### read — 실패"))
        assertTrue(continuing.contains("(내용 없음)"))
        assertTrue(continuing.contains("이 결과로 원래 요청을 이어서 처리하세요."))
        assertTrue(last.contains("더 이상 도구를 쓸 수 없으니"))
        assertTrue(ToolProtocol.CUT_OFF.contains("중간에 끊겨"))
    }

    private fun spec(name: String, description: String): ToolSpec = ToolSpec(
        name = name,
        title = name,
        description = description,
        schema = buildJsonObject { put("type", "object") },
        source = "앱"
    )

    private fun argument(call: ToolCall, name: String): String =
        (call.args.getValue(name) as JsonPrimitive).content
}
