package com.dskapp.ui.chat

import com.dskapp.data.ai.EffortChoice
import com.dskapp.data.ai.SendEstimate
import com.dskapp.data.chat.AnswerMeta
import com.dskapp.data.chat.Attachment
import com.dskapp.data.chat.ConversationOptions

/** UI model of a chat message (DB entity resolved to renderable form). */
data class ChatMessage(
    val id: Long,
    val isUser: Boolean,
    val content: String,
    val attachments: List<Attachment> = emptyList(),
    val isStreaming: Boolean = false,
    val isError: Boolean = false,
    val isThinking: Boolean = false,
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    val reasoning: String? = null,
    val isBookmarked: Boolean = false,
    /** Shown instead of "생각하는 중…" while the answer waits on something (web search). */
    val status: String? = null,
    val isPinned: Boolean = false,
    /** Shown but not sent to the model. */
    val isExcluded: Boolean = false,
    /** How the answer ended, its time and cost; null for user turns and older answers. */
    val meta: AnswerMeta? = null
) {
    /** A real assistant answer (not an error bubble or an empty placeholder). */
    val isExportable: Boolean
        get() = !isUser && !isError && content.isNotBlank()
}

/** What a model wants to do, as shown before it may. */
data class ToolRequest(
    val title: String,
    val source: String,
    val args: String,
    val effect: String?,
    val canAllowAlways: Boolean
)

enum class ToolDecision { NO, ONCE, THIS_ANSWER, ALWAYS }

/** Everything the chat screen needs to render. */
data class ChatUiState(
    val conversationId: Long = 0L,
    val title: String = "",
    val messages: List<ChatMessage> = emptyList(),
    val input: String = "",
    val pendingAttachments: List<Attachment> = emptyList(),
    val isSending: Boolean = false,
    val isImporting: Boolean = false,
    val suggestions: List<String> = emptyList(),
    val banner: String? = null,
    val needsSetup: Boolean = false,
    /** This thread's model override; null uses [defaultModel]. */
    val threadModel: String? = null,
    val defaultModel: String = "",
    val knownModels: List<String> = emptyList(),
    /** Listed by the server but failed to answer recently; the picker marks these. */
    val unavailableModels: Set<String> = emptySet(),
    /** The next message is a phone-agent goal instead of a chat question. */
    val agentMode: Boolean = false,
    /** Request settings of this thread; unset fields follow the app defaults below. */
    val options: ConversationOptions = ConversationOptions(),
    val defaultEffort: EffortChoice = EffortChoice.SERVER_DEFAULT,
    val defaultMaxOutputTokens: Int = 0,
    /** Rough size, time and cost of the message being written. */
    val estimate: SendEstimate? = null,
    /** A tool is waiting for the user's yes or no. */
    val toolRequest: ToolRequest? = null
) {
    val canSend: Boolean
        get() = !isSending && !isImporting && (input.isNotBlank() || pendingAttachments.isNotEmpty())

    val isEmpty: Boolean
        get() = messages.isEmpty()

    val activeModel: String
        get() = threadModel ?: defaultModel

    /** Id of the last stored assistant message, the only one that can be regenerated. */
    val regenerableId: Long?
        get() = messages.lastOrNull()?.takeIf { !it.isUser && it.id > 0 && !isSending }?.id

    /** Id of the last answer when it was cut off and can be written on. */
    val continuableId: Long?
        get() = messages.lastOrNull()
            ?.takeIf { it.id == regenerableId && it.isExportable && it.meta?.canContinue == true }?.id
}
