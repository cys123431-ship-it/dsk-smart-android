package com.dskapp.data.ai

/** Why an answer ended. Kept apart so the user sees whose limit it was. */
enum class StopReason { COMPLETE, LENGTH, CONTEXT, FILTERED, INTERRUPTED, NO_MARKER, STOPPED, APP_CLOSED, ERROR }

val StopReason.userText: String
    get() = when (this) {
        StopReason.COMPLETE -> "답변이 끝까지 왔습니다."
        StopReason.LENGTH -> "한 번에 쓸 수 있는 출력 한도에 닿아 답변이 끊겼습니다."
        StopReason.CONTEXT -> "대화가 모델의 입력 한도를 넘어 답변이 끊겼습니다. 새 대화에서 이어 가거나 입력이 큰 모델을 골라 주세요."
        StopReason.FILTERED -> "AI 서버의 내용 제한 규칙이 답변을 중간에 막았습니다."
        StopReason.INTERRUPTED -> "답변을 받는 중에 연결이 끊겼습니다."
        StopReason.NO_MARKER -> "서버가 끝났다는 표시 없이 연결을 닫았습니다. 답변이 덜 왔을 수 있습니다."
        StopReason.STOPPED -> "중지 버튼을 누르거나 대화를 닫아 답변을 멈췄습니다."
        StopReason.APP_CLOSED -> "답변을 받는 중에 앱이 꺼졌습니다. 꺼지기 전까지 받은 내용입니다."
        StopReason.ERROR -> "오류로 답변을 받지 못했습니다."
    }

/** Maps finish_reason (Chat) and incomplete_details.reason (Responses). */
fun stopReasonFor(finishReason: String?): StopReason {
    val reason = finishReason?.trim()?.lowercase().orEmpty()
    return when {
        reason.isEmpty() -> StopReason.NO_MARKER
        reason == "length" || reason == "max_tokens" || reason == "max_output_tokens" -> StopReason.LENGTH
        "context" in reason || reason == "model_length" -> StopReason.CONTEXT
        reason == "content_filter" || reason == "safety" -> StopReason.FILTERED
        else -> StopReason.COMPLETE
    }
}

/** What is known about one finished stream. */
data class StreamReport(
    val stop: StopReason,
    val sentEffort: ReasoningEffort? = null,
    /** Echoed by the server (Responses API); null when it does not say. */
    val confirmedEffort: String? = null,
    /** Value sent in the request that succeeded. */
    val maxTokens: Int = 0,
    val maxTokensLimitedByServer: Boolean = false,
    /** Raw finish_reason / incomplete reason. */
    val providerReason: String? = null,
    val receivedChars: Int = 0,
    /** Model key that really answered; null when it is the one that was asked. */
    val answeredBy: String? = null
)
