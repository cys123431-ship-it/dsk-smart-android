package com.dskapp.data.chat

import com.dskapp.data.ai.StopReason
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Diagnostics for one finished answer, stored as JSON in MessageEntity.meta. */
@Serializable
data class AnswerMeta(
    val model: String = "",
    val effortSent: String? = null,
    val effortConfirmed: String? = null,
    val maxTokens: Int = 0,
    val limitedByServer: Boolean = false,
    val reasoningTokens: Int? = null,
    val firstTokenMs: Long? = null,
    val durationMs: Long = 0,
    val stop: String = "COMPLETE",
    val providerReason: String? = null,
    val continues: Int = 0,
    val costUsd: Double? = null,
    val receivedChars: Int = 0,
    val storedChars: Int = 0,
    /** Model that was chosen but could not answer, so [model] stepped in. */
    val insteadOf: String? = null
) {
    val stopReason: StopReason
        get() = StopReason.entries.firstOrNull {
            it.name.equals(stop.trim(), ignoreCase = true)
        } ?: StopReason.COMPLETE

    val canContinue: Boolean
        get() = stopReason in CONTINUABLE

    fun encode(): String = answerJson.encodeToString(AnswerMeta.serializer(), this)

    companion object {
        private val CONTINUABLE = setOf(
            StopReason.LENGTH,
            StopReason.INTERRUPTED,
            StopReason.NO_MARKER,
            StopReason.APP_CLOSED,
            StopReason.STOPPED
        )

        fun decode(text: String?): AnswerMeta? {
            if (text.isNullOrBlank()) return null
            return runCatching {
                answerJson.decodeFromString(AnswerMeta.serializer(), text)
            }.getOrNull()
        }
    }
}

/** Answer length presets that are translated into a system prompt addition. */
enum class AnswerDetail(val id: String, val label: String, val prompt: String) {
    DEFAULT("", "기본", ""),
    SHORT(
        "short",
        "짧게",
        "답변은 핵심만 짧고 간결하게 작성하세요. 결론과 가장 중요한 근거만 포함하고 반복되는 설명이나 긴 예시는 생략하세요."
    ),
    LONG(
        "long",
        "자세히",
        "답변은 가능한 한 자세히 작성하세요. 핵심 설명과 함께 배경, 단계별 과정, 구체적인 예시, 주의할 점을 포함하고 필요한 경우 비교나 요약도 덧붙이세요."
    )
}

/** Per-conversation answer settings. Stored as JSON in ConversationEntity.options. */
@Serializable
data class ConversationOptions(
    val effort: String? = null,
    val maxOutputTokens: Int? = null,
    val detail: String = "",
    val instructions: String = "",
    /** MCP servers of this conversation; null uses the ones switched on for every conversation. */
    val mcpServers: List<String>? = null,
    /** False keeps the model from using any tool here. */
    val useTools: Boolean = true
) {
    val isDefault: Boolean
        get() = effort == null &&
            maxOutputTokens == null &&
            detail.isBlank() &&
            instructions.isBlank() &&
            mcpServers == null &&
            useTools

    fun encode(): String = answerJson.encodeToString(ConversationOptions.serializer(), this)

    companion object {
        fun decode(text: String?): ConversationOptions {
            if (text.isNullOrBlank()) return ConversationOptions()
            return runCatching {
                answerJson.decodeFromString(ConversationOptions.serializer(), text)
            }.getOrDefault(ConversationOptions())
        }
    }
}

private val answerJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}
