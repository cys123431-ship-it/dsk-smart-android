package com.dskapp.data.tools

import com.dskapp.data.chat.Attachment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject

/**
 * Runs the tool calls of one answer: asks the user where needed, stops repeats, and notes
 * everything in the log. One instance per answer.
 */
class ToolRunner(
    tools: List<ChatTool>,
    /** True when the user agrees. Background work passes a function that refuses. */
    private val approve: suspend (ToolSpec, JsonObject) -> Boolean,
    private val log: (ToolLogEntry) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis
) {
    private val tools = tools.filter { it.spec.policy != ToolPolicy.OFF }.associateBy { it.spec.name }
    private val seen = HashMap<ToolCall, Int>()
    private var total = 0

    val specs: List<ToolSpec> = this.tools.values.map { it.spec }

    private val _attachments = mutableListOf<Attachment>()

    /** Files the tools made, for the answer. */
    val attachments: List<Attachment> get() = synchronized(_attachments) { _attachments.toList() }

    suspend fun run(calls: List<ToolCall>, finalRound: Boolean): String {
        // One after the other: a later call may depend on what an earlier one changed.
        val results = calls.map { it to runOne(it) }
        return ToolProtocol.resultsMessage(results, finalRound)
    }

    private suspend fun runOne(call: ToolCall): ToolResult {
        val tool = tools[call.name] ?: return ToolResult("그런 도구가 없습니다.", isError = true)
        call.problem?.let { return ToolResult(it, isError = true) }
        missing(tool.spec, call.args)?.let { return ToolResult(it, isError = true) }
        val times = (seen[call] ?: 0) + 1
        seen[call] = times
        if (times > MAX_SAME) return ToolResult("같은 호출을 이미 $MAX_SAME 번 실행했습니다. 다른 방법을 쓰거나 답을 마무리하세요.", isError = true)
        if (++total > MAX_TOTAL) return ToolResult("한 답변에서 쓸 수 있는 도구 횟수($MAX_TOTAL)를 넘었습니다.", isError = true)

        val started = now()
        fun entry(outcome: String, text: String) = ToolLogEntry(
            time = started, source = tool.spec.source, tool = tool.spec.title, args = call.args.toString(),
            outcome = outcome, result = text, durationMs = now() - started
        )
        if (tool.spec.policy == ToolPolicy.ASK && !approve(tool.spec, call.args)) {
            log(entry("거절", ""))
            return ToolResult("사용자가 이 실행을 허락하지 않았습니다. 같은 호출을 다시 하지 마세요.", isError = true)
        }
        val result = try {
            withTimeoutOrNull(TIMEOUT_MS) { tool.run(call.args) }
                ?: ToolResult("${TIMEOUT_MS / 1000}초 안에 끝나지 않아 멈췄습니다. 이미 실행됐을 수도 있으니 결과를 먼저 확인하세요.", isError = true)
        } catch (e: CancellationException) {
            log(entry("중단", ""))
            throw e
        } catch (e: Exception) {
            ToolResult(e.message ?: "도구를 실행하지 못했습니다.", isError = true)
        }
        synchronized(_attachments) { _attachments += result.attachments }
        log(entry(if (result.isError) "실패" else "성공", result.text))
        return result
    }

    private fun missing(spec: ToolSpec, args: JsonObject): String? {
        val required = (spec.schema["required"] as? kotlinx.serialization.json.JsonArray).orEmpty()
            .mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
        val absent = required.filter { it !in args }
        return if (absent.isEmpty()) null else "필요한 인자가 빠졌습니다: ${absent.joinToString(", ")}"
    }

    private companion object {
        const val MAX_SAME = 2
        const val MAX_TOTAL = 24
        const val TIMEOUT_MS = 180_000L
    }
}
