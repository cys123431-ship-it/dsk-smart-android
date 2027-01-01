package com.dskapp.data.ai

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Serialized with ChatJson, which ignores unknown fields and omits explicit nulls. */
@Serializable
internal data class ResponsesRequest(
    val model: String,
    val instructions: String? = null,
    val input: List<ResponsesInputMessage>,
    @SerialName("max_output_tokens") val maxOutputTokens: Int,
    val stream: Boolean = false,
    val reasoning: ResponsesReasoning? = null
)

/** Sent with the request and echoed back with the level the server really used. */
@Serializable
internal data class ResponsesReasoning(val effort: String? = null)

@Serializable
internal data class ResponsesInputMessage(
    val role: String,
    val content: List<ResponsesContentPart>
)

@Serializable
internal data class ResponsesContentPart(
    val type: String,
    val text: String? = null,
    @SerialName("image_url") val imageUrl: String? = null
)

/** Empty turns and blank text parts are omitted without discarding attached images. */
internal fun responsesRequestMessage(message: AiMessage): ResponsesInputMessage? {
    val role = when (message.role) {
        AiRole.USER -> "user"
        AiRole.ASSISTANT -> "assistant"
    }
    val content = buildList {
        if (message.text.isNotBlank()) {
            add(
                ResponsesContentPart(
                    type = if (message.role == AiRole.ASSISTANT) "output_text" else "input_text",
                    text = message.text
                )
            )
        }
        message.images.forEach { image ->
            add(ResponsesContentPart(type = "input_image", imageUrl = image.toDataUri()))
        }
    }
    return if (content.isEmpty()) null else ResponsesInputMessage(role, content)
}

@Serializable
internal data class ResponsesResponse(
    val status: String? = null,
    val output: List<ResponsesOutput> = emptyList(),
    @SerialName("output_text") val outputText: String? = null,
    val usage: ResponsesUsage? = null,
    val error: ResponsesError? = null,
    @SerialName("incomplete_details") val incompleteDetails: ResponsesIncompleteDetails? = null,
    val reasoning: ResponsesReasoning? = null
) {
    fun text(): String {
        val text = output.asSequence()
            .filter { it.type == "message" }
            .flatMap { it.content.asSequence() }
            .filter { it.type == "output_text" }
            .mapNotNull { it.text }
            .joinToString("")
        return text.ifEmpty { outputText.orEmpty() }
    }

    fun thinkingText(): String = output.asSequence()
        .filter { it.type == "reasoning" }
        .flatMap { it.summary.asSequence() }
        .mapNotNull { it.text }
        .joinToString("\n\n")
        .trim()
}

@Serializable
internal data class ResponsesOutput(
    val type: String = "",
    val content: List<ResponsesTextPart> = emptyList(),
    val summary: List<ResponsesTextPart> = emptyList()
)

@Serializable
internal data class ResponsesTextPart(
    val type: String? = null,
    val text: String? = null
)

@Serializable
internal data class ResponsesUsage(
    @SerialName("input_tokens") val inputTokens: Int = 0,
    @SerialName("output_tokens") val outputTokens: Int = 0,
    @SerialName("output_tokens_details") val outputDetails: OutputTokenDetails? = null
) {
    fun toTokenUsage() = TokenUsage(
        promptTokens = inputTokens,
        completionTokens = outputTokens,
        reasoningTokens = outputDetails?.reasoningTokens
    )
}

@Serializable
internal data class ResponsesError(
    val message: String? = null
)

@Serializable
internal data class ResponsesIncompleteDetails(
    val reason: String? = null
)

/** SSE event names are read from the JSON type, independently of the event: line. */
@Serializable
internal data class ResponsesStreamEvent(
    val type: String = "",
    val delta: String? = null,
    val response: ResponsesResponse? = null,
    val message: String? = null,
    val error: ResponsesError? = null
)
