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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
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
    private val modelHealth: ModelHealth = ModelHealth.None,
    private val capabilities: CapabilityMemory = CapabilityMemory.InMemory()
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

    private fun errorText(payload: String): String = runCatching {
        val envelope = ChatJson.decodeFromString(ChatErrorEnvelope.serializer(), payload)
        envelope.error?.message ?: envelope.message
    }.getOrNull() ?: payload

    /** The adjustable part of one call; a rejection changes it and the request is sent again. */
    private inner class Attempt(
        private val config: ProviderConfig,
        private val requested: Int,
        private val options: RequestOptions,
        val stream: Boolean
    ) {
        private val target = config.modelKey

        // Values the user typed for this server are sent as they are, so nothing can be learned
        // from a rejection of them and a retry would only repeat it.
        private val extraTokens = config.extraParams?.let { extra ->
            TOKEN_KEYS.firstNotNullOfOrNull { (extra[it] as? JsonPrimitive)?.intOrNull }
        }
        private val extraEffort = config.extraParams.orEmpty().keys.any { it in EFFORT_KEYS }

        var responses = usesResponses(config)
            private set
        var includeUsage = stream && !responses && serverKey(config) !in streamUsageUnsupported
            private set
        var tokens = extraTokens ?: capabilities.outputCap(target)?.let { minOf(it, requested) } ?: requested
            private set
        var effort = if (extraEffort) null else EffortNegotiator.pick(options.effort, capabilities.effort(target))
            private set
        var disableThinking = false
            private set
        private var resends = 0
        private var capRetries = 0
        private var contextRetries = 0

        val limited: Boolean get() = extraTokens == null && tokens < requested

        /** Learns from a rejection. True when the changed request is worth sending again. */
        fun adjust(status: Int, payload: String): Boolean {
            if (resends >= MAX_RESENDS) return false
            val changed = switchApi(status, payload) || dropUsage(status, payload) ||
                lowerTokens(status, payload) || lowerEffort(status, payload) ||
                turnThinkingOff(status, payload)
            if (changed) resends++
            return changed
        }

        private fun switchApi(status: Int, payload: String): Boolean {
            if (responses || !learnResponses(config, status, payload)) return false
            responses = true
            includeUsage = false
            return true
        }

        private fun dropUsage(status: Int, payload: String): Boolean {
            if (!includeUsage || status != 400 || !payload.contains("stream_options", ignoreCase = true)) return false
            streamUsageUnsupported.add(serverKey(config))
            includeUsage = false
            return true
        }

        private fun lowerTokens(status: Int, payload: String): Boolean {
            if (extraTokens != null || (status != 400 && status != 422)) return false
            val text = errorText(payload)
            if (capRetries < MAX_TOKEN_RETRIES) {
                ModelCatalog.outputLimitFrom(text, tokens)?.let { cap ->
                    capRetries++
                    capabilities.saveOutputCap(target, cap)
                    tokens = cap
                    return true
                }
            }
            if (contextRetries < MAX_TOKEN_RETRIES) {
                // Depends on how long this conversation is, so it is not remembered for the model.
                ModelCatalog.contextFitFrom(text, tokens)?.let { fit ->
                    contextRetries++
                    tokens = fit
                    return true
                }
            }
            return false
        }

        private fun lowerEffort(status: Int, payload: String): Boolean {
            val sent = effort ?: return false
            val learned = EffortNegotiator.learn(capabilities.effort(target), sent, status, errorText(payload))
                ?: return false
            capabilities.saveEffort(target, learned)
            effort = EffortNegotiator.pick(options.effort, learned)
            return true
        }

        private fun turnThinkingOff(status: Int, payload: String): Boolean {
            if (stream || responses || disableThinking || !isThinkingBudgetFailure(status, payload)) return false
            disableThinking = true
            effort = null
            return true
        }

        fun report(reason: String?, stop: StopReason, confirmed: String?, chars: Int) = StreamReport(
            stop = stop,
            sentEffort = effort,
            confirmedEffort = confirmed,
            maxTokens = tokens,
            maxTokensLimitedByServer = limited,
            providerReason = reason,
            receivedChars = chars
        )
    }

    private fun report(model: String, error: AiError) {
        if (error is AiError.ModelUnavailable) modelHealth.unavailable(model)
    }

    override suspend fun complete(
        systemPrompt: String,
        messages: List<AiMessage>,
        maxTokens: Int,
        model: String?,
        options: RequestOptions
    ): AiResult = withContext(Dispatchers.IO) {
        val config = configProvider(model)
        if (!config.isComplete) return@withContext AiResult.Failure(AiError.NotConfigured)

        val target = config.modelKey
        val attempt = Attempt(config, maxTokens, options, stream = false)

        try {
            var reply = fetch(apiRequest(config, attempt, systemPrompt, messages))
            while (!reply.ok && attempt.adjust(reply.code, reply.body)) {
                reply = fetch(apiRequest(config, attempt, systemPrompt, messages))
            }

            if (reply.ok) {
                val result = if (attempt.responses) {
                    parseResponsesCompleteResponse(reply.body, attempt)
                } else {
                    parseCompleteResponse(reply.body, attempt)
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

    private fun parseCompleteResponse(payload: String, attempt: Attempt): AiResult {
        val parsed = runCatching {
            ChatJson.decodeFromString(ChatResponse.serializer(), payload)
        }.getOrNull() ?: return invalidResponse()

        val usage = parsed.usage?.toTokenUsage()?.also(usageRecorder)
        val text = parsed.text()
        if (text.isNotBlank()) {
            val reason = parsed.choices.firstOrNull()?.finishReason
            return AiResult.Success(text, usage, attempt.report(reason, stopReasonFor(reason), null, text.length))
        }
        return emptyAnswer(parsed.thinkingText().isNotBlank(), "max_tokens")
    }

    private fun parseResponsesCompleteResponse(payload: String, attempt: Attempt): AiResult {
        val parsed = runCatching {
            ChatJson.decodeFromString(ResponsesResponse.serializer(), payload)
        }.getOrNull() ?: return invalidResponse()

        val usage = parsed.usage?.toTokenUsage()?.also(usageRecorder)
        if (parsed.status == "failed") {
            return AiResult.Failure(responseFailure(parsed.error?.message))
        }
        val text = parsed.text()
        if (text.isNotBlank()) {
            val reason = parsed.incompleteDetails?.reason
            val stop = if (parsed.status == "incomplete") stopReasonFor(reason) else StopReason.COMPLETE
            return AiResult.Success(text, usage, attempt.report(reason, stop, parsed.reasoning?.effort, text.length))
        }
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
            if (!config.isReachable) {
                return@withContext Result.failure<ModelListing>(
                    IllegalStateException("설정이 필요합니다.")
                )
            }
            try {
                val request = Request.Builder()
                    .url(config.endpoint("models"))
                    .authorize(config)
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
        options: RequestOptions,
        onText: (String) -> Unit,
        onError: (AiError) -> Unit,
        onUsage: (TokenUsage) -> Unit,
        onReasoning: (String) -> Unit,
        onTruncated: () -> Unit,
        onEnd: (StreamReport) -> Unit
    ): Flow<Unit> = flow<Unit> {
        val config = configProvider(model)
        if (!config.isComplete) {
            onError(AiError.NotConfigured)
            return@flow
        }

        val attempt = Attempt(config, maxTokens, options, stream = true)

        // A long answer may take longer than the client's overall limit. The read timeout
        // still ends a connection that has gone silent.
        fun newCall(): Call = client.newCall(apiRequest(config, attempt, systemPrompt, messages))
            .also { it.timeout().timeout(0, TimeUnit.SECONDS) }

        val sink = StreamSink(config.modelKey, attempt, onText, onReasoning)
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
                while (readStream(current.get(), attempt, sink)) {
                    currentCoroutineContext().ensureActive()
                    current.set(newCall())
                    currentCoroutineContext().ensureActive()
                }
            } finally {
                guard.cancel()
            }
        }

        sink.usage?.let {
            usageRecorder(it)
            onUsage(it)
        }
        val error = sink.error
        if (error != null) {
            report(config.modelKey, error)
            onError(error)
        } else {
            val end = sink.report()
            if (end.stop == StopReason.LENGTH) onTruncated()
            onEnd(end)
        }
    }.flowOn(Dispatchers.IO)

    /** Collects what one stream reports, so the end is announced once and in one place. */
    private inner class StreamSink(
        val target: String,
        private val attempt: Attempt,
        private val onText: (String) -> Unit,
        private val onReasoning: (String) -> Unit
    ) {
        /** Only the last one counts: some servers send running totals in every chunk. */
        var usage: TokenUsage? = null
        var error: AiError? = null
        var reason: String? = null
        var confirmedEffort: String? = null

        /** Set by an explicit end marker; the reason alone also ends an answer. */
        var completed = false
        var broken = false
        private var chars = 0
        private var thought = false

        val started: Boolean get() = chars > 0 || thought
        val ended: Boolean get() = completed || reason != null

        fun text(delta: String?) {
            if (delta.isNullOrEmpty()) return
            if (chars == 0) modelHealth.worked(target)
            chars += delta.length
            onText(delta)
        }

        fun reasoning(delta: String?) {
            if (delta.isNullOrEmpty()) return
            thought = true
            onReasoning(delta)
        }

        fun report(): StreamReport {
            val stop = when {
                reason != null -> stopReasonFor(reason)
                completed -> StopReason.COMPLETE
                broken -> StopReason.INTERRUPTED
                else -> StopReason.NO_MARKER
            }
            return attempt.report(reason, stop, confirmedEffort, chars)
        }
    }

    /**
     * Reads one response into [sink]. True when the server rejected the request and [attempt]
     * was changed for another try; that is decided before any text was delivered.
     */
    private suspend fun readStream(call: Call, attempt: Attempt, sink: StreamSink): Boolean {
        try {
            currentCoroutineContext().ensureActive()
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val payload = response.body?.string().orEmpty()
                    if (attempt.adjust(response.code, payload)) return true
                    sink.error = parseError(response.code, payload, sink.target)
                    return false
                }

                val source = response.body?.source() ?: return false
                var heardAt = System.nanoTime()
                while (sink.error == null) {
                    currentCoroutineContext().ensureActive()
                    val line = source.readUtf8Line() ?: break
                    val payload = if (line.startsWith("data:")) line.removePrefix("data:").trim() else ""
                    if (payload.isEmpty()) {
                        if (System.nanoTime() - heardAt > SILENCE_LIMIT_MS * 1_000_000) throw IOException("no data")
                        continue
                    }
                    heardAt = System.nanoTime()
                    if (payload == DONE_SENTINEL) {
                        sink.completed = true
                        break
                    }
                    if (attempt.responses) {
                        if (readResponsesEvent(payload, sink)) break
                    } else {
                        readChatChunk(payload, sink)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            when {
                // Everything had arrived; only the closing marker was lost.
                sink.ended -> Unit
                sink.started -> sink.broken = true
                else -> sink.error = AiError.Network("서버에 연결하지 못했습니다.")
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            sink.error = AiError.Unexpected("AI 응답을 처리하지 못했습니다.")
        }
        return false
    }

    private fun readChatChunk(payload: String, sink: StreamSink) {
        val chunk = runCatching {
            ChatJson.decodeFromString(ChatStreamChunk.serializer(), payload)
        }.getOrNull() ?: return
        if (chunk.error != null) {
            sink.error = responseFailure(chunk.error.message)
            return
        }
        val choice = chunk.choices.firstOrNull()
        val delta = choice?.delta
        sink.reasoning(delta?.reasoningContent ?: delta?.thinking ?: delta?.reasoning)
        sink.text(delta?.content)
        // Usage follows in a later chunk, so reading goes on.
        choice?.finishReason?.takeIf { it.isNotBlank() }?.let { sink.reason = it }
        chunk.usage?.let { sink.usage = it.toTokenUsage() }
    }

    /** True when the event ends the answer. */
    private fun readResponsesEvent(payload: String, sink: StreamSink): Boolean {
        val event = runCatching {
            ChatJson.decodeFromString(ResponsesStreamEvent.serializer(), payload)
        }.getOrNull() ?: return false
        event.response?.reasoning?.effort?.let { sink.confirmedEffort = it }
        event.response?.usage?.let { sink.usage = it.toTokenUsage() }
        when (event.type) {
            "response.output_text.delta" -> sink.text(event.delta)
            "response.reasoning_summary_text.delta",
            "response.reasoning_text.delta" -> sink.reasoning(event.delta)
            "response.completed" -> {
                sink.completed = true
                return true
            }
            "response.incomplete" -> {
                sink.reason = event.response?.incompleteDetails?.reason
                return true
            }
            "response.failed", "error" -> {
                sink.error = responseFailure(
                    event.response?.error?.message ?: event.error?.message ?: event.message
                )
                return true
            }
        }
        return false
    }

    override fun testHttpClient(): OkHttpClient = client

    private fun apiRequest(
        config: ProviderConfig,
        attempt: Attempt,
        systemPrompt: String,
        messages: List<AiMessage>
    ): Request {
        val path: String
        val body: JsonObject
        if (attempt.responses) {
            path = "responses"
            body = ChatJson.encodeToJsonElement(
                ResponsesRequest.serializer(),
                ResponsesRequest(
                    model = config.model,
                    instructions = systemPrompt.takeIf { it.isNotBlank() },
                    input = messages.mapNotNull(::responsesRequestMessage),
                    maxOutputTokens = attempt.tokens,
                    stream = attempt.stream,
                    reasoning = attempt.effort?.let { ResponsesReasoning(it.wire) }
                )
            ).jsonObject
        } else {
            path = "chat/completions"
            body = ChatJson.encodeToJsonElement(
                ChatRequest.serializer(),
                buildChatRequest(config, attempt, systemPrompt, messages)
            ).jsonObject
        }
        val extra = config.extraParams.orEmpty().filterKeys { it !in PROTECTED_KEYS }
        return Request.Builder()
            .url(config.endpoint(path))
            .authorize(config)
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", if (attempt.stream) "text/event-stream" else "application/json")
            .post(JsonObject(body + extra).toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
    }

    private fun buildChatRequest(
        config: ProviderConfig,
        attempt: Attempt,
        systemPrompt: String,
        messages: List<AiMessage>
    ) = ChatRequest(
        model = config.model,
        messages = buildList {
            val system = if (attempt.disableThinking) systemPrompt + "\n\n/no_think" else systemPrompt
            chatRequestMessage("system", system)?.let(::add)
            messages.forEach { message ->
                val role = when (message.role) {
                    AiRole.USER -> "user"
                    AiRole.ASSISTANT -> "assistant"
                }
                chatRequestMessage(role, message.text, message.images.map { it.toDataUri() })?.let(::add)
            }
        },
        maxTokens = attempt.tokens,
        stream = attempt.stream,
        streamOptions = if (attempt.includeUsage) StreamOptions(includeUsage = true) else null,
        reasoningEffort = attempt.effort?.wire,
        chatTemplateKwargs = if (attempt.disableThinking) {
            JsonObject(mapOf("enable_thinking" to JsonPrimitive(false), "thinking" to JsonPrimitive(false)))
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
        // "temperature is not supported with this model" is about the parameter, not the model.
        val aboutParameter = PARAMETER_PHRASES.any { lower.contains(it) }
        val missing = MISSING_WORDS.any { lower.contains(it) && !(aboutParameter && it == "not supported") }
        if (!aboutModel || !missing) return null
        val name = MODEL_NAME.find(text)?.groupValues?.get(1).orEmpty()
        return AiError.ModelUnavailable(name)
    }

    private fun Request.Builder.authorize(config: ProviderConfig) = apply {
        if (config.apiKey.isNotBlank()) addHeader("Authorization", "Bearer ${config.apiKey}")
    }

    companion object {
        private val MISSING_WORDS = listOf(
            "not found", "does not exist", "not exist", "not available", "unavailable",
            "model_not_found", "unknown model", "invalid model", "no such model", "not supported"
        )
        private val PARAMETER_PHRASES = listOf("with this model", "by this model", "for this model", "parameter")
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

        private const val MAX_RESENDS = 8
        private val TOKEN_KEYS = listOf("max_tokens", "max_completion_tokens", "max_output_tokens")
        private val EFFORT_KEYS = setOf("reasoning_effort", "reasoning")

        /** Relays keep a dead request open with comment lines, which the read timeout never sees. */
        private const val SILENCE_LIMIT_MS = 10 * 60_000L
        private const val MAX_TOKEN_RETRIES = 2

        /** Overwriting these from the extra parameters would send something else than the screen shows. */
        private val PROTECTED_KEYS =
            setOf("model", "messages", "input", "instructions", "stream", "stream_options")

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
