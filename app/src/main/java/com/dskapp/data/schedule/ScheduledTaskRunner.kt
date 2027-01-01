package com.dskapp.data.schedule

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import com.dskapp.data.ai.AnswerRequest
import com.dskapp.data.ai.AnswerSession
import com.dskapp.data.chat.ConversationOptions
import com.dskapp.data.tools.ToolContext
import com.dskapp.data.tools.ToolProtocol
import com.dskapp.data.ai.EffortChoice
import com.dskapp.data.ai.RequestOptions
import com.dskapp.data.ai.StopReason
import com.dskapp.data.chat.AnswerMeta
import android.content.Context
import com.dskapp.agent.AgentBridge
import com.dskapp.data.ai.AiError
import com.dskapp.data.ai.AiMessage
import com.dskapp.data.ai.AiRole
import com.dskapp.data.ai.Prompts
import com.dskapp.data.ai.userMessage
import com.dskapp.data.attachment.AttachmentStore
import com.dskapp.data.chat.Attachment
import com.dskapp.data.chat.AttachmentCodec
import com.dskapp.data.link.UrlFinder
import com.dskapp.data.search.SearchProtocol
import com.dskapp.di.ServiceLocator
import com.dskapp.ui.chat.ChatViewModel

/** [conditionMet] is false when the task's own condition did not apply; then nothing was stored. */
data class RunOutcome(val conversationId: Long, val answer: String, val conditionMet: Boolean = true)

/**
 * Runs one scheduled task without any UI: the request and the answer are stored in the
 * task's own "⏰" thread, so the result is there even when notifications are off.
 */
object ScheduledTaskRunner {

    private const val MAX_LINKS = 3

    private const val NOT_MET = "[조건에 맞지 않음]"

    /** With [keepFailure] false a failed try leaves no trace in the thread, because another one follows. */
    suspend fun run(context: Context, taskId: String, keepFailure: Boolean = true): Result<RunOutcome> = runCatching {
        val appContext = context.applicationContext
        val schedule = ScheduleRepository.get(appContext)
        val task = schedule.get(taskId) ?: error("예약 작업을 찾을 수 없습니다.")
        val chats = ServiceLocator.chats(appContext)
        val settings = ServiceLocator.settings(appContext)
        check(settings.state.value.isConfigured) { "설정에서 서버 주소와 API 키를 먼저 입력해 주세요." }

        // Reuse the task's thread; recreate it if the user deleted it.
        val existing = task.conversationId?.let { chats.conversation(it) }
        val conversationId = existing?.id ?: chats.createConversation("⏰ ${task.name}")
        if (existing == null) schedule.setConversation(task.id, conversationId)

        if (task.usePhoneAgent) {
            chats.appendMessage(conversationId, ChatViewModel.ROLE_USER, "📱 ${task.prompt}")
            val record = AgentBridge.runUnattended(appContext, task.prompt, task.model ?: existing?.model)
                .getOrElse { error ->
                    chats.appendMessage(
                        conversationId = conversationId,
                        role = ChatViewModel.ROLE_ASSISTANT,
                        content = "예약 실행 실패: ${error.message}",
                        isError = true
                    )
                    throw error
                }
            chats.appendMessage(conversationId, ChatViewModel.ROLE_ASSISTANT, record)
            return@runCatching RunOutcome(conversationId, record)
        }

        val links = readLinks(appContext, task.prompt)
        val question = chats.appendMessage(
            conversationId = conversationId,
            role = ChatViewModel.ROLE_USER,
            content = task.prompt,
            attachmentsJson = AttachmentCodec.encode(links)
        )

        val requestText = buildString {
            append(task.prompt)
            if (task.condition.isNotBlank()) {
                append("\n\n먼저 이 조건을 확인하세요: ").append(task.condition)
                append("\n조건에 맞지 않으면 다른 말 없이 ").append(NOT_MET).append(" 만 답하세요. 맞으면 이 표시 없이 위 요청에 답하세요.")
            }
            links.forEach { link ->
                append("\n\n### 첨부 파일: ").append(link.displayName).append('\n')
                append(Prompts.fenced(AttachmentStore.readText(link)))
            }
        }
        val searchEnabled = settings.state.value.webSearch
        val options = ConversationOptions.decode(existing?.options)
        val askedModel = task.model ?: existing?.model ?: settings.state.value.model
        // Nobody can answer a question now, so only tools that need none may run.
        val tools = if (!options.useTools) null else ServiceLocator.unattendedTools(
            appContext,
            ServiceLocator.appTools(appContext).tools(ToolContext(conversationId, askedModel), forJob = true),
            options.mcpServers
        ).takeIf { it.specs.isNotEmpty() }
        val system = buildString {
            append(Prompts.SYSTEM)
            if (tools != null) append("\n\n").append(ToolProtocol.instructions(tools.specs))
            val custom = settings.state.value.customInstructions
            if (custom.isNotBlank()) append("\n\n").append(Prompts.CUSTOM_INSTRUCTIONS_HEADER).append('\n').append(custom)
            if (searchEnabled) append("\n\n").append(SearchProtocol.instructions(SearchProtocol.todayInKorea()))
            append("\n\n").append(Prompts.SCHEDULED_HINT)
        }

        // The same engine as the chat screen: web search, and going on when an answer is cut off.
        val searchFiles = mutableListOf<Attachment>()
        val current = settings.state.value
        val session = AnswerSession(
            ai = ServiceLocator.aiClient(appContext),
            callTools = { calls, finalRound -> tools?.run(calls, finalRound).orEmpty() },
            search = { queries, finalRound ->
                val report = ServiceLocator.webSearch(appContext).run(queries)
                val results = SearchProtocol.resultsMessage(report, finalRound)
                if (report.hits.isNotEmpty()) {
                    searchFiles += AttachmentStore.saveText(appContext, "🔍 ${queries.first()}".take(60), results)
                }
                results
            }
        )
        val result = try {
            session.run(
                AnswerRequest(
                    system = system,
                    messages = listOf(AiMessage(AiRole.USER, requestText)),
                    model = task.model ?: existing?.model,
                    maxTokens = current.outputTokens(null),
                    options = RequestOptions(EffortChoice.fromId(task.effort) ?: current.effort, feature = "예약 작업", allowFallback = !ServiceLocator.appTools(appContext).isConfidential(conversationId)),
                    tools = tools?.specs.orEmpty(),
                    autoContinue = current.autoContinue,
                    searchEnabled = searchEnabled
                )
            )
        } catch (e: Throwable) {
            // Cancelled or broken: no message will ever point at these files.
            withContext(NonCancellable) {
                AttachmentStore.deleteAll(searchFiles)
                if (!keepFailure) chats.truncateFrom(conversationId, question)
            }
            throw e
        }

        val failure = result.error
        if (failure != null) {
            AttachmentStore.deleteAll(searchFiles)
            val message = failureText(failure, task.model)
            if (!keepFailure) {
                chats.truncateFrom(conversationId, question)
                error(message)
            }
            chats.appendMessage(
                conversationId = conversationId,
                role = ChatViewModel.ROLE_ASSISTANT,
                content = "예약 실행 실패: $message",
                isError = true
            )
            error(message)
        }

        if (task.condition.isNotBlank() && NOT_MET in result.text.take(60)) {
            AttachmentStore.deleteAll(searchFiles)
            chats.truncateFrom(conversationId, question)
            return@runCatching RunOutcome(conversationId, "", conditionMet = false)
        }

        val answer = result.text.trim().ifEmpty { "응답이 비어 있습니다." }
        val report = result.report
        val usage = result.usage
        val asked = task.model ?: existing?.model ?: current.model
        val answeredBy = report?.answeredBy ?: asked
        chats.appendMessage(
            conversationId = conversationId,
            role = ChatViewModel.ROLE_ASSISTANT,
            content = answer,
            attachmentsJson = AttachmentCodec.encode(searchFiles + tools?.attachments.orEmpty()),
            promptTokens = usage?.promptTokens,
            completionTokens = usage?.completionTokens,
            reasoning = result.reasoning,
            meta = AnswerMeta(
                model = answeredBy,
                insteadOf = asked.takeIf { it != answeredBy },
                effortSent = report?.sentEffort?.wire,
                effortConfirmed = report?.confirmedEffort,
                maxTokens = report?.maxTokens ?: 0,
                limitedByServer = report?.maxTokensLimitedByServer ?: false,
                reasoningTokens = usage?.reasoningTokens,
                firstTokenMs = result.firstTokenMs,
                durationMs = result.durationMs,
                stop = (report?.stop ?: StopReason.COMPLETE).name,
                providerReason = report?.providerReason,
                continues = result.continues,
                costUsd = usage?.let {
                    settings.costOf(answeredBy, it.promptTokens.toLong(), it.completionTokens.toLong())
                },
                receivedChars = report?.receivedChars ?: 0,
                storedChars = answer.length
            ).encode()
        )
        RunOutcome(conversationId, answer)
    }

    /** A task with its own model keeps that model when the default changes: say where to fix it. */
    private fun failureText(error: AiError, taskModel: String?): String =
        if (error is AiError.ModelUnavailable && !taskModel.isNullOrBlank()) {
            "${error.userMessage} 이 예약 작업은 모델을 따로 '$taskModel'(으)로 정해 두었으니, " +
                "예약 작업 편집에서 모델을 바꿔 주세요."
        } else {
            error.userMessage
        }

    private suspend fun readLinks(context: Context, prompt: String): List<Attachment> =
        UrlFinder.find(prompt, MAX_LINKS).mapNotNull { url ->
            ServiceLocator.links().read(url).getOrNull()?.let { page ->
                val name = "🔗 " + (page.title ?: page.url.substringAfter("://").substringBefore('/'))
                AttachmentStore.saveText(context, name.take(60), "출처: ${page.url}\n\n${page.text}")
            }
        }
}
