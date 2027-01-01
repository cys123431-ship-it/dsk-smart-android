package com.dskapp.ui.chat

import com.dskapp.data.ai.AnswerRequest
import com.dskapp.data.ai.AnswerSession
import com.dskapp.data.ai.AnswerSnapshot
import com.dskapp.data.ai.EffortChoice
import com.dskapp.data.ai.RequestOptions
import com.dskapp.data.ai.StopReason
import com.dskapp.data.ai.userText
import com.dskapp.data.chat.AnswerDetail
import com.dskapp.data.chat.AnswerMeta
import com.dskapp.data.chat.ConversationOptions
import com.dskapp.data.chat.Draft
import com.dskapp.data.chat.DraftStore
import com.dskapp.data.chat.PartialAnswer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.dskapp.agent.AgentBridge
import com.dskapp.data.ai.AiClient
import com.dskapp.data.ai.AiError
import com.dskapp.data.ai.AiImage
import com.dskapp.data.ai.AiMessage
import com.dskapp.data.ai.AiResult
import com.dskapp.data.ai.AiRole
import com.dskapp.data.ai.Prompts
import com.dskapp.data.ai.userMessage
import com.dskapp.data.attachment.AttachmentStore
import com.dskapp.data.attachment.DocumentImporter
import com.dskapp.data.chat.Attachment
import com.dskapp.data.chat.AttachmentCodec
import com.dskapp.data.chat.AttachmentKind
import com.dskapp.data.chat.ChatRepository
import com.dskapp.data.chat.MessageEntity
import com.dskapp.data.image.ImageProcessor
import com.dskapp.data.link.LinkReader
import com.dskapp.data.link.UrlFinder
import com.dskapp.data.log.ErrorLog
import com.dskapp.data.search.SearchProtocol
import com.dskapp.data.search.WebSearchRunner
import com.dskapp.data.settings.SettingsRepository
import com.dskapp.data.usage.UsageRepository
import com.dskapp.data.ai.ModelRouter
import com.dskapp.data.ai.SendEstimate
import com.dskapp.data.ai.SendEstimator
import com.dskapp.di.ServiceLocator
import kotlinx.coroutines.CancellationException
import com.dskapp.data.tools.ToolContext
import com.dskapp.data.tools.ToolProtocol
import com.dskapp.data.tools.ToolRunner
import com.dskapp.data.tools.ToolSpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * One ChatGPT-style conversation: send text and/or images, receive a streamed answer,
 * regenerate the last answer or edit an earlier message.
 *
 * Streaming is written straight into the in-memory message list (not the DB) on every
 * delta for a smooth typing effect, then persisted once when the stream finishes. The
 * in-flight answer is a placeholder with a negative id; DB updates are merged around it so
 * the user's own message shows up immediately even while the answer is still streaming.
 */
class ChatViewModel(
    private val appContext: Context,
    private val conversationId: Long,
    private val chatRepository: ChatRepository,
    private val settingsRepository: SettingsRepository,
    private val aiClient: AiClient,
    private val linkReader: LinkReader,
    private val webSearch: WebSearchRunner,
    private val drafts: DraftStore,
    private val usage: UsageRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        ChatUiState(
            conversationId = conversationId,
            suggestions = Prompts.SUGGESTIONS,
            needsSetup = !settingsRepository.state.value.isConfigured
        )
    )
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var streamJob: Job? = null
    private var autoTitleJob: Job? = null

    private var toolDecision: CompletableDeferred<ToolDecision>? = null

    /** The stored answer being written on; its growing copy is shown instead of it. */
    private var continuingId: Long? = null

    init {
        observeMessages()
        observeConversation()
        observeSettings()
        observeEstimate()
        viewModelScope.launch {
            recoverPartialAnswer()
            restoreDraft()
            keepDraft()
        }
    }

    /**
     * An answer that was still arriving when Android killed the app is stored as a normal,
     * cut-off answer. Skipped while another view model of this thread is still writing it.
     */
    private suspend fun recoverPartialAnswer() {
        if (conversationId in activeAnswers) return
        val partial = drafts.partial(conversationId) ?: return
        if (partial.text.isNotBlank()) {
            val meta = (AnswerMeta.decode(partial.meta) ?: AnswerMeta())
                .copy(stop = StopReason.APP_CLOSED.name, storedChars = partial.text.length)
            val saved = runCatching {
                val messages = chatRepository.messages(conversationId)
                val target = partial.messageId?.let { id -> messages.firstOrNull { it.id == id } }
                // The app may have died between storing the whole answer and dropping this copy.
                val existing = target ?: messages.lastOrNull()?.takeIf { it.role == ROLE_ASSISTANT }
                if (existing != null && existing.content.startsWith(partial.text.trim())) return@runCatching
                if (target != null) {
                    chatRepository.updateAnswer(
                        target.id, partial.text, target.promptTokens, target.completionTokens,
                        partial.reasoning, meta.encode()
                    )
                } else {
                    chatRepository.appendMessage(
                        conversationId = conversationId,
                        role = ROLE_ASSISTANT,
                        content = partial.text,
                        reasoning = partial.reasoning,
                        meta = meta.encode()
                    )
                }
            }
            // The only copy of the answer; the next start tries again.
            if (saved.isFailure) return
        }
        drafts.clearPartial(conversationId)
    }

    /** Text shared from another app may already be in the input; the draft never replaces it. */
    private suspend fun restoreDraft() {
        val draft = drafts.draft(conversationId) ?: return
        val files = AttachmentCodec.decode(draft.attachmentsJson).filter { File(it.localPath).isFile }
        _uiState.update { state ->
            state.copy(
                input = state.input.ifBlank { draft.text },
                pendingAttachments = (files + state.pendingAttachments).distinctBy { it.localPath }
            )
        }
    }

    private suspend fun keepDraft() {
        _uiState.map { currentDraft(it) }.distinctUntilChanged().collectLatest { draft ->
            delay(DRAFT_SAVE_DELAY_MS)
            drafts.saveDraft(conversationId, draft)
        }
    }

    private fun currentDraft(state: ChatUiState) =
        Draft(state.input, AttachmentCodec.encode(state.pendingAttachments))

    private fun observeMessages() {
        viewModelScope.launch {
            chatRepository.observeMessages(conversationId).collectLatest { entities ->
                val stored = entities.filter { it.id != continuingId }.map { e -> e.toUi() }
                _uiState.update { state ->
                    // Keep the streaming placeholder (negative id) below the stored history.
                    state.copy(messages = stored + state.messages.filter { it.id < 0 })
                }
            }
        }
    }

    /** Title and per-thread model come from the conversation row. */
    private fun observeConversation() {
        viewModelScope.launch {
            chatRepository.observeConversation(conversationId).collectLatest { conversation ->
                if (conversation != null) {
                    _uiState.update {
                        it.copy(
                            title = conversation.title,
                            threadModel = conversation.model,
                            options = ConversationOptions.decode(conversation.options)
                        )
                    }
                }
            }
        }
    }

    private fun observeSettings() {
        viewModelScope.launch {
            settingsRepository.state.collectLatest { settings ->
                _uiState.update {
                    it.copy(
                        needsSetup = !settings.isConfigured,
                        defaultModel = settings.model,
                        knownModels = settings.knownModels,
                        unavailableModels = settings.unavailableModels,
                        defaultEffort = settings.effort,
                        defaultMaxOutputTokens = settings.maxOutputTokens
                    )
                }
            }
        }
    }

    private data class EstimateInput(
        val text: String, val files: List<Attachment>, val count: Int, val model: String, val maxTokens: Int?
    )

    /** Works the estimate out while the user types, never while an answer is arriving. */
    private fun observeEstimate() {
        viewModelScope.launch {
            _uiState.map {
                EstimateInput(
                    it.input.takeUnless { _ -> it.isSending || it.agentMode }.orEmpty(),
                    it.pendingAttachments, it.messages.size, it.activeModel, it.options.maxOutputTokens
                )
            }.distinctUntilChanged().collectLatest { input ->
                if (input.text.isBlank() && input.files.isEmpty()) {
                    _uiState.update { it.copy(estimate = null) }
                    return@collectLatest
                }
                delay(ESTIMATE_DELAY_MS)
                val messages = _uiState.value.messages
                val estimate = withContext(Dispatchers.Default) {
                    runCatching { estimate(input, messages) }.getOrNull()
                }
                _uiState.update { it.copy(estimate = estimate) }
            }
        }
    }

    private suspend fun estimate(input: EstimateInput, messages: List<ChatMessage>): SendEstimate {
        val settings = settingsRepository.state.value
        val files = messages.filter { it.isUser }.flatMap { it.attachments } + input.files
        val fileTokens = files.sumOf { file ->
            if (file.kind == AttachmentKind.IMAGE) TOKENS_PER_IMAGE else (file.sizeBytes / BYTES_PER_TOKEN).toInt()
        }
        val tokens = ModelRouter.estimateTokens(input.text) +
            messages.sumOf { if (it.isError || it.isExcluded) 0 else ModelRouter.estimateTokens(it.content) } + fileTokens
        val estimate = SendEstimator.estimate(
            inputTokens = tokens,
            request = input.text,
            maxOutputTokens = settings.outputTokens(input.maxTokens),
            autoContinue = settings.autoContinue,
            info = settingsRepository.infoOf(input.model),
            stats = usage.recent(input.model)
        ) { sent, received -> settingsRepository.costOf(input.model, sent.toLong(), received.toLong()) }
        return if (estimate.warning != null) estimate else estimate.copy(warning = usage.budgetWarning())
    }

    private fun MessageEntity.toUi() = ChatMessage(
        id = id,
        isUser = role == ROLE_USER,
        content = content,
        attachments = AttachmentCodec.decode(attachmentsJson),
        isError = isError,
        promptTokens = promptTokens,
        completionTokens = completionTokens,
        reasoning = reasoning,
        isBookmarked = isBookmarked,
        isPinned = isPinned,
        isExcluded = isExcluded,
        meta = AnswerMeta.decode(meta)
    )

    // ---------------------------------------------------------------- input state

    fun onInputChange(value: String) {
        _uiState.update { it.copy(input = value) }
    }

    fun onSuggestionClick(text: String) {
        _uiState.update { it.copy(input = text) }
    }

    fun consumeBanner() {
        _uiState.update { it.copy(banner = null) }
    }

    /** Stars or un-stars an answer for the 즐겨찾기 list. */
    fun toggleBookmark(messageId: Long) {
        val message = _uiState.value.messages.firstOrNull { it.id == messageId && it.id > 0 } ?: return
        viewModelScope.launch {
            runCatching { chatRepository.setBookmarked(messageId, !message.isBookmarked) }
        }
    }

    fun togglePinned(messageId: Long) {
        val message = _uiState.value.messages.firstOrNull { it.id == messageId && it.id > 0 } ?: return
        viewModelScope.launch { runCatching { chatRepository.setMessagePinned(messageId, !message.isPinned) } }
    }

    fun toggleExcluded(messageId: Long) {
        val message = _uiState.value.messages.firstOrNull { it.id == messageId && it.id > 0 } ?: return
        viewModelScope.launch {
            runCatching {
                chatRepository.setExcluded(messageId, !message.isExcluded)
                chatRepository.dropSummary(conversationId)
            }
        }
    }

    /** Opens a copy of the thread up to this message. */
    fun branchFrom(messageId: Long, onCreated: (Long) -> Unit) {
        viewModelScope.launch {
            val id = runCatching { chatRepository.branch(appContext, conversationId, messageId) }.getOrNull()
            if (id == null) _uiState.update { it.copy(banner = "대화를 나누지 못했습니다.") } else onCreated(id)
        }
    }

    /** Puts a marked passage into the input to ask about it. */
    fun quote(text: String) {
        val quoted = text.trim().lines().joinToString("\n") { "> $it" }
        _uiState.update { it.copy(input = if (it.input.isBlank()) "$quoted\n\n" else "${it.input.trimEnd()}\n\n$quoted\n\n") }
    }

    /** Picks the model for this thread only; null or the default model clears the override. */
    fun setThreadModel(model: String?) {
        val override = model?.takeIf { it.isNotBlank() && it != _uiState.value.defaultModel }
        viewModelScope.launch { chatRepository.setModel(conversationId, override) }
    }

    fun setOptions(options: ConversationOptions) {
        viewModelScope.launch { chatRepository.setOptions(conversationId, options) }
    }

    // ---------------------------------------------------------------- attachments

    /**
     * Imports a photo: downscale + EXIF-rotate, then keep it as a pending attachment.
     * [tempFile] is a full-size camera capture that is deleted once re-encoded.
     */
    fun attachImage(uri: Uri, tempFile: File? = null) {
        viewModelScope.launch {
            _uiState.update { it.copy(isImporting = true) }
            val bytes = ImageProcessor.toJpegBytes(appContext, uri)
            tempFile?.let { withContext(Dispatchers.IO) { it.delete() } }
            if (bytes.isFailure) {
                val error = bytes.exceptionOrNull()
                ErrorLog.record("photo", error?.message ?: "사진을 불러오지 못했습니다.", error)
                _uiState.update {
                    it.copy(isImporting = false, banner = "사진을 불러오지 못했습니다: ${error?.message ?: "알 수 없는 오류"}")
                }
                return@launch
            }
            val attachment = AttachmentStore.importImage(appContext, bytes.getOrThrow())
            _uiState.update {
                it.copy(
                    isImporting = false,
                    pendingAttachments = it.pendingAttachments + attachment
                )
            }
        }
    }

    /** Several photos picked at once; see [importBatch]. */
    fun attachImages(uris: List<Uri>) = importBatch(uris, what = "사진") { uri ->
        val bytes = ImageProcessor.toJpegBytes(appContext, uri).getOrThrow()
        listOf(AttachmentStore.importImage(appContext, bytes))
    }

    /** Several documents picked at once; see [importBatch]. */
    fun attachDocuments(uris: List<Uri>) = importBatch(uris, what = "파일") { uri ->
        DocumentImporter.import(appContext, uri).getOrThrow()
    }

    /**
     * Imports [uris] one after another in a single job.
     *
     * One job instead of one per item: separate jobs each switched "불러오는 중" off when they
     * finished, so the indicator flickered and the send button came back while photos were
     * still being processed. Items appear as soon as each is ready; failures are collected
     * into one message instead of one snackbar per file. At most [MAX_PENDING_ATTACHMENTS]
     * attachments wait for a message - every photo is uploaded with it, so a large pile makes
     * the request slow and expensive.
     */
    private fun importBatch(uris: List<Uri>, what: String, import: suspend (Uri) -> List<Attachment>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val room = (MAX_PENDING_ATTACHMENTS - _uiState.value.pendingAttachments.size).coerceAtLeast(0)
            val accepted = uris.distinct().take(room)
            val skipped = uris.distinct().size - accepted.size
            _uiState.update { it.copy(isImporting = true) }
            val failures = mutableListOf<String>()
            val long = mutableListOf<String>()
            for (uri in accepted) {
                try {
                    val added = import(uri)
                    long += added.filter { it.kind == AttachmentKind.TEXT_FILE && AttachmentStore.readText(it).length > AttachmentStore.MAX_CHAT_CHARS }.map { it.displayName }
                    _uiState.update { it.copy(pendingAttachments = it.pendingAttachments + added) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val name = AttachmentStore.displayName(appContext, uri) ?: what
                    ErrorLog.record("attach", "$name: ${e.message}", e)
                    failures += "$name (${e.message ?: "알 수 없는 오류"})"
                }
            }
            val notes = buildList {
                if (failures.isNotEmpty()) {
                    add(
                        if (accepted.size == 1) {
                            "${what}을(를) 불러오지 못했습니다: ${failures.first()}"
                        } else {
                            "${accepted.size}개 중 ${failures.size}개를 불러오지 못했습니다: " +
                                failures.take(3).joinToString(", ") + if (failures.size > 3) " 외" else ""
                        }
                    )
                }
                if (long.isNotEmpty()) {
                    add("${long.joinToString()} 은(는) 길어서 채팅에는 앞 12만 자만 보냅니다. 전체를 쓰려면 도구의 '문서 만들기'에 넣으세요.")
                }
                if (skipped > 0) add("첨부는 한 번에 ${MAX_PENDING_ATTACHMENTS}개까지라 ${skipped}개는 넣지 않았습니다.")
            }
            _uiState.update {
                it.copy(isImporting = false, banner = notes.joinToString("\n").ifEmpty { it.banner })
            }
        }
    }

    /** Content shared from another app: text goes to the input, files become attachments. */
    fun acceptShare(text: String?, uris: List<Uri>) {
        if (!text.isNullOrBlank()) {
            _uiState.update { state ->
                val joined = if (state.input.isBlank()) text.trim() else state.input + "\n" + text.trim()
                state.copy(input = joined)
            }
        }
        val (images, documents) = uris.partition { uri ->
            runCatching { appContext.contentResolver.getType(uri) }.getOrNull().orEmpty().startsWith("image/")
        }
        attachImages(images)
        attachDocuments(documents)
    }

    fun removePendingAttachment(attachment: Attachment) {
        AttachmentStore.delete(attachment)
        _uiState.update { it.copy(pendingAttachments = it.pendingAttachments - attachment) }
    }

    // ---------------------------------------------------------------- sending

    fun send() {
        val state = _uiState.value
        if (!state.canSend) return
        if (state.needsSetup) {
            _uiState.update { it.copy(banner = "설정에서 서버 주소와 API 키를 먼저 입력해 주세요.") }
            return
        }

        val text = state.input.trim()
        val attachments = state.pendingAttachments
        val isFirstMessage = state.messages.isEmpty()

        if (state.agentMode) {
            startAgent(text, isFirstMessage)
            return
        }

        _uiState.update { it.copy(input = "", pendingAttachments = emptyList(), isSending = true) }

        viewModelScope.launch {
            val withLinks = attachments + readLinks(text)
            if (!persistUserTurn(text, withLinks)) {
                // The pages read for this turn belong to nothing now.
                AttachmentStore.deleteAll(withLinks.drop(attachments.size))
                _uiState.update {
                    it.copy(input = text, pendingAttachments = attachments, banner = "이 대화가 삭제되어 보낼 수 없습니다.")
                }
                return@launch
            }
            streamAnswer(photoAttached = attachments.any { it.kind == AttachmentKind.IMAGE })
            if (isFirstMessage) generateTitle(text)
        }
    }

    fun toggleAgentMode() {
        _uiState.update { it.copy(agentMode = !it.agentMode) }
    }

    /**
     * Hands [goal] to the phone agent. The run happens in the accessibility service while
     * other apps are in front; its record arrives in this thread when it ends.
     */
    private fun startAgent(goal: String, isFirstMessage: Boolean) {
        if (goal.isBlank()) return
        if (!AgentBridge.isEnabled) {
            _uiState.update { it.copy(banner = "설정 > 폰 조작에서 접근성 권한을 먼저 켜 주세요.") }
            return
        }
        // Checked before the goal is stored: a refused start used to leave the "📱 goal"
        // message in the thread, and sending again added it a second time.
        if (AgentBridge.running.value) {
            _uiState.update { it.copy(banner = "이미 폰 조작이 진행 중입니다.") }
            return
        }
        _uiState.update { it.copy(input = "", agentMode = false) }
        viewModelScope.launch {
            if (!persistUserTurn("📱 $goal", emptyList())) return@launch
            val started = AgentBridge.start(appContext, goal, conversationId, _uiState.value.threadModel)
            if (!started) {
                _uiState.update { it.copy(input = goal, agentMode = true, banner = "이미 폰 조작이 진행 중입니다.") }
            } else if (isFirstMessage) {
                generateTitle(goal)
            }
        }
    }

    /**
     * Fetches the pages behind URLs in [text] and turns each into a text attachment
     * ("🔗 title"), so the answer can use the page and the resend window treats it like a
     * file. A link that cannot be read is reported but never blocks the message.
     */
    private suspend fun readLinks(text: String): List<Attachment> {
        if (!settingsRepository.state.value.autoReadLinks) return emptyList()
        val urls = UrlFinder.find(text, max = MAX_LINKS)
        if (urls.isEmpty()) return emptyList()

        _uiState.update { it.copy(isImporting = true) }
        val attachments = urls.mapNotNull { url ->
            linkReader.read(url).fold(
                onSuccess = { page ->
                    val name = "🔗 " + (page.title ?: page.url.substringAfter("://").substringBefore('/'))
                    AttachmentStore.saveText(appContext, name.take(60), "출처: ${page.url}\n\n${page.text}")
                },
                onFailure = { error ->
                    ErrorLog.record("link", "$url: ${error.message}", error)
                    _uiState.update { it.copy(banner = "링크를 읽지 못했습니다: ${error.message}") }
                    null
                }
            )
        }
        _uiState.update { it.copy(isImporting = false) }
        return attachments
    }

    /**
     * The error text for the chat. When this thread has its own model and that model is the
     * one the server no longer has, changing the default in Settings would not help - the
     * thread keeps its override - so the user is told where to change it.
     */
    private fun bannerFor(error: AiError, threadModel: String?): String =
        if (error is AiError.ModelUnavailable && !threadModel.isNullOrBlank()) {
            "이 대화는 모델을 따로 '$threadModel'(으)로 정해 두었는데, 이 AI 서버에서 더 이상 쓸 수 없습니다. " +
                "화면 위쪽의 모델 이름을 눌러 다른 모델이나 기본 모델로 바꿔 주세요."
        } else {
            error.userMessage
        }

    /** The model menu opened: re-read the server's list if the saved one is a few minutes old. */
    fun refreshModels() {
        viewModelScope.launch {
            runCatching {
                ServiceLocator.modelRefresher(appContext)
                    .refreshIfStale(com.dskapp.data.ai.ModelRefresher.ON_PICKER_MAX_AGE_MS)
            }
        }
    }

    /** Throws away the last answer and asks again with the same history. */
    fun regenerate() {
        val state = _uiState.value
        val targetId = state.regenerableId ?: return
        if (state.needsSetup) return
        _uiState.update { it.copy(isSending = true) }

        viewModelScope.launch {
            chatRepository.truncateFrom(conversationId, targetId)
            val lastUser = chatRepository.messages(conversationId).lastOrNull { it.role == ROLE_USER }
            val photo = lastUser?.let { m ->
                AttachmentCodec.decode(m.attachmentsJson).any { it.kind == AttachmentKind.IMAGE }
            } ?: false
            streamAnswer(photoAttached = photo)
        }
    }

    /** Writes on from the end of the last answer when it was cut off. */
    fun continueAnswer() {
        val state = _uiState.value
        val targetId = state.continuableId ?: return
        if (state.needsSetup) return
        _uiState.update { it.copy(isSending = true) }
        viewModelScope.launch {
            val target = runCatching {
                chatRepository.messages(conversationId).firstOrNull { it.id == targetId }
            }.getOrNull()
            if (target == null) {
                _uiState.update { it.copy(isSending = false) }
                return@launch
            }
            streamAnswer(photoAttached = false, continuing = target)
        }
    }

    /**
     * Replaces a user message with [newText] and drops everything after it, then answers
     * again. The message keeps its attachments.
     */
    fun editMessage(messageId: Long, newText: String) {
        val state = _uiState.value
        if (state.isSending || state.needsSetup) return
        val original = state.messages.firstOrNull { it.id == messageId && it.isUser } ?: return
        val text = newText.trim()
        if (text.isEmpty() && original.attachments.isEmpty()) return
        _uiState.update { it.copy(isSending = true) }

        viewModelScope.launch {
            chatRepository.truncateFrom(
                conversationId,
                messageId,
                keepPaths = original.attachments.map { it.localPath }.toSet()
            )
            if (!persistUserTurn(text, original.attachments)) return@launch
            streamAnswer(photoAttached = original.attachments.any { it.kind == AttachmentKind.IMAGE })
        }
    }

    /** Stores the user's turn; false (and sending reset) when the thread no longer exists. */
    private suspend fun persistUserTurn(text: String, attachments: List<Attachment>): Boolean {
        val saved = runCatching {
            chatRepository.appendMessage(
                conversationId = conversationId,
                role = ROLE_USER,
                content = text,
                attachmentsJson = AttachmentCodec.encode(attachments)
            )
        }
        if (saved.isFailure) _uiState.update { it.copy(isSending = false) }
        return saved.isSuccess
    }

    /**
     * Streams an answer to the stored history into a placeholder, then persists it. With
     * [continuing] the stored answer is written on and replaced by the longer version.
     */
    private suspend fun streamAnswer(photoAttached: Boolean, continuing: MessageEntity? = null) {
        val placeholderId = -System.currentTimeMillis()
        activeAnswers += conversationId
        continuingId = continuing?.id
        _uiState.update { state ->
            state.copy(
                messages = state.messages.filterNot { it.id == continuing?.id } + ChatMessage(
                    id = placeholderId,
                    isUser = false,
                    content = continuing?.content.orEmpty(),
                    reasoning = continuing?.reasoning,
                    isThinking = continuing == null
                )
            )
        }

        val settings = settingsRepository.state.value
        val model = _uiState.value.threadModel
        val options = _uiState.value.options
        // Search results the answer used; stored with it so follow-up questions still see them.
        val searchFiles = mutableListOf<Attachment>()
        // A continuation only writes on; it must not do anything a second time.
        val tools = if (options.useTools && continuing == null) toolRunner(model ?: settings.model, options) else null
        val session = AnswerSession(
            ai = aiClient,
            callTools = { calls, finalRound -> tools?.run(calls, finalRound).orEmpty() },
            search = { queries, finalRound ->
                val report = webSearch.run(queries)
                report.errors.forEach { ErrorLog.record("search", it) }
                val results = SearchProtocol.resultsMessage(report, finalRound)
                if (report.hits.isNotEmpty()) {
                    searchFiles += AttachmentStore.saveText(appContext, "🔍 ${queries.first()}".take(60), results)
                }
                results
            }
        )
        val previous = AnswerMeta.decode(continuing?.meta)
        val earlierReasoning = continuing?.reasoning

        fun reasoningOf(snapshot: AnswerSnapshot): String? =
            listOfNotNull(earlierReasoning, snapshot.reasoning).joinToString("\n\n").ifBlank { null }

        fun render(snapshot: AnswerSnapshot) = _uiState.update { current ->
            current.copy(
                messages = current.messages.map { message ->
                    if (message.id != placeholderId) return@map message
                    message.copy(
                        content = snapshot.text,
                        reasoning = reasoningOf(snapshot),
                        isThinking = snapshot.text.isEmpty(),
                        status = snapshot.status
                    )
                }
            )
        }

        val changed = AtomicBoolean(false)
        val job = viewModelScope.launch {
            val painter = launch {
                var savedAt = System.currentTimeMillis()
                while (true) {
                    delay(RENDER_INTERVAL_MS)
                    if (!changed.getAndSet(false)) continue
                    val snapshot = withContext(Dispatchers.Default) { session.snapshot }
                    render(snapshot)
                    val now = System.currentTimeMillis()
                    if (now - savedAt >= PARTIAL_SAVE_INTERVAL_MS && snapshot.text.isNotBlank()) {
                        savedAt = now
                        val meta = answerMeta(snapshot, model, previous, stopped = false)
                        drafts.savePartial(
                            conversationId,
                            PartialAnswer(snapshot.text, reasoningOf(snapshot), meta.encode(), now, continuing?.id)
                        )
                    }
                }
            }
            try {
                val context = buildContext(model, before = continuing?.id ?: Long.MAX_VALUE)
                // A continuation must not turn into a new search.
                val searchEnabled = settings.webSearch && continuing == null
                session.run(
                    AnswerRequest(
                        system = buildSystemPrompt(context.summary, photoAttached, searchEnabled, options, tools?.specs.orEmpty()),
                        messages = context.messages,
                        model = model,
                        maxTokens = settings.outputTokens(options.maxOutputTokens),
                        options = RequestOptions(
                            EffortChoice.fromId(options.effort) ?: settings.effort,
                            // Code of a private repository goes only to the server the user allowed.
                            allowFallback = !ServiceLocator.appTools(appContext).isConfidential(conversationId)
                        ),
                        tools = tools?.specs.orEmpty(),
                        autoContinue = settings.autoContinue,
                        searchEnabled = searchEnabled,
                        continueFrom = continuing?.content.orEmpty()
                    ),
                    onChange = { changed.set(true) }
                )
            } finally {
                painter.cancel()
            }
        }
        streamJob = job

        // Persist whatever arrived, even when the user pressed stop or left the screen
        // (viewModelScope cancelled): NonCancellable lets the final write finish.
        try {
            job.join()
        } finally {
            withContext(NonCancellable) {
                val stored = finishAnswer(
                    placeholderId = placeholderId,
                    snapshot = session.snapshot,
                    reasoning = reasoningOf(session.snapshot),
                    stopped = job.isCancelled,
                    model = model,
                    continuing = continuing,
                    attachments = searchFiles + tools?.attachments.orEmpty()
                )
                if (!stored) AttachmentStore.deleteAll(searchFiles + tools?.attachments.orEmpty())
                val unsaved = session.snapshot.text
                if (!stored && continuing == null && unsaved.isNotBlank()) {
                    // The database refused the answer (storage full): keep it for the next start.
                    val meta = answerMeta(session.snapshot, model, null, job.isCancelled)
                    drafts.savePartial(
                        conversationId,
                        PartialAnswer(unsaved, reasoningOf(session.snapshot), meta.encode(), System.currentTimeMillis())
                    )
                } else {
                    drafts.clearPartial(conversationId)
                }
                activeAnswers -= conversationId
                if (streamJob === job) streamJob = null
            }
        }
    }

    /** The app's own tools and those of the MCP servers of this thread; null when there are none. */
    private suspend fun toolRunner(model: String, options: ConversationOptions): ToolRunner? {
        val pictures = _uiState.value.messages.flatMap { it.attachments }.filter { it.mimeType.startsWith("image/") && File(it.localPath).isFile }
        val tools = ServiceLocator.appTools(appContext).tools(ToolContext(conversationId, model, pictures)) +
            ServiceLocator.mcp(appContext).tools(options.mcpServers)
        val allowed = HashSet<String>()
        return ToolRunner(
            tools,
            approve = { spec, args -> spec.name in allowed || ask(spec, args, allowed) },
            log = ServiceLocator.toolLog(appContext)::add
        ).takeIf { it.specs.isNotEmpty() }
    }

    private suspend fun ask(spec: ToolSpec, args: JsonObject, allowed: MutableSet<String>): Boolean {
        val decision = CompletableDeferred<ToolDecision>()
        toolDecision = decision
        _uiState.update { it.copy(toolRequest = ToolRequest(spec.title, spec.source, args.toString(), spec.effect, spec.allowAlways != null)) }
        try {
            return when (decision.await()) {
                ToolDecision.NO -> false
                ToolDecision.ONCE -> true
                ToolDecision.THIS_ANSWER -> true.also { allowed += spec.name }
                ToolDecision.ALWAYS -> true.also {
                    allowed += spec.name
                    spec.allowAlways?.invoke()
                }
            }
        } finally {
            toolDecision = null
            _uiState.update { it.copy(toolRequest = null) }
        }
    }

    fun decideTool(decision: ToolDecision) {
        toolDecision?.complete(decision)
    }

    /** What the answer's footer shows; a continued answer adds up both parts. */
    private fun answerMeta(
        snapshot: AnswerSnapshot,
        model: String?,
        previous: AnswerMeta?,
        stopped: Boolean
    ): AnswerMeta {
        val report = snapshot.report
        val settings = settingsRepository.state.value
        val stop = when {
            stopped -> StopReason.STOPPED
            snapshot.error != null -> StopReason.ERROR
            else -> report?.stop ?: StopReason.COMPLETE
        }
        val reasoningTokens = listOfNotNull(previous?.reasoningTokens, snapshot.usage?.reasoningTokens)
        val asked = model ?: settings.model
        val answeredBy = report?.answeredBy ?: asked
        val cost = snapshot.usage?.let {
            settingsRepository.costOf(answeredBy, it.promptTokens.toLong(), it.completionTokens.toLong())
        }
        return AnswerMeta(
            model = answeredBy,
            insteadOf = asked.takeIf { it != answeredBy },
            effortSent = report?.sentEffort?.wire,
            effortConfirmed = report?.confirmedEffort,
            maxTokens = report?.maxTokens ?: 0,
            limitedByServer = report?.maxTokensLimitedByServer ?: false,
            reasoningTokens = reasoningTokens.takeIf { it.isNotEmpty() }?.sum(),
            firstTokenMs = previous?.firstTokenMs ?: snapshot.firstTokenMs,
            durationMs = (previous?.durationMs ?: 0L) + snapshot.durationMs,
            stop = stop.name,
            providerReason = report?.providerReason,
            continues = (previous?.continues ?: 0) + snapshot.continues,
            costUsd = listOfNotNull(previous?.costUsd, cost).takeIf { it.isNotEmpty() }?.sum(),
            receivedChars = (previous?.receivedChars ?: 0) + (report?.receivedChars ?: 0),
            storedChars = snapshot.text.length
        )
    }

    /**
     * Replaces the streaming placeholder with the stored answer. A stop before any text
     * stores nothing; a failure stores a short error bubble that is never resent to the model.
     * True when a real answer was stored (and [attachments] with it).
     */
    private suspend fun finishAnswer(
        placeholderId: Long,
        snapshot: AnswerSnapshot,
        reasoning: String?,
        stopped: Boolean,
        model: String?,
        continuing: MessageEntity?,
        attachments: List<Attachment>
    ): Boolean {
        val answer = snapshot.text.trim()
        val hasAnswer = answer.isNotEmpty()
        val error = snapshot.error
        val meta = answerMeta(snapshot, model, AnswerMeta.decode(continuing?.meta), stopped)
        if (error != null) ErrorLog.record("chat", "${error::class.simpleName}: ${error.userMessage}")

        // The thread may have been deleted mid-answer; then there is nothing to write into.
        val stored = runCatching {
            if (continuing != null) {
                fun total(before: Int?, added: Int?) = listOfNotNull(before, added).takeIf { it.isNotEmpty() }?.sum()
                // Nothing new arrived: the stored answer stays exactly as it was.
                answer.length > continuing.content.length && chatRepository.updateAnswer(
                    messageId = continuing.id,
                    content = answer,
                    promptTokens = total(continuing.promptTokens, snapshot.usage?.promptTokens),
                    completionTokens = total(continuing.completionTokens, snapshot.usage?.completionTokens),
                    reasoning = reasoning,
                    meta = meta.encode()
                )
            } else {
                val content = when {
                    hasAnswer -> answer
                    stopped -> return@runCatching false
                    error != null -> "응답을 받지 못했습니다. 다시 시도해 주세요."
                    else -> "응답이 비어 있습니다."
                }
                chatRepository.appendMessage(
                    conversationId = conversationId,
                    role = ROLE_ASSISTANT,
                    content = content,
                    isError = !hasAnswer,
                    promptTokens = snapshot.usage?.promptTokens,
                    completionTokens = snapshot.usage?.completionTokens,
                    reasoning = reasoning,
                    attachmentsJson = AttachmentCodec.encode(if (hasAnswer) attachments else emptyList()),
                    meta = meta.encode()
                )
                hasAnswer
            }
        }.getOrDefault(false)

        continuingId = null
        val messages = runCatching { chatRepository.messages(conversationId).map { it.toUi() } }.getOrNull()
        val notice = when {
            stopped -> null
            error != null -> bannerFor(error, model)
            continuing != null && !stored -> "이어서 쓸 내용을 받지 못했습니다."
            hasAnswer && !stored -> "답변을 저장하지 못했습니다. 저장 공간을 확인한 뒤 앱을 다시 열면 되살립니다."
            hasAnswer && meta.stopReason != StopReason.COMPLETE -> meta.stopReason.userText
            else -> null
        }
        _uiState.update { current ->
            current.copy(
                isSending = false,
                messages = messages ?: current.messages.filterNot { it.id == placeholderId },
                banner = notice ?: current.banner
            )
        }
        return stored
    }

    private fun buildSystemPrompt(
        summary: String?,
        photoAttached: Boolean,
        webSearch: Boolean,
        options: ConversationOptions,
        tools: List<ToolSpec>
    ): String = buildString {
        append(Prompts.SYSTEM)
        if (tools.isNotEmpty()) append("\n\n").append(ToolProtocol.instructions(tools))
        if (webSearch) append("\n\n").append(SearchProtocol.instructions(SearchProtocol.todayInKorea()))
        val custom = settingsRepository.state.value.customInstructions
        if (custom.isNotBlank()) {
            append("\n\n").append(Prompts.CUSTOM_INSTRUCTIONS_HEADER).append('\n').append(custom)
        }
        if (options.instructions.isNotBlank()) {
            append("\n\n").append(Prompts.THREAD_INSTRUCTIONS_HEADER).append('\n').append(options.instructions)
        }
        AnswerDetail.entries.firstOrNull { it.id == options.detail }?.prompt?.takeIf { it.isNotBlank() }?.let {
            append("\n\n").append(it)
        }
        if (!summary.isNullOrBlank()) {
            append("\n\n").append(Prompts.SUMMARY_HEADER).append('\n').append(summary)
        }
        if (photoAttached) append("\n\n").append(Prompts.PHOTO_HINT)
    }

    private class HistoryContext(val summary: String?, val messages: List<AiMessage>)

    /**
     * Rebuilds the conversation in API form.
     *
     * Error bubbles are app text, not model output, so they are never sent. When more than
     * [MAX_HISTORY_MESSAGES] messages are not yet covered by the thread's summary, the older
     * ones are folded into the summary (one extra short call) and only the latest
     * [KEEP_AFTER_SUMMARY] are sent in full. If summarising fails, the oldest messages are
     * simply dropped as before.
     */
    private suspend fun buildContext(model: String?, before: Long = Long.MAX_VALUE): HistoryContext {
        val all = chatRepository.messages(conversationId).filter { !it.isError && !it.isExcluded && it.id < before }
        val conversation = chatRepository.conversation(conversationId)
        var summary = conversation?.summary
        val upTo = conversation?.summaryUpToId ?: 0L
        var pending = all.filter { it.id > upTo }

        if (pending.size > MAX_HISTORY_MESSAGES) {
            val toFold = pending.dropLast(KEEP_AFTER_SUMMARY)
            val folded = summarize(summary, toFold, model)
            if (folded != null) {
                runCatching { chatRepository.setSummary(conversationId, folded, toFold.last().id) }
                summary = folded
                pending = pending.takeLast(KEEP_AFTER_SUMMARY)
            } else {
                pending = pending.takeLast(MAX_HISTORY_MESSAGES)
            }
        }

        // Pinned messages the summary has swallowed are sent word for word beside it.
        val firstKept = pending.firstOrNull()?.id ?: Long.MAX_VALUE
        val pinned = all.filter { it.isPinned && it.id < firstKept }.joinToString("\n\n") {
            (if (it.role == ROLE_USER) "사용자: " else "AI: ") + it.content
        }
        if (pinned.isNotEmpty()) summary = summary.orEmpty() + "\n\n[사용자가 고정한 메시지]\n" + pinned

        return HistoryContext(summary, mergeTurns(toAiMessages(pending)))
    }

    /** Some servers refuse two turns of the same side in a row, which leaving messages out can cause. */
    private fun mergeTurns(messages: List<AiMessage>): List<AiMessage> = messages.fold(emptyList()) { done, next ->
        val last = done.lastOrNull()
        if (last?.role != next.role) done + next
        else done.dropLast(1) + last.copy(text = last.text + "\n\n" + next.text, images = last.images + next.images)
    }

    private suspend fun summarize(previous: String?, messages: List<MessageEntity>, model: String?): String? {
        val transcript = buildString {
            if (!previous.isNullOrBlank()) append("[이전 요약]\n").append(previous).append("\n\n")
            append("[대화]\n")
            messages.forEach { m ->
                append(if (m.role == ROLE_USER) "사용자: " else "AI: ")
                append(m.content.take(SUMMARY_CHARS_PER_MESSAGE))
                val names = AttachmentCodec.decode(m.attachmentsJson).map { it.displayName }
                if (names.isNotEmpty()) append(" (첨부: ").append(names.joinToString()).append(')')
                append('\n')
            }
        }
        val result = aiClient.complete(
            systemPrompt = Prompts.SUMMARY_PROMPT,
            messages = listOf(AiMessage(AiRole.USER, transcript)),
            maxTokens = SUMMARY_MAX_TOKENS,
            model = model
        )
        return (result as? AiResult.Success)?.text?.takeIf { it.isNotBlank() }
    }

    /**
     * Photos and file contents are only resent for the last [ATTACHMENT_WINDOW_MESSAGES]
     * messages: resending every old photo as base64 on each turn costs megabytes of upload
     * and many tokens. Older attachments are replaced by a one-line note.
     */
    private suspend fun toAiMessages(recent: List<MessageEntity>): List<AiMessage> {
        // Never negative: with fewer than ATTACHMENT_WINDOW_MESSAGES stored messages every
        // index must count as inside the window (was `size - 4`, i.e. -3 for a new thread).
        val attachmentWindowStart = (recent.size - ATTACHMENT_WINDOW_MESSAGES).coerceAtLeast(0)

        return recent.mapIndexedNotNull { index, entity ->
            val allAttachments = AttachmentCodec.decode(entity.attachmentsJson)
            val resend = index >= attachmentWindowStart
            val attachments = if (resend) allAttachments else emptyList()

            val images = attachments
                .filter { it.kind == AttachmentKind.IMAGE }
                .mapNotNull { attachment ->
                    AttachmentStore.readBytes(attachment)?.let { bytes ->
                        AiImage(
                            mimeType = attachment.mimeType,
                            base64Data = Base64.encodeToString(bytes, Base64.NO_WRAP)
                        )
                    }
                }

            val textWithFiles = buildString {
                if (entity.content.isNotBlank()) append(entity.content)
                if (!resend && allAttachments.isNotEmpty()) {
                    if (isNotEmpty()) append("\n\n")
                    append("(이전에 첨부한 파일: ")
                    append(allAttachments.joinToString { it.displayName })
                    append(")")
                }
                attachments.filter { it.kind == AttachmentKind.TEXT_FILE }.forEach { file ->
                    val content = AttachmentStore.readText(file)
                    if (content.isNotBlank()) {
                        if (isNotEmpty()) append("\n\n")
                        append("### 첨부 파일: ${file.displayName}\n")
                        append(Prompts.fenced(content.take(AttachmentStore.MAX_CHAT_CHARS)))
                        if (content.length > AttachmentStore.MAX_CHAT_CHARS) {
                            append("\n(파일이 길어 앞 ${AttachmentStore.MAX_CHAT_CHARS}자만 보냈습니다. 전체는 ${content.length}자입니다. 뒷부분이 필요하면 사용자에게 알려 주세요.)")
                        }
                    }
                }
            }

            if (textWithFiles.isBlank() && images.isEmpty()) {
                null
            } else {
                AiMessage(
                    role = if (entity.role == ROLE_USER) AiRole.USER else AiRole.ASSISTANT,
                    text = textWithFiles,
                    images = images
                )
            }
        }
    }

    /** Auto-names the thread from the first user message, like ChatGPT's history. */
    private fun generateTitle(firstMessage: String) {
        if (firstMessage.isBlank()) return
        autoTitleJob?.cancel()
        autoTitleJob = viewModelScope.launch {
            val result = aiClient.complete(
                systemPrompt = Prompts.TITLE_PROMPT,
                messages = listOf(AiMessage(AiRole.USER, firstMessage)),
                // 64 was too small for reasoning models: thinking ate the budget and the
                // title silently fell back to the message prefix (or came back empty).
                maxTokens = TITLE_MAX_TOKENS,
                model = _uiState.value.threadModel
            )
            val generated = (result as? AiResult.Success)?.text
            val title = generated
                ?.lineSequence()?.firstOrNull()?.trim()?.trim('"', '.', '。', ' ')
                ?.takeIf { it.isNotBlank() }
                ?.take(30)
                ?: firstMessage.lineSequence().first().take(24)

            runCatching { chatRepository.renameConversation(conversationId, title) }
        }
    }

    /**
     * Stops an in-flight answer. Cancelling closes the HTTP stream; the sender then stores
     * the text that already arrived and clears [ChatUiState.isSending].
     */
    fun stopGenerating() {
        streamJob?.cancel()
    }

    override fun onCleared() {
        super.onCleared()
        // The last keystrokes may still be waiting for the delayed save. Unsent photos stay with
        // the draft; deleting the thread removes them.
        val draft = currentDraft(_uiState.value)
        draftScope.launch { drafts.saveDraft(conversationId, draft) }
    }

    companion object {
        /** Threads whose answer is being written right now, by any view model. */
        private val activeAnswers: MutableSet<Long> = ConcurrentHashMap.newKeySet()

        /** Outlives the view model so the final draft save is not cancelled with it. */
        private val draftScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private const val ESTIMATE_DELAY_MS = 600L
        private const val TOKENS_PER_IMAGE = 1100
        private const val BYTES_PER_TOKEN = 3L
        private const val DRAFT_SAVE_DELAY_MS = 400L

        /** Redrawing for every token is wasted work; about 12 updates a second look smooth. */
        private const val RENDER_INTERVAL_MS = 80L
        private const val PARTIAL_SAVE_INTERVAL_MS = 2_000L

        const val ROLE_USER = "user"
        const val ROLE_ASSISTANT = "assistant"

        /** Unsummarised messages allowed before old ones are folded into the summary. */
        private const val MAX_HISTORY_MESSAGES = 30

        /** Messages kept verbatim after a fold, so the latest turns stay exact. */
        private const val KEEP_AFTER_SUMMARY = 10

        /**
         * Attachments that can wait for one message. Every photo is uploaded with the message,
         * so this keeps a single request to a sensible size.
         */
        const val MAX_PENDING_ATTACHMENTS = 10

        /** Links read per message; more would mostly add tokens, not answers. */
        private const val MAX_LINKS = 3

        /** Only the latest messages resend their photos/files (about the last two turns). */
        private const val ATTACHMENT_WINDOW_MESSAGES = 4

        private const val SUMMARY_MAX_TOKENS = 2048
        private const val TITLE_MAX_TOKENS = 512
        private const val SUMMARY_CHARS_PER_MESSAGE = 4000

        fun factory(
            context: Context,
            conversationId: Long,
            chatRepository: ChatRepository,
            settingsRepository: SettingsRepository,
            aiClient: AiClient
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                ChatViewModel(
                    appContext = context.applicationContext,
                    conversationId = conversationId,
                    chatRepository = chatRepository,
                    settingsRepository = settingsRepository,
                    aiClient = aiClient,
                    linkReader = ServiceLocator.links(),
                    webSearch = ServiceLocator.webSearch(context),
                    drafts = ServiceLocator.drafts(context),
                    usage = ServiceLocator.usage(context)
                )
            }
        }
    }
}
