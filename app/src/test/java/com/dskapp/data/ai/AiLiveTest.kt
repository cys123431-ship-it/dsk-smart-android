package com.dskapp.data.ai

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Runs the app's real client and answer engine against a real AI server.
 *
 * Off by default because it spends tokens. It runs when these are set; the key is read from the
 * file (KEY=value lines), never from the command line:
 *
 *     DSK_AI_LIVE_KEYFILE, DSK_AI_LIVE_URL
 *     DSK_AI_LIVE_MODEL           a model that answers
 *     DSK_AI_LIVE_PLAIN_MODEL     a model that rejects reasoning_effort (optional)
 */
class AiLiveTest {

    private val keyFile = System.getenv("DSK_AI_LIVE_KEYFILE").orEmpty()
    private val url = System.getenv("DSK_AI_LIVE_URL").orEmpty()
    private val model = System.getenv("DSK_AI_LIVE_MODEL").orEmpty()
    private val plainModel = System.getenv("DSK_AI_LIVE_PLAIN_MODEL").orEmpty()
    private val memory = CapabilityMemory.InMemory()

    @Before
    fun onlyWhenAskedFor() {
        assumeTrue("live AI test is off", keyFile.isNotBlank() && url.isNotBlank() && model.isNotBlank())
        assumeTrue("key file not found", File(keyFile).isFile)
    }

    private fun client(): OpenAiCompatibleClient {
        val key = File(keyFile).readLines().first { "KEY" in it.substringBefore('=') && '=' in it }
            .substringAfter('=').trim().trim('"', '\'')
        return OpenAiCompatibleClient(
            client = OpenAiCompatibleClient.defaultHttpClient(),
            configProvider = { ProviderConfig(url, key, it ?: model, ApiType.AUTO) },
            capabilities = memory
        )
    }

    private fun ask(question: String, maxTokens: Int, effort: EffortChoice, model: String = this.model) = runBlocking {
        withTimeout(170_000) {
            AnswerSession(client()).run(
                AnswerRequest(
                    system = "한국어로 답한다.",
                    messages = listOf(AiMessage(AiRole.USER, question)),
                    model = model,
                    maxTokens = maxTokens,
                    options = RequestOptions(effort)
                )
            )
        }
    }

    private fun describe(result: AnswerSnapshot) =
        "stop=${result.report?.stop} max=${result.report?.maxTokens} effort=${result.report?.sentEffort} " +
            "continues=${result.continues} usage=${result.usage} chars=${result.text.length} error=${result.error}"

    @Test
    fun tooHighOutputLimitIsLowered() {
        val result = ask("1 더하기 1은? 숫자만.", maxTokens = 900_000, effort = EffortChoice.LOW)
        println("LIVE cap: ${describe(result)}")
        assertNull(result.error)
        assertTrue(describe(result), "2" in result.text)
        assertEquals(StopReason.COMPLETE, result.report?.stop)
    }

    @Test
    fun cutOffListIsContinuedWithoutGapsOrRepeats() {
        val result = ask(
            "1부터 150까지의 수를 한 줄에 하나씩, 수만 써라. 다른 말은 쓰지 마라.", maxTokens = 120, effort = EffortChoice.NONE
        )
        println("LIVE continue: ${describe(result)}")
        assertNull(result.error)
        assertTrue(describe(result), result.continues >= 1)
        assertEquals((1..150).toList(), Regex("\\d+").findAll(result.text).map { it.value.toInt() }.toList())
    }

    @Test
    fun modelWithoutEffortStillAnswers() {
        assumeTrue("no plain model given", plainModel.isNotBlank())
        val result = ask("1 더하기 1은? 숫자만.", maxTokens = 8192, effort = EffortChoice.HIGH, model = plainModel)
        println("LIVE effort: ${describe(result)}")
        assertNull(result.error)
        assertNull(result.report?.sentEffort)
        assertTrue(memory.effort(plainModel).parameterRejected)
    }
}
