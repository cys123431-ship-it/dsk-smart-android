package com.dskapp.data.ai

import com.dskapp.data.search.SearchProtocol
import com.dskapp.data.tools.ToolCall
import com.dskapp.data.tools.ToolProtocol
import com.dskapp.data.tools.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect

data class AnswerRequest(
    val system: String,
    val messages: List<AiMessage>,
    val model: String? = null,
    val maxTokens: Int = AiClient.AUTO_MAX_TOKENS,
    val options: RequestOptions = RequestOptions(),
    val autoContinue: Boolean = true,
    val searchEnabled: Boolean = false,
    /** Tools the model may ask for; [system] must explain them. */
    val tools: List<ToolSpec> = emptyList(),
    /** Text of a stored answer that was cut off and is now written on. */
    val continueFrom: String = ""
)

data class AnswerSnapshot(
    val text: String,
    val reasoning: String?,
    val status: String?,
    val usage: TokenUsage?,
    /** Of the last finished round. */
    val report: StreamReport?,
    /** Set only when the answer failed before any text arrived. */
    val error: AiError?,
    val continues: Int,
    val firstTokenMs: Long?,
    val durationMs: Long
)

/**
 * Produces one answer for the chat screen and for scheduled tasks: asks the model, runs the web
 * searches it requests, and goes on when the answer was cut off.
 *
 * [run] is called once. [snapshot] may be read from any thread, also after [run] was cancelled.
 */
class AnswerSession(
    private val ai: AiClient,
    /** Returns the message that carries the results back to the model. */
    private val search: suspend (queries: List<String>, finalRound: Boolean) -> String = { _, _ -> "" },
    /** Runs tool calls and returns the message that carries the results back. */
    private val callTools: suspend (calls: List<ToolCall>, finalRound: Boolean) -> String = { _, _ -> "" },
    private val now: () -> Long = System::currentTimeMillis,
    private val pause: suspend (Long) -> Unit = { delay(it) }
) {
    private val lock = Any()

    // Guarded by lock. Deltas only append; joining happens when a snapshot is taken.
    private var done = ""
    private val round = StringBuilder()
    private val roundThought = StringBuilder()
    private val thoughts = mutableListOf<String>()
    private var holdSearch = false
    private var toolNames = emptySet<String>()
    private var status: String? = null
    private var usage: TokenUsage? = null
    private var report: StreamReport? = null
    private var error: AiError? = null
    private var continues = 0
    private var received = 0
    private var startedAt: Long? = null
    private var firstTokenAt: Long? = null
    private var endedAt: Long? = null

    val snapshot: AnswerSnapshot
        get() {
            val before: String
            val raw: String
            val thinking: List<String>
            val hold: Boolean
            val tools: Set<String>
            val base: AnswerSnapshot
            synchronized(lock) {
                before = done
                raw = round.toString()
                thinking = thoughts + roundThought.toString()
                hold = holdSearch && before.isEmpty()
                tools = toolNames
                val start = startedAt
                base = AnswerSnapshot(
                    text = "",
                    reasoning = null,
                    status = status,
                    usage = usage,
                    report = report?.copy(receivedChars = received),
                    error = error,
                    continues = continues,
                    firstTokenMs = if (start == null) null else firstTokenAt?.minus(start),
                    durationMs = if (start == null) 0 else (endedAt ?: now()) - start
                )
            }
            val (inlineThought, whole) = ThinkTags.split(raw)
            val answer = if (tools.isEmpty()) whole else ToolProtocol.visible(whole, tools)
            val text = if (hold && SearchProtocol.mayBeRequest(answer)) "" else Continuation.merge(before, answer)
            return base.copy(text = text, reasoning = joinThoughts(thinking + inlineThought.orEmpty()))
        }

    suspend fun run(request: AnswerRequest, onChange: () -> Unit = {}): AnswerSnapshot {
        synchronized(lock) {
            done = request.continueFrom
            holdSearch = request.searchEnabled
            toolNames = request.tools.map { it.name }.toSet()
            startedAt = now()
        }
        try {
            answer(request, onChange)
        } catch (e: CancellationException) {
            synchronized(lock) {
                // The cancelled round never reported what it received.
                received += round.length
                report = (report ?: StreamReport(StopReason.STOPPED)).copy(stop = StopReason.STOPPED)
            }
            throw e
        } finally {
            synchronized(lock) {
                status = null
                endedAt = now()
            }
        }
        synchronized(lock) {
            if (request.searchEnabled) done = SearchProtocol.stripRequests(done)
            if (toolNames.isNotEmpty()) done = ToolProtocol.visible(done, toolNames)
            done = done.trimEnd()
        }
        onChange()
        return snapshot
    }

    private suspend fun answer(request: AnswerRequest, onChange: () -> Unit) {
        var messages = request.messages
        var searches = 0
        var toolRounds = 0
        val toolTitles = request.tools.associate { it.name to it.title }
        var breaks = 0
        var continuing = request.continueFrom.isNotBlank()

        while (true) {
            if (continuing) {
                synchronized(lock) {
                    continues++
                    status = "이어서 쓰는 중… ($continues/${Continuation.MAX_ROUNDS})"
                }
                onChange()
                if (breaks > 0) pause(RETRY_PAUSE_MS * breaks)
            }
            val before = synchronized(lock) { done }
            val turns = if (continuing) {
                messages + AiMessage(AiRole.ASSISTANT, before) + AiMessage(AiRole.USER, Continuation.PROMPT)
            } else {
                messages
            }
            val failure = ask(request, turns, onChange)
            val answer = synchronized(lock) { ThinkTags.split(round.toString()).second }

            if (request.searchEnabled && before.isEmpty() && failure == null && searches < SearchProtocol.MAX_ROUNDS) {
                val queries = SearchProtocol.parseRequest(answer)
                if (queries != null) {
                    searches++
                    endRound("")
                    synchronized(lock) { status = "🔍 ${queries.joinToString(", ")} 검색 중…" }
                    onChange()
                    val results = search(queries, searches == SearchProtocol.MAX_ROUNDS)
                    messages = messages + AiMessage(AiRole.ASSISTANT, answer.trim()) + AiMessage(AiRole.USER, results)
                    continue
                }
                // Cut off inside the tag: nothing was said yet, so the question is asked again.
                if (answer.isNotBlank() && SearchProtocol.mayBeRequest(answer)) {
                    searches++
                    endRound("")
                    continue
                }
            }

            if (toolTitles.isNotEmpty() && before.isEmpty() && failure == null && toolRounds < ToolProtocol.MAX_ROUNDS) {
                val calls = ToolProtocol.parse(answer, toolTitles.keys)
                val cutOff = calls == null && ToolProtocol.isCutOff(answer, toolTitles.keys)
                if (calls != null || cutOff) {
                    toolRounds++
                    val said = ToolProtocol.visible(answer, toolTitles.keys)
                    endRound("")
                    synchronized(lock) {
                        // What the model said on the way is kept with its thoughts.
                        if (said.isNotBlank()) thoughts += said
                        status = calls?.let { "🔧 ${it.map { call -> toolTitles[call.name] }.distinct().joinToString(", ")} 실행 중…" }
                    }
                    onChange()
                    val results = if (calls == null) ToolProtocol.CUT_OFF else callTools(calls, toolRounds == ToolProtocol.MAX_ROUNDS)
                    messages = messages + AiMessage(AiRole.ASSISTANT, answer.trim()) + AiMessage(AiRole.USER, results)
                    continue
                }
            }

            val text = Continuation.merge(before, answer)
            endRound(text)
            if (text.isBlank()) {
                if (failure != null) synchronized(lock) { error = failure }
                return
            }

            val stop = synchronized(lock) {
                if (failure != null) {
                    report = (report ?: StreamReport(StopReason.INTERRUPTED))
                        .copy(stop = StopReason.INTERRUPTED, providerReason = failure.userMessage)
                }
                report?.stop ?: StopReason.NO_MARKER
            }
            breaks = if (stop == StopReason.INTERRUPTED) breaks + 1 else 0

            val grew = text.length > before.length
            val worthAnother = if (failure != null) isTemporary(failure) else grew || stop == StopReason.INTERRUPTED
            val rounds = synchronized(lock) { continues }
            if (!request.autoContinue || !worthAnother || !Continuation.shouldContinue(stop, rounds, text)) return
            continuing = true
        }
    }

    /** One request. Returns the error that ended it, if any. */
    private suspend fun ask(request: AnswerRequest, turns: List<AiMessage>, onChange: () -> Unit): AiError? {
        var failure: AiError? = null
        ai.stream(
            systemPrompt = request.system,
            messages = turns,
            maxTokens = request.maxTokens,
            model = request.model,
            options = request.options,
            onText = { delta ->
                synchronized(lock) {
                    if (firstTokenAt == null) firstTokenAt = now()
                    status = null
                    round.append(delta)
                }
                onChange()
            },
            onError = { failure = it },
            onUsage = { added -> synchronized(lock) { usage = usage?.plus(added) ?: added } },
            onReasoning = { delta ->
                synchronized(lock) {
                    if (firstTokenAt == null) firstTokenAt = now()
                    roundThought.append(delta)
                }
                onChange()
            },
            onEnd = { end -> synchronized(lock) { report = end } }
        ).collect()
        return failure
    }

    /** Moves the finished round into the answer. */
    private fun endRound(text: String) = synchronized(lock) {
        received += round.length
        val inlineThought = ThinkTags.split(round.toString()).first
        thoughts += listOf(roundThought.toString(), inlineThought.orEmpty()).filter { it.isNotBlank() }
        round.setLength(0)
        roundThought.setLength(0)
        done = text
    }

    private fun joinThoughts(parts: List<String>): String? =
        parts.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n\n").ifEmpty { null }

    /** Worth asking again: the phone lost its connection or the server had a hiccup. */
    private fun isTemporary(error: AiError): Boolean = when (error) {
        is AiError.Network, is AiError.RateLimited -> true
        is AiError.Provider -> error.status >= 500
        else -> false
    }

    private companion object {
        const val RETRY_PAUSE_MS = 1500L
    }
}
