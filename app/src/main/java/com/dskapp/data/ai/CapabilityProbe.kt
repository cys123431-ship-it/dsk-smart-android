package com.dskapp.data.ai

/** Finds out with one small paid request whether a model really can do something. */
object CapabilityProbe {

    /** What can be tested without the user supplying material. */
    val TESTABLE = listOf(Capability.CHAT, Capability.VISION, Capability.REASONING)

    sealed interface Outcome {
        data object Works : Outcome
        data class Fails(val why: String) : Outcome

        /** The server could not be asked, which says nothing about the model. */
        data class Unknown(val why: String) : Outcome
    }

    suspend fun test(ai: AiClient, modelKey: String, capability: Capability): Outcome {
        val image = AiImage("image/png", RED_SQUARE).takeIf { capability == Capability.VISION }
        val question = when (capability) {
            Capability.VISION -> "What is the main colour of this picture? Answer with one English word."
            Capability.REASONING -> "What is 17 * 23? Answer with the number only."
            else -> "Reply with the single word: ready"
        }
        val effort = if (capability == Capability.REASONING) EffortChoice.LOW else EffortChoice.SERVER_DEFAULT
        val result = ai.complete(
            systemPrompt = "",
            messages = listOf(AiMessage(AiRole.USER, question, listOfNotNull(image))),
            maxTokens = MAX_TOKENS,
            model = modelKey,
            options = RequestOptions(effort = effort, feature = "기능 검사", allowFallback = false)
        )
        return when (result) {
            is AiResult.Success -> judge(capability, result)
            is AiResult.Failure -> when (val error = result.error) {
                is AiError.Provider ->
                    if (error.status in 400..499) Outcome.Fails(error.userMessage) else Outcome.Unknown(error.userMessage)
                is AiError.ModelUnavailable -> Outcome.Fails(error.userMessage)
                else -> Outcome.Unknown(error.userMessage)
            }
        }
    }

    private fun judge(capability: Capability, result: AiResult.Success): Outcome = when (capability) {
        // A model that cannot see still answers, usually with a guess or an apology.
        Capability.VISION ->
            if ("red" in result.text.lowercase() || "빨" in result.text) {
                Outcome.Works
            } else {
                Outcome.Fails("빨간 그림을 보냈는데 다르게 답했습니다: ${result.text.take(60)}")
            }
        Capability.REASONING ->
            if ((result.usage?.reasoningTokens ?: 0) > 0 || result.report?.sentEffort != null) {
                Outcome.Works
            } else {
                Outcome.Fails("추론 단계를 받지 않습니다.")
            }
        else -> Outcome.Works
    }

    private const val MAX_TOKENS = 2048

    /** 64x64 PNG filled with red. */
    private const val RED_SQUARE =
        "iVBORw0KGgoAAAANSUhEUgAAAEAAAABACAIAAAAlC+aJAAAAT0lEQVR42u3PQQkAAAgEsEty/UMZxgi+hcEKLNO+FgEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQGBywLPLIEA68ZURwAAAABJRU5ErkJggg=="
}
