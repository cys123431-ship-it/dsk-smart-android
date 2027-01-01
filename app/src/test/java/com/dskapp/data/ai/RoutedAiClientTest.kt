package com.dskapp.data.ai

import com.dskapp.data.settings.AutoPreference
import com.dskapp.data.settings.ServerPresets
import com.dskapp.data.usage.UsageEntry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutedAiClientTest {

    @Test
    fun `http 503 before text tries next allowed model and reports who answered`() = runBlocking {
        val fake = FakeAiClient()
        val env = FakeEnvironment(defaultModel = "first").apply {
            fallbackModels = listOf("second")
        }
        fake.streamHandler = { model, callbacks ->
            when (model) {
                "first" -> callbacks.onError(AiError.Provider(503, "unavailable"))
                "second" -> {
                    callbacks.onText("hello")
                    callbacks.onUsage(TokenUsage(4, 2))
                    callbacks.onEnd(StreamReport(StopReason.COMPLETE))
                }
                else -> error("Unexpected model: $model")
            }
        }
        val texts = mutableListOf<String>()
        val errors = mutableListOf<AiError>()
        val reports = mutableListOf<StreamReport>()

        RoutedAiClient(fake, env).stream(
            systemPrompt = "system",
            messages = listOf(message()),
            maxTokens = 100,
            onText = texts::add,
            onError = errors::add,
            onEnd = reports::add
        ).collect()

        assertEquals(listOf("first", "second"), fake.streamCalls)
        assertEquals(listOf("hello"), texts)
        assertTrue(errors.isEmpty())
        assertEquals("second", reports.single().answeredBy)
    }

    @Test
    fun `failure after text arrived does not switch model`() = runBlocking {
        val fake = FakeAiClient()
        val env = FakeEnvironment(defaultModel = "first").apply {
            fallbackModels = listOf("second")
        }
        val failure = AiError.Network("connection lost")
        fake.streamHandler = { _, callbacks ->
            callbacks.onText("partial")
            callbacks.onError(failure)
        }
        val texts = mutableListOf<String>()
        val errors = mutableListOf<AiError>()

        RoutedAiClient(fake, env).stream(
            systemPrompt = "system",
            messages = listOf(message()),
            maxTokens = 100,
            onText = texts::add,
            onError = errors::add
        ).collect()

        assertEquals(listOf("first"), fake.streamCalls)
        assertEquals(listOf("partial"), texts)
        assertEquals(listOf(failure), errors)
    }

    @Test
    fun `http 400 returns original failure without switching`() = runBlocking {
        val fake = FakeAiClient()
        val env = FakeEnvironment(defaultModel = "first").apply {
            fallbackModels = listOf("second")
        }
        val failure = AiError.Provider(400, "bad request")
        fake.completeHandler = { AiResult.Failure(failure) }

        val result = RoutedAiClient(fake, env).complete(
            systemPrompt = "system",
            messages = listOf(message()),
            maxTokens = 100
        )

        assertEquals(listOf("first"), fake.completeCalls)
        assertEquals(failure, (result as AiResult.Failure).error)
    }

    @Test
    fun `no configured fallbacks returns original error`() = runBlocking {
        val fake = FakeAiClient()
        val env = FakeEnvironment(defaultModel = "only")
        val failure = AiError.Provider(503, "unavailable")
        fake.streamHandler = { _, callbacks -> callbacks.onError(failure) }
        val errors = mutableListOf<AiError>()

        RoutedAiClient(fake, env).stream(
            systemPrompt = "system",
            messages = listOf(message()),
            maxTokens = 100,
            onText = {},
            onError = errors::add
        ).collect()

        assertEquals(listOf("only"), fake.streamCalls)
        assertEquals(listOf(failure), errors)
    }

    @Test
    fun `allowFallback false asks only the given model`() = runBlocking {
        val fake = FakeAiClient()
        val env = FakeEnvironment(defaultModel = "default").apply {
            fallbackModels = listOf("other")
            capabilityModels = mapOf(Capability.VISION to "seer")
            infos = mapOf(
                "chosen" to ModelInfo(
                    id = "chosen",
                    caps = setOf(Capability.CHAT),
                    source = InfoSource.SERVER
                )
            )
        }

        RoutedAiClient(fake, env).complete(
            systemPrompt = "system",
            messages = listOf(pictureMessage()),
            maxTokens = 100,
            model = "chosen",
            options = RequestOptions(allowFallback = false)
        )

        assertEquals(listOf("chosen"), fake.completeCalls)
    }

    @Test
    fun `picture switches a model known to lack vision to the vision model`() = runBlocking {
        val fake = FakeAiClient()
        val env = FakeEnvironment(defaultModel = "text").apply {
            capabilityModels = mapOf(Capability.VISION to "seer")
            infos = mapOf(
                "text" to ModelInfo(
                    id = "text",
                    caps = setOf(Capability.CHAT),
                    source = InfoSource.SERVER
                )
            )
        }

        val result = RoutedAiClient(fake, env).complete(
            systemPrompt = "system",
            messages = listOf(pictureMessage()),
            maxTokens = 100
        )

        assertEquals(listOf("seer"), fake.completeCalls)
        assertEquals("seer", (result as AiResult.Success).report?.answeredBy)
    }

    @Test
    fun `picture keeps a model whose lack of vision is only a name guess`() = runBlocking {
        val fake = FakeAiClient()
        val env = FakeEnvironment(defaultModel = "guessed").apply {
            capabilityModels = mapOf(Capability.VISION to "seer")
            infos = mapOf(
                "guessed" to ModelInfo(
                    id = "guessed",
                    caps = setOf(Capability.CHAT),
                    source = InfoSource.NAME
                )
            )
        }

        RoutedAiClient(fake, env).complete(
            systemPrompt = "system",
            messages = listOf(pictureMessage()),
            maxTokens = 100
        )

        assertEquals(listOf("guessed"), fake.completeCalls)
    }

    @Test
    fun `auto uses ranked order and tries the next model after failure`() = runBlocking {
        val fake = FakeAiClient()
        val env = FakeEnvironment(defaultModel = "default").apply {
            autoPreference = AutoPreference.QUALITY
            candidateList = listOf(
                candidate("low", 10),
                candidate("best", 100),
                candidate("middle", 50)
            )
        }
        fake.completeHandler = { model ->
            if (model == "best") {
                AiResult.Failure(AiError.Provider(503, "unavailable"))
            } else {
                AiResult.Success("answer from $model")
            }
        }

        val result = RoutedAiClient(fake, env).complete(
            systemPrompt = "system",
            messages = listOf(message()),
            maxTokens = 100,
            model = ServerPresets.AUTO_MODEL
        )

        assertEquals(listOf("best", "middle"), fake.completeCalls)
        assertEquals("answer from middle", (result as AiResult.Success).text)
        assertEquals("middle", result.report?.answeredBy)
    }

    @Test
    fun `over budget sends neither complete nor streaming requests`() = runBlocking {
        val fake = FakeAiClient()
        val budget = AiError.OverBudget(spentUsd = 12.0, limitUsd = 10.0)
        val env = FakeEnvironment(defaultModel = "first").apply {
            budgetError = budget
        }
        val client = RoutedAiClient(fake, env)

        val result = client.complete(
            systemPrompt = "system",
            messages = listOf(message()),
            maxTokens = 100
        )
        val errors = mutableListOf<AiError>()
        client.stream(
            systemPrompt = "system",
            messages = listOf(message()),
            maxTokens = 100,
            onText = {},
            onError = errors::add
        ).collect()

        assertEquals(budget, (result as AiResult.Failure).error)
        assertEquals(listOf(budget), errors)
        assertTrue(fake.completeCalls.isEmpty())
        assertTrue(fake.streamCalls.isEmpty())
        assertTrue(env.logs.isEmpty())
    }

    @Test
    fun `every complete attempt is logged with outcome and known cost`() = runBlocking {
        val fake = FakeAiClient()
        val env = FakeEnvironment(defaultModel = "first").apply {
            fallbackModels = listOf("second")
            costs = mapOf("second" to 0.125)
        }
        fake.completeHandler = { model ->
            when (model) {
                "first" -> AiResult.Failure(AiError.Provider(503, "unavailable"))
                "second" -> AiResult.Success(
                    text = "answer",
                    usage = TokenUsage(promptTokens = 11, completionTokens = 7)
                )
                else -> error("Unexpected model: $model")
            }
        }

        RoutedAiClient(fake, env).complete(
            systemPrompt = "system",
            messages = listOf(message()),
            maxTokens = 100,
            options = RequestOptions(feature = "test")
        )

        assertEquals(2, env.logs.size)
        val failed = env.logs[0]
        assertEquals("first", failed.model)
        assertEquals("test", failed.feature)
        assertFalse(failed.ok)
        assertEquals("HTTP 503", failed.error)
        assertNull(failed.costUsd)

        val succeeded = env.logs[1]
        assertEquals("second", succeeded.model)
        assertTrue(succeeded.ok)
        assertNull(succeeded.error)
        assertEquals(11, succeeded.promptTokens)
        assertEquals(7, succeeded.completionTokens)
        assertEquals(0.125, succeeded.costUsd ?: -1.0, 0.0)
    }

    @Test
    fun `cancelling the stream collector still writes exactly one log entry`() = runBlocking {
        val fake = FakeAiClient()
        val env = FakeEnvironment(defaultModel = "only")
        val receivedText = CompletableDeferred<Unit>()
        fake.streamHandler = { _, callbacks ->
            callbacks.onText("partial")
            awaitCancellation()
        }
        val errors = mutableListOf<AiError>()

        val job = launch {
            RoutedAiClient(fake, env).stream(
                systemPrompt = "system",
                messages = listOf(message()),
                maxTokens = 100,
                onText = { receivedText.complete(Unit) },
                onError = errors::add
            ).collect()
        }
        receivedText.await()
        job.cancelAndJoin()

        assertEquals(listOf("only"), fake.streamCalls)
        assertEquals(1, env.logs.size)
        assertEquals("only", env.logs.single().model)
        assertTrue(errors.isEmpty())
    }

    private fun message(): AiMessage = AiMessage(AiRole.USER, "question")

    private fun pictureMessage(): AiMessage = AiMessage(
        role = AiRole.USER,
        text = "describe this",
        images = listOf(AiImage(mimeType = "image/png", base64Data = "aGVsbG8="))
    )

    private fun candidate(key: String, quality: Int): ModelRouter.Candidate =
        ModelRouter.Candidate(
            key = key,
            info = ModelInfo(
                id = key,
                caps = setOf(Capability.CHAT),
                source = InfoSource.SERVER,
                quality = quality
            )
        )
}

private class FakeEnvironment(
    override val defaultModel: String
) : RoutedAiClient.Environment {
    var candidateList: List<ModelRouter.Candidate> = emptyList()
    var autoPreference: AutoPreference = AutoPreference.BALANCED
    var fallbackModels: List<String> = emptyList()
    var capabilityModels: Map<Capability, String> = emptyMap()
    var infos: Map<String, ModelInfo> = emptyMap()
    var costs: Map<String, Double> = emptyMap()
    var budgetError: AiError.OverBudget? = null
    val logs = mutableListOf<UsageEntry>()

    override suspend fun candidates(): List<ModelRouter.Candidate> = candidateList

    override fun preference(): AutoPreference = autoPreference

    override fun fallbacks(): List<String> = fallbackModels

    override fun modelFor(capability: Capability): String? = capabilityModels[capability]

    override fun infoOf(modelKey: String): ModelInfo? = infos[modelKey]

    override fun costOf(modelKey: String, usage: TokenUsage): Double? = costs[modelKey]

    override suspend fun overBudget(): AiError.OverBudget? = budgetError

    override suspend fun log(entry: UsageEntry) {
        logs += entry
    }
}

private class FakeAiClient : AiClient {
    val completeCalls = mutableListOf<String>()
    val streamCalls = mutableListOf<String>()

    var completeHandler: (String) -> AiResult = { model ->
        AiResult.Success("answer from $model")
    }
    var streamHandler: suspend (String, StreamCallbacks) -> Unit = { _, callbacks ->
        callbacks.onEnd(StreamReport(StopReason.COMPLETE))
    }

    override suspend fun complete(
        systemPrompt: String,
        messages: List<AiMessage>,
        maxTokens: Int,
        model: String?,
        options: RequestOptions
    ): AiResult {
        val key = model.orEmpty()
        completeCalls += key
        return completeHandler(key)
    }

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
        val key = model.orEmpty()
        streamCalls += key
        streamHandler(
            key,
            StreamCallbacks(
                onText = onText,
                onError = onError,
                onUsage = onUsage,
                onReasoning = onReasoning,
                onTruncated = onTruncated,
                onEnd = onEnd
            )
        )
    }

    override suspend fun listModels(): Result<ModelListing> =
        Result.failure(UnsupportedOperationException("Model listing is not used by these tests"))

    override suspend fun listModelsFor(config: ProviderConfig): Result<ModelListing> =
        Result.failure(UnsupportedOperationException("Model listing is not used by these tests"))

    override fun testHttpClient(): okhttp3.OkHttpClient = okhttp3.OkHttpClient()

    class StreamCallbacks(
        val onText: (String) -> Unit,
        val onError: (AiError) -> Unit,
        val onUsage: (TokenUsage) -> Unit,
        val onReasoning: (String) -> Unit,
        val onTruncated: () -> Unit,
        val onEnd: (StreamReport) -> Unit
    )
}
