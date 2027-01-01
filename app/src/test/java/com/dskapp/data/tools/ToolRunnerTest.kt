package com.dskapp.data.tools

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ToolRunnerTest {

    @Test
    fun allowRunsWithoutApprovalAndLogsSuccess() = runBlocking {
        var approvalRequests = 0
        val tool = FakeTool(spec("search", ToolPolicy.ALLOW)) {
            ToolResult("검색 완료")
        }
        val entries = mutableListOf<ToolLogEntry>()
        val runner = ToolRunner(
            tools = listOf(tool),
            approve = { _, _ ->
                approvalRequests++
                true
            },
            log = entries::add,
            now = { 100L }
        )

        val message = runner.run(listOf(call("search")), finalRound = false)

        assertEquals(0, approvalRequests)
        assertEquals(1, tool.runs)
        assertTrue(message.contains("검색 완료"))
        assertFalse(message.contains("— 실패"))
        assertEquals(1, entries.size)
        assertEquals("성공", entries.single().outcome)
        assertEquals("검색 완료", entries.single().result)
        assertEquals(100L, entries.single().time)
        assertEquals(0L, entries.single().durationMs)
    }

    @Test
    fun askRunsOnlyAfterTheUserApproves() = runBlocking {
        var approvalRequests = 0
        val tool = FakeTool(spec("search", ToolPolicy.ASK)) { ToolResult("허락된 결과") }
        val entries = mutableListOf<ToolLogEntry>()
        val runner = ToolRunner(
            tools = listOf(tool),
            approve = { offered, arguments ->
                approvalRequests++
                assertEquals("search", offered.name)
                assertEquals(call("search").args, arguments)
                true
            },
            log = entries::add,
            now = { 1L }
        )

        val message = runner.run(listOf(call("search")), finalRound = false)

        assertEquals(1, approvalRequests)
        assertEquals(1, tool.runs)
        assertTrue(message.contains("허락된 결과"))
        assertEquals(listOf("성공"), entries.map { it.outcome })
    }

    @Test
    fun userRefusalReturnsAnErrorAndLogsRefusal() = runBlocking {
        val tool = FakeTool(spec("search", ToolPolicy.ASK)) { ToolResult("실행하면 안 됨") }
        val entries = mutableListOf<ToolLogEntry>()
        val runner = ToolRunner(
            tools = listOf(tool),
            approve = { _, _ -> false },
            log = entries::add,
            now = { 10L }
        )

        val message = runner.run(listOf(call("search")), finalRound = true)

        assertEquals(0, tool.runs)
        assertTrue(message.contains("사용자가 이 실행을 허락하지 않았습니다"))
        assertTrue(message.contains("— 실패"))
        assertEquals(1, entries.size)
        assertEquals("거절", entries.single().outcome)
        assertEquals("", entries.single().result)
        assertEquals("search 제목", entries.single().tool)
        assertEquals("앱", entries.single().source)
    }

    @Test
    fun offToolIsNotOfferedOrRun() = runBlocking {
        var approvalRequests = 0
        val enabled = FakeTool(spec("read", ToolPolicy.ALLOW)) { ToolResult("읽기") }
        val disabled = FakeTool(spec("search", ToolPolicy.OFF)) { ToolResult("검색") }
        val entries = mutableListOf<ToolLogEntry>()
        val runner = ToolRunner(
            tools = listOf(enabled, disabled),
            approve = { _, _ ->
                approvalRequests++
                true
            },
            log = entries::add,
            now = { 0L }
        )

        val message = runner.run(listOf(call("search")), finalRound = false)

        assertEquals(listOf("read"), runner.specs.map { it.name })
        assertEquals(0, disabled.runs)
        assertEquals(0, approvalRequests)
        assertTrue(message.contains("그런 도구가 없습니다."))
        assertTrue(entries.isEmpty())
    }

    @Test
    fun unknownToolNameBecomesReadableModelText() = runBlocking {
        val runner = ToolRunner(
            tools = emptyList(),
            approve = { _, _ -> true },
            now = { 0L }
        )

        val message = runner.run(listOf(call("missing")), finalRound = false)

        assertTrue(message.contains("### missing — 실패"))
        assertTrue(message.contains("그런 도구가 없습니다."))
    }

    @Test
    fun throwingToolReturnsItsMessageAndLogsFailure() = runBlocking {
        val tool = FakeTool(spec("search", ToolPolicy.ALLOW)) {
            throw IllegalStateException("저장소에 연결할 수 없습니다.")
        }
        val entries = mutableListOf<ToolLogEntry>()
        val runner = ToolRunner(
            tools = listOf(tool),
            approve = { _, _ -> true },
            log = entries::add,
            now = { 5L }
        )

        val message = runner.run(listOf(call("search")), finalRound = false)

        assertTrue(message.contains("저장소에 연결할 수 없습니다."))
        assertTrue(message.contains("— 실패"))
        assertEquals(1, entries.size)
        assertEquals("실패", entries.single().outcome)
        assertEquals("저장소에 연결할 수 없습니다.", entries.single().result)
    }

    @Test
    fun cancellationPassesThroughAndIsLogged() = runBlocking {
        val cancellation = CancellationException("작업 중단")
        val tool = FakeTool(spec("search", ToolPolicy.ALLOW)) { throw cancellation }
        val entries = mutableListOf<ToolLogEntry>()
        val runner = ToolRunner(
            tools = listOf(tool),
            approve = { _, _ -> true },
            log = entries::add,
            now = { 5L }
        )

        try {
            runner.run(listOf(call("search")), finalRound = false)
            fail("취소 예외가 전달되어야 합니다.")
        } catch (e: CancellationException) {
            // Coroutines may hand on a copy that carries the caller's stack.
            assertEquals(cancellation.message, e.message)
        }

        assertEquals(1, entries.size)
        assertEquals("중단", entries.single().outcome)
        assertEquals("", entries.single().result)
    }

    @Test
    fun eachCompletedRunAddsExactlyOneLogEntry() = runBlocking {
        val tool = FakeTool(spec("search", ToolPolicy.ALLOW)) { arguments ->
            val query = arguments.getValue("query").toString()
            if (query == "\"bad\"") ToolResult("검색 실패", isError = true) else ToolResult("검색 성공")
        }
        val entries = mutableListOf<ToolLogEntry>()
        val runner = ToolRunner(
            tools = listOf(tool),
            approve = { _, _ -> true },
            log = entries::add,
            now = { 20L }
        )

        runner.run(
            listOf(call("search", "good"), call("search", "bad")),
            finalRound = false
        )

        assertEquals(2, tool.runs)
        assertEquals(listOf("성공", "실패"), entries.map { it.outcome })
        assertEquals(listOf("검색 성공", "검색 실패"), entries.map { it.result })
    }

    @Test
    fun malformedCallAndMissingRequiredArgumentDoNotRunTheTool() = runBlocking {
        val schema = buildJsonObject {
            putJsonArray("required") {
                add(kotlinx.serialization.json.JsonPrimitive("query"))
            }
        }
        val tool = FakeTool(spec("search", ToolPolicy.ALLOW).copy(schema = schema)) {
            ToolResult("실행")
        }
        val runner = ToolRunner(
            tools = listOf(tool),
            approve = { _, _ -> true },
            now = { 0L }
        )

        val malformed = runner.run(
            listOf(ToolCall("search", JsonObject(emptyMap()), "인자가 올바르지 않습니다.")),
            finalRound = false
        )
        val missing = runner.run(listOf(ToolCall("search", JsonObject(emptyMap()))), finalRound = false)

        assertTrue(malformed.contains("인자가 올바르지 않습니다."))
        assertTrue(missing.contains("필요한 인자가 빠졌습니다: query"))
        assertEquals(0, tool.runs)
    }

    private fun spec(name: String, policy: ToolPolicy): ToolSpec = ToolSpec(
        name = name,
        title = "$name 제목",
        description = "$name 설명",
        schema = buildJsonObject { put("type", "object") },
        source = "앱",
        policy = policy
    )

    private fun call(name: String, query: String = "값"): ToolCall = ToolCall(
        name = name,
        args = buildJsonObject { put("query", query) }
    )

    private class FakeTool(
        override val spec: ToolSpec,
        private val action: suspend (JsonObject) -> ToolResult
    ) : ChatTool {
        var runs: Int = 0
            private set

        override suspend fun run(args: JsonObject): ToolResult {
            runs++
            return action(args)
        }
    }
}
