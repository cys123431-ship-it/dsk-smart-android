package com.dskapp.data.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Supports OpenAI-compatible Chat Completions and Responses endpoints.
 *
 * [configProvider] resolves the call's application model key on every request.
 * [usageRecorder] receives token counts for answers, titles and summaries.
 */
class OpenAiCompatibleClient(
    private val client: OkHttpClient,
    private val configProvider: (String?) -> ProviderConfig,
    private val usageRecorder: (TokenUsage) -> Unit = {},
    private val modelHealth: ModelHealth = ModelHealth.None
) : AiClient {

    interface ModelHealth {
        fun unavailable(model: String)
        fun worked(model: String)

        object None : ModelHealth {
            override fun unavailable(model: String) = Unit
            override fun worked(model: String) = Unit
        }
    }

    /** Provider capabilities are isolated by normalized base URL. */
    private val streamUsageUnsupported = ConcurrentHashMap.newKeySet<String>()
    private val learnedResponses = ConcurrentHashMap.newKeySet<String>()

    /** Output caps are isolated by application model key, including its server prefix. */
    private val outputCaps = ConcurrentHashMap<String, Int>()

    private fun serverKey(config: ProviderConfig): String = config.baseUrl.trimEnd('/')

    private fun usesResponses(config: ProviderConfig): Boolean = when (config.apiType) {
        ApiType.RESPONSES -> true
        ApiType.CHAT -> false
        ApiType.AUTO -> serverKey(config) in learnedResponses
    }

    /** A retry is allowed only for an explicit Responses API rejection in AUTO mode. */
    private fun learnResponses(config: ProviderConfig, status: Int, payload: String): Boolean {
        if (config.apiType != ApiType.AUTO) return false
        if (status != 400 && status != 404 && status != 405 && status != 410) return false
        if (!payload.lowercase(Locale.ROOT).contains("responses")) return false
        learnedResponses.add(serverKey(config))
        return true
    }

    private fun cappedTokens(model: String, requested: Int): Int =
        outputCaps[model]?.let { minOf(it, requested) } ?: requested

    private fun learnOutputCap(model: String, status: Int, payload: String, requested: Int): Int? {
        if (status != 400 && status != 422) return null
        val text = runCatching {
            val envelope = ChatJson.decodeFromString(ChatErrorEnvelope.serializer(), payload)
            envelope.error?.message ?: envelope.message
        }.getOrNull() ?: payload
        val cap = ModelCatalog.outputLimitFrom(text, requested) ?: return null
        outputCaps[model] = cap
        return cap
    }

    private fun report(model: String, error: AiError) {
        if (error is AiError.ModelUnavailable) modelHealth.unavailable(model)
    }

    override suspend fun complete(
        systemPrompt: String,
        messages: List<AiMessage>,
        maxTokens: Int,
        model: String?
    ): AiResult = withContext(Dispatchers.IO) {
        val config = configProvider(model)
        if (!config.isComplete) return@withContext AiResult.Failure(AiError.NotConfigured)

        val target = config.modelKey
        var tokens = cappedTokens(target, maxTokens)
        var responses = usesResponses(config)
        var disableThinking = false

        fun newRequest(): Request = apiRequest(
            config = config,
            responses = responses,
            systemPrompt = systemPrompt,
            messages = messages,
            maxTokens = tokens,
            stream = false,
            includeUsage = false,
            disableThinking = disableThinking
        )

        try {
            var reply = fetch(newRequest())
            var capRetried = false
            var thinkingRetried = false

            while (!reply.ok) {
                if (!responses && learnResponses(config, reply.code, reply.body)) {
                    responses = true
                    reply = fetch(newRequest())
                    continue
                }

                val cap = if (!capRetried) {
                    learnOutputCap(target, reply.code, reply.body, tokens)
                } else {
                    null
                }
                if (cap != null) {
                    capRetried = true
                    tokens = cap
                    reply = fetch(newRequest())
                    continue
                }

                if (!responses && !thinkingRetried &&
                    isThinkingBudgetFailure(reply.code, reply.body)
                ) {
                    thinkingRetried = true
                    disableThinking = true
                    reply = fetch(newRequest())
                    continue
                }
                break
            }

            if (reply.ok) {
                val result = if (responses) {
                    parseResponsesCompleteResponse(reply.body)
                } else {
                    parseCompleteResponse(reply.body)
                }
                result.also {
                    if (it is AiResult.Success) modelHealth.worked(target)
                }
            } else {
                val error = parseError(reply.code, reply.body, target)
                report(target, error)
                AiResult.Failure(error)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            AiResult.Failure(AiError.Network("서버에 연결하지 못했습니다."))
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            AiResult.Failure(AiError.Unexpected("AI 요청을 처리하지 못했습니다."))
        }
    }

    private class HttpReply(val code: Int, val ok: Boolean, val body: String)

    /** The guard aborts blocking socket I/O when the calling coroutine is cancelled. */
    private suspend fun fetch(request: Request): HttpReply = coroutineScope {
        currentCoroutineContext().ensureActive()
        val call = client.newCall(request)
        val guard = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            val reply = call.execute().use { response ->
                HttpReply(response.code, response.isSuccessful, response.body?.string().orEmpty())
            }
            currentCoroutineContext().ensureActive()
            reply
        } finally {
            guard.cancel()
        }
    }

    private fun parseCompleteResponse(payload: String): AiResult {
        val parsed = runCatching {
            ChatJson.decodeFromString(ChatResponse.serializer(), payload)
        }.getOrNull() ?: return invalidResponse()

        val usage = parsed.usage?.toTokenUsage()?.also(usageRecorder)
        val text = parsed.text()
        if (text.isNotBlank()) return AiResult.Success(text, usage)
        return emptyAnswer(parsed.thinkingText().isNotBlank(), "max_tokens")
    }

    private fun parseResponsesCompleteResponse(payload: String): AiResult {
        val parsed = runCatching {
            ChatJson.decodeFromString(ResponsesResponse.serializer(), payload)
        }.getOrNull() ?: return invalidResponse()

        val usage = parsed.usage?.toTokenUsage()?.also(usageRecorder)
        if (parsed.status == "failed") {
            return AiResult.Failure(responseFailure(parsed.error?.message))
        }
        val text = parsed.text()
        if (text.isNotBlank()) return AiResult.Success(text, usage)
        return emptyAnswer(parsed.thinkingText().isNotBlank(), "max_output_tokens")
    }

    private fun invalidResponse(): AiResult.Failure = AiResult.Failure(
        AiError.Unexpected("AI 응답 형식을 해석하지 못했습니다.")
    )

    private fun emptyAnswer(thinkingOnly: Boolean, tokenParameter: String): AiResult.Failure =
        AiResult.Failure(
            AiError.Unexpected(
                if (thinkingOnly) {
                    "AI 모델이 생각만 하고 답을 내지 않았습니다. " +
                        "응답 길이($tokenParameter)가 추론 토큰으로 모두 쓰였을 수 있습니다."
                } else {
                    "AI 모델이 빈 응답을 보냈습니다. 모델 이름과 서버 응답을 확인해 주세요."
                }
            )
        )

    private fun responseFailure(message: String?): AiError.Provider =
        AiError.Provider(502, message ?: "AI 서버에서 응답을 만들지 못했습니다.")

    private fun isThinkingBudgetFailure(status: Int, payload: String): Boolean {
        if (status != 400 && status != 422) return false
        val lower = payload.lowercase(Locale.ROOT)
        return lower.contains("max_tokens") || lower.contains("finish_reason") ||
            lower.contains("reasoning") || lower.contains("thinking")
    }

    override suspend fun listModels(): Result<ModelListing> =
        listModelsFor(configProvider(null))

    override suspend fun listModelsFor(config: ProviderConfig): Result<ModelListing> =
        withContext(Dispatchers.IO) {
            if (config.baseUrl.isBlank() || config.apiKey.isBlank()) {
                return@withContext Result.failure<ModelListing>(
                    IllegalStateException("설정이 필요합니다.")
                )
            }
            try {
                val request = Request.Builder()
                    .url(config.endpoint("models"))
                    .addHeader("Authorization", "Bearer ${config.apiKey}")
                    .get()
                    .build()
                val reply = fetch(request)
                if (!reply.ok) {
                    Result.failure<ModelListing>(
                        IllegalStateException("모델 목록을 가져오지 못했습니다 (${reply.code})")
                    )
                } else {
                    Result.success(ModelCatalog.listing(ModelCatalog.parse(reply.body)))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                Result.failure<ModelListing>(
                    IllegalStateException("모델 목록을 가져오지 못했습니다.")
                )
            }
        }

    override fun stream(
        systemPrompt: String,
        messages: List<AiMessage>,
        maxTokens: Int,
        model: String?,
        onText: (String) -> Unit,
        onError: (AiError) -> Unit,
        onUsage: (TokenUsage) -> Unit,
        onReasoning: (String) -> Unit,
        onTruncated: () -> Unit
    ): Flow<Unit> = flow<Unit> {
        val config = configProvider(model)
        if (!config.isComplete) {
            onError(AiError.NotConfigured)
            return@flow
        }

        var tokens = cappedTokens(config.modelKey, maxTokens)
        var responses = usesResponses(config)
        var includeUsage = !responses && serverKey(config) !in streamUsageUnsupported

        fun newCall(): Call = client.newCall(
            apiRequest(
                config = config,
                responses = responses,
                systemPrompt = systemPrompt,
                messages = messages,
                maxTokens = tokens,
                stream = true,
                includeUsage = includeUsage
            )
        )

        val reportUsage: (TokenUsage) -> Unit = { usage ->
            usageRecorder(usage)
            onUsage(usage)
        }

        val current = AtomicReference(newCall())
        coroutineScope {
            val guard = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    current.get().cancel()
                }
            }
            try {
                var capRetried = false
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val outcome = readStream(
                        call = current.get(),
                        config = config,
                        responses = responses,
                        includeUsage = includeUsage,
                        maxTokens = tokens,
                        allowCapRetry = !capRetried,
                        onText = onText,
                        onError = onError,
                        onUsage = reportUsage,
                        onReasoning = onReasoning,
                        onTruncated = onTruncated
                    )
                    when (outcome) {
                        StreamOutcome.Done -> break
                        StreamOutcome.RetryResponses -> {
                            responses = true
                            includeUsage = false
                        }
                        StreamOutcome.RetryWithoutUsage -> {
                            streamUsageUnsupported.add(serverKey(config))
                            includeUsage = false
                        }
                        is StreamOutcome.RetryWithCap -> {
                            capRetried = true
                            tokens = outcome.maxTokens
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    current.set(newCall())
                    currentCoroutineContext().ensureActive()
                }
            } finally {
                guard.cancel()
            }
        }
    }.flowOn(Dispatchers.IO)

    private sealed interface StreamOutcome {
        data object Done : StreamOutcome
        data object RetryResponses : StreamOutcome
        data object RetryWithoutUsage : StreamOutcome
        data class RetryWithCap(val maxTokens: Int) : StreamOutcome
    }

    /** Retries are decided only from an HTTP rejection, before any SSE text is delivered. */
    private suspend fun readStream(
        call: Call,
        config: ProviderConfig,
        responses: Boolean,
        includeUsage: Boolean,
        maxTokens: Int,
        allowCapRetry: Boolean,
        onText: (String) -> Unit,
        onError: (AiError) -> Unit,
        onUsage: (TokenUsage) -> Unit,
        onReasoning: (String) -> Unit,
        onTruncated: () -> Unit
    ): StreamOutcome {
        val target = config.modelKey
        try {
            currentCoroutineContext().ensureActive()
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val payload = response.body?.string().orEmpty()
                    if (!responses && learnResponses(config, response.code, payload)) {
                        return StreamOutcome.RetryResponses
                    }
                    if (!responses && includeUsage && response.code == 400 &&
                        payload.contains("stream_options", ignoreCase = true)
                    ) {
                        return StreamOutcome.RetryWithoutUsage
                    }
                    if (allowCapRetry) {
                        learnOutputCap(target, response.code, payload, maxTokens)?.let { cap ->
                            return StreamOutcome.RetryWithCap(cap)
                        }
                    }
                    val error = parseError(response.code, payload, target)
                    report(target, error)
                    onError(error)
                    return StreamOutcome.Done
                }

                val source = response.body?.source() ?: return StreamOutcome.Done
                var answered = false

                fun deliverText(text: String?) {
                    if (text.isNullOrEmpty()) return
                    onText(text)
                    if (!answered) {
                        answered = true
                        modelHealth.worked(target)
                    }
                }

                while (true) {
                    currentCoroutineContext().ensureActive()
                    val line = source.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val payload = line.removePrefix("data:").trim()
                    if (payload.isEmpty()) continue
                    if (payload == DONE_SENTINEL) break

                    if (responses) {
                        val event = runCatching {
                            ChatJson.decodeFromString(ResponsesStreamEvent.serializer(), payload)
                        }.getOrNull() ?: continue
                        when (event.type) {
                            "response.output_text.delta" -> deliverText(event.delta)
                            "response.reasoning_summary_text.delta",
                            "response.reasoning_text.delta" -> {
                                event.delta?.takeIf { it.isNotEmpty() }?.let(onReasoning)
                            }
                            "response.completed" -> {
                                event.response?.usage?.let { onUsage(it.toTokenUsage()) }
                                return StreamOutcome.Done
                            }
                            "response.incomplete" -> {
                                if (event.response?.incompleteDetails?.reason == "max_output_tokens") {
                                    onTruncated()
                                }
                                event.response?.usage?.let { onUsage(it.toTokenUsage()) }
                                return StreamOutcome.Done
                            }
                            "response.failed", "error" -> {
                                val message = event.response?.error?.message
                                    ?: event.error?.message
                                    ?: event.message
                                onError(responseFailure(message))
                                return StreamOutcome.Done
                            }
                        }
                    } else {
                        val chunk = runCatching {
                            ChatJson.decodeFromString(ChatStreamChunk.serializer(), payload)
                        }.getOrNull() ?: continue
                        val choice = chunk.choices.firstOrNull()
                        val delta = choice?.delta
                        (delta?.reasoningContent ?: delta?.thinking ?: delta?.reasoning)
                            ?.takeIf { it.isNotEmpty() }
                            ?.let(onReasoning)
                        deliverText(delta?.content)
                        if (choice?.finishReason.equals("length", ignoreCase = true)) {
                            onTruncated()
                        }
                        chunk.usage?.let { onUsage(it.toTokenUsage()) }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            if (!call.isCanceled()) onError(AiError.Network("서버에 연결하지 못했습니다."))
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            onError(AiError.Unexpected("AI 응답을 처리하지 못했습니다."))
        }
        return StreamOutcome.Done
    }

    override fun testHttpClient(): OkHttpClient = client

    private fun apiRequest(
        config: ProviderConfig,
        responses: Boolean,
        systemPrompt: String,
        messages: List<AiMessage>,
        maxTokens: Int,
        stream: Boolean,
        includeUsage: Boolean,
        disableThinking: Boolean = false
    ): Request {
        val path: String
        val payload: String
        if (responses) {
            path = "responses"
            payload = ChatJson.encodeToString(
                ResponsesRequest.serializer(),
                ResponsesRequest(
                    model = config.model,
                    instructions = systemPrompt.takeIf { it.isNotBlank() },
                    input = messages.mapNotNull(::responsesRequestMessage),
                    maxOutputTokens = maxTokens,
                    stream = stream
                )
            )
        } else {
            path = "chat/completions"
            payload = ChatJson.encodeToString(
                ChatRequest.serializer(),
                buildChatRequest(
                    config, systemPrompt, messages, maxTokens, stream, includeUsage, disableThinking
                )
            )
        }
        return Request.Builder()
            .url(config.endpoint(path))
            .addHeader("Authorization", "Bearer ${config.apiKey}")
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", if (stream) "text/event-stream" else "application/json")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()
    }

    private fun buildChatRequest(
        config: ProviderConfig,
        systemPrompt: String,
        messages: List<AiMessage>,
        maxTokens: Int,
        stream: Boolean,
        includeUsage: Boolean,
        disableThinking: Boolean
    ) = ChatRequest(
        model = config.model,
        messages = buildList {
            val system = if (disableThinking) systemPrompt + "\n\n/no_think" else systemPrompt
            chatRequestMessage("system", system)?.let(::add)
            messages.forEach { message ->
                val role = when (message.role) {
                    AiRole.USER -> "user"
                    AiRole.ASSISTANT -> "assistant"
                }
                chatRequestMessage(role, message.text, message.images.map { it.toDataUri() })?.let(::add)
            }
        },
        maxTokens = maxTokens,
        stream = stream,
        streamOptions = if (stream && includeUsage) StreamOptions(includeUsage = true) else null,
        chatTemplateKwargs = if (disableThinking) {
            kotlinx.serialization.json.buildJsonObject {
                put("enable_thinking", kotlinx.serialization.json.JsonPrimitive(false))
                put("thinking", kotlinx.serialization.json.JsonPrimitive(false))
            }
        } else {
            null
        }
    )

    /** Prefers the provider's own message and uses the application key as the fallback ID. */
    internal fun parseError(status: Int, payload: String, model: String? = null): AiError {
        val providerMessage = runCatching {
            val envelope = ChatJson.decodeFromString(ChatErrorEnvelope.serializer(), payload)
            envelope.error?.message ?: envelope.message
        }.getOrNull()
        val text = providerMessage ?: payload
        modelUnavailable(status, text)?.let { found ->
            return if (found.model.isBlank() && !model.isNullOrBlank()) {
                found.copy(model = model)
            } else {
                found
            }
        }
        if (status >= 500 && ROUTE_DOWN_WORDS.any { text.lowercase(Locale.ROOT).contains(it) }) {
            return AiError.ModelUnavailable(model.orEmpty(), serverSide = true)
        }
        return when (status) {
            401, 403 -> AiError.Unauthorized(providerMessage ?: "인증 실패")
            429 -> AiError.RateLimited(providerMessage ?: "요청 한도 초과")
            in 500..599 -> AiError.Provider(status, providerMessage ?: "서버 오류")
            else -> AiError.Provider(status, providerMessage ?: "요청 실패")
        }
    }

    private fun modelUnavailable(status: Int, text: String): AiError.ModelUnavailable? {
        if (status != 400 && status != 404 && status != 422) return null
        val lower = text.lowercase(Locale.ROOT)
        val aboutModel = lower.contains("model")
        val missing = MISSING_WORDS.any { lower.contains(it) }
        if (!aboutModel || !missing) return null
        val name = MODEL_NAME.find(text)?.groupValues?.get(1).orEmpty()
        return AiError.ModelUnavailable(name)
    }

    companion object {
        private val MISSING_WORDS = listOf(
            "not found", "does not exist", "not exist", "not available", "unavailable",
            "model_not_found", "unknown model", "invalid model", "no such model", "not supported"
        )
        private val ROUTE_DOWN_WORDS = listOf(
            "route is unavailable", "unavailable for this deployment", "no deployment",
            "deployment not found", "deployment is unavailable"
        )
        private val MODEL_NAME = Regex("""[Mm]odel\s*[:=]?\s*['"`]([^'"`]{1,200})['"`]""")

        const val DEFAULT_BASE_URL = "https://api.river.ai/v1"
        const val DEFAULT_MODEL = "deepseek-ai/DeepSeek-V4.1-Flash"

        val SUGGESTED_MODELS = listOf(
            "deepseek-ai/DeepSeek-V4.1-Flash",
            "deepseek-ai/DeepSeek-V4.1-Flash-1017",
            "moonshotai/Kimi-K3",
            "zai-org/GLM-5.3-Flash",
            "GLM-5.3",
            "Qwen/Qwen3.8-27B-FP8",
            "nvidia/NVIDIA-Nemotron-3.5-Super-VL-120B-A12B-NVFP4"
        )

        private const val DONE_SENTINEL = "[DONE]"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .readTimeout(300, TimeUnit.SECONDS)
            .callTimeout(600, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
