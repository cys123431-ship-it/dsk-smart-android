package com.dskapp.data.ai

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerSessionTest {

    private class Round(
        val text: String = "",
        val stop: StopReason = StopReason.COMPLETE,
        val error: AiError? = null,
        val reasoning: String = "",
        val hang: CompletableDeferred<Unit>? = null
    )

    private class FakeAi(private vararg val rounds: Round) : AiClient {
        val asked = mutableListOf<List<AiMessage>>()

        override fun stream(
            systemPrompt: String,
            messages: List<AiMessage>,
            maxTokens: Int,
            model: String?,
            options: RequestOptions,
            onText: (String) -> Unit,
            onError: (AiError) -> Unit,
            onUsage: (TokenUsage) -> Unit,
            onReasoning: (String) -> Unit,
            onTruncated: () -> Unit,
            onEnd: (StreamReport) -> Unit
        ): Flow<Unit> = flow {
            val round = rounds[asked.size]
            asked += messages
            if (round.reasoning.isNotEmpty()) onReasoning(round.reasoning)
            round.text.chunked(3).forEach(onText)
            round.hang?.let {
                it.complete(Unit)
                awaitCancellation()
            }
            onUsage(TokenUsage(10, 5, 1))
            if (round.error != null) {
                onError(round.error)
            } else {
                onEnd(StreamReport(round.stop, maxTokens = maxTokens, receivedChars = round.text.length))
            }
        }

        override suspend fun complete(
            systemPrompt: String,
            messages: List<AiMessage>,
            maxTokens: Int,
            model: String?,
            options: RequestOptions
        ): AiResult = error("not used")

        override suspend fun listModels(): Result<ModelListing> = error("not used")
        override suspend fun listModelsFor(config: ProviderConfig): Result<ModelListing> = error("not used")
        override fun testHttpClient(): OkHttpClient = error("not used")
    }

    private val pauses = mutableListOf<Long>()

    private fun session(ai: AiClient, search: suspend (List<String>, Boolean) -> String = { _, _ -> "" }) =
        AnswerSession(ai, search, pause = { pauses += it })

    private val question = listOf(AiMessage(AiRole.USER, "질문"))

    private fun request(
        autoContinue: Boolean = true,
        searchEnabled: Boolean = false,
        continueFrom: String = ""
    ) = AnswerRequest("시스템", question, autoContinue = autoContinue, searchEnabled = searchEnabled, continueFrom = continueFrom)

    @Test
    fun cutOffAnswerIsJoinedIntoOne() = runBlocking {
        val ai = FakeAi(
            Round("서울은 대한민국의 수도이고 인", StopReason.LENGTH),
            Round("대한민국의 수도이고 인구가 많다.\n")
        )
        val result = session(ai).run(request())

        assertEquals("서울은 대한민국의 수도이고 인구가 많다.", result.text)
        assertEquals(1, result.continues)
        assertEquals(StopReason.COMPLETE, result.report?.stop)
        assertEquals(TokenUsage(20, 10, 2), result.usage)
        assertEquals(AiMessage(AiRole.ASSISTANT, "서울은 대한민국의 수도이고 인"), ai.asked[1][1])
        assertEquals(Continuation.PROMPT, ai.asked[1][2].text)
        assertNull(result.status)
    }

    @Test
    fun lostConnectionIsRetriedWithGrowingPauses() = runBlocking {
        val ai = FakeAi(
            Round("첫 부분 ", StopReason.INTERRUPTED),
            Round(error = AiError.Network("x")),
            Round("둘째 부분")
        )
        val result = session(ai).run(request())

        assertEquals("첫 부분 둘째 부분", result.text)
        assertNull(result.error)
        assertEquals(listOf(1500L, 3000L), pauses)
        assertEquals(StopReason.COMPLETE, result.report?.stop)
    }

    @Test
    fun permanentErrorKeepsTheText() = runBlocking {
        val ai = FakeAi(Round("첫 부분", StopReason.LENGTH), Round(error = AiError.Unauthorized("x")))
        val result = session(ai).run(request())

        assertEquals("첫 부분", result.text)
        assertNull(result.error)
        assertEquals(StopReason.INTERRUPTED, result.report?.stop)
        assertEquals(2, ai.asked.size)
    }

    @Test
    fun errorWithoutTextIsReported() = runBlocking {
        val error = AiError.Network("x")
        val result = session(FakeAi(Round(error = error))).run(request())
        assertEquals(error, result.error)
        assertEquals("", result.text)
    }

    @Test
    fun stopsAfterTheLastAllowedRound() = runBlocking {
        val ai = FakeAi(*Array(10) { Round("조각$it ", StopReason.LENGTH) })
        val result = session(ai).run(request())
        assertEquals(1 + Continuation.MAX_ROUNDS, ai.asked.size)
        assertEquals(Continuation.MAX_ROUNDS, result.continues)
        assertEquals(StopReason.LENGTH, result.report?.stop)
    }

    @Test
    fun roundWithoutNewTextEndsTheLoop() = runBlocking {
        val ai = FakeAi(Round("조각", StopReason.LENGTH), Round("", StopReason.LENGTH))
        assertEquals("조각", session(ai).run(request()).text)
        assertEquals(2, ai.asked.size)
    }

    @Test
    fun autoContinueCanBeTurnedOff() = runBlocking {
        val ai = FakeAi(Round("조각", StopReason.LENGTH))
        val result = session(ai).run(request(autoContinue = false))
        assertEquals(StopReason.LENGTH, result.report?.stop)
        assertEquals(1, ai.asked.size)
    }

    @Test
    fun storedAnswerIsWrittenOn() = runBlocking {
        val ai = FakeAi(Round("뒷부분"))
        val result = session(ai).run(request(autoContinue = false, continueFrom = "앞부분 "))
        assertEquals("앞부분 뒷부분", result.text)
        assertEquals("앞부분 ", ai.asked[0][1].text)
    }

    @Test
    fun searchRequestIsHiddenAndAnswered() = runBlocking {
        val ai = FakeAi(Round("<search>서울 날씨</search>"), Round("맑음"))
        val shown = mutableListOf<String>()
        val statuses = mutableListOf<String?>()
        var queries = emptyList<String>()
        lateinit var session: AnswerSession
        session = session(ai) { asked, _ ->
            queries = asked
            "결과"
        }
        val result = session.run(request(searchEnabled = true)) {
            shown += session.snapshot.text
            statuses += session.snapshot.status
        }

        assertEquals("맑음", result.text)
        assertEquals(listOf("서울 날씨"), queries)
        assertTrue(shown.none { "<" in it })
        assertTrue(statuses.any { it == "🔍 서울 날씨 검색 중…" })
        assertEquals("결과", ai.asked[1].last().text)
        assertEquals(0, result.continues)
    }

    @Test
    fun searchRequestCutOffInsideTheTagIsAskedAgain() = runBlocking {
        val ai = FakeAi(Round("<search>서울", StopReason.LENGTH), Round("<search>서울 날씨</search>"), Round("맑음"))
        val result = session(ai).run(request(searchEnabled = true))
        assertEquals("맑음", result.text)
        assertEquals(question, ai.asked[1])
    }

    @Test
    fun thinkingIsKeptApart() = runBlocking {
        val ai = FakeAi(Round("<think>하나</think>앞 ", StopReason.LENGTH, reasoning = "영"), Round("뒤", reasoning = "둘"))
        val result = session(ai).run(request())
        assertEquals("앞 뒤", result.text)
        assertEquals("영\n\n하나\n\n둘", result.reasoning)
    }

    @Test
    fun stoppedAnswerKeepsWhatArrived() = runBlocking {
        val arrived = CompletableDeferred<Unit>()
        val session = session(FakeAi(Round("받은 글", hang = arrived)))
        val job = launch(Dispatchers.Default) { session.run(request()) }
        arrived.await()
        job.cancelAndJoin()

        val snapshot = session.snapshot
        assertEquals("받은 글", snapshot.text)
        assertEquals(StopReason.STOPPED, snapshot.report?.stop)
        assertEquals(4, snapshot.report?.receivedChars)
        assertEquals(snapshot.durationMs, session.snapshot.durationMs)
    }
}
