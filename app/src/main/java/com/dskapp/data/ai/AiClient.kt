package com.dskapp.data.ai

import kotlinx.coroutines.flow.Flow

/**
 * The single seam between the app and whatever runs the model.
 *
 * [OpenAiCompatibleClient] supports OpenAI-compatible Chat Completions and Responses APIs.
 * Each call resolves its server, credentials and wire model ID from user settings.
 *
 * The model argument overrides the default model for one call and may be a qualified
 * application model key, such as "@freegg/gpt-6.1-sol".
 */
interface AiClient {

    /** Non-streaming call. Returns the full answer once the model finishes. */
    suspend fun complete(
        systemPrompt: String,
        messages: List<AiMessage>,
        maxTokens: Int = DEFAULT_MAX_TOKENS,
        model: String? = null,
        options: RequestOptions = RequestOptions()
    ): AiResult

    /**
     * Streaming call. Emits incremental text deltas through [onText] and reports problems
     * through [onError] so callers can keep partial text on screen. [onUsage] fires once at
     * the end when the server reports token counts. [onReasoning] receives the model's
     * thinking when the server streams it separately from the answer. [onTruncated] fires
     * when the server stopped because the answer hit the token limit (finish_reason
     * "length"), so the caller can say the text was cut off instead of looking finished.
     * [onEnd] fires once with the reason the answer ended, unless [onError] was called.
     */
    fun stream(
        systemPrompt: String,
        messages: List<AiMessage>,
        maxTokens: Int = DEFAULT_MAX_TOKENS,
        model: String? = null,
        options: RequestOptions = RequestOptions(),
        onText: (String) -> Unit,
        onError: (AiError) -> Unit,
        onUsage: (TokenUsage) -> Unit = {},
        onReasoning: (String) -> Unit = {},
        onTruncated: () -> Unit = {},
        onEnd: (StreamReport) -> Unit = {}
    ): Flow<Unit>

    /**
     * Reads GET /models using the default provider configuration.
     * [ModelListing.chat] excludes embedding / rerank / OCR / speech models.
     */
    suspend fun listModels(): Result<ModelListing>

    /**
     * Reads GET /models for a specific server, independently of the default model.
     * Only the base URL and API key are required; [ProviderConfig.model] may be empty.
     */
    suspend fun listModelsFor(config: ProviderConfig): Result<ModelListing>

    /**
     * HTTP client used for one-off checks (the Settings "연결 테스트") so a test against
     * not-yet-saved values reuses the same connection pool, timeouts and TLS config.
     */
    fun testHttpClient(): okhttp3.OkHttpClient

    companion object {
        const val DEFAULT_MAX_TOKENS = 8192

        /** Asked for when the user sets no limit; lowered to the model's own limit if rejected. */
        const val AUTO_MAX_TOKENS = 32768
    }
}
