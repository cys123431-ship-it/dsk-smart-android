package com.dskapp.ui.chat

import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.saveable.rememberSaveable
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuOpen
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.chat.Attachment
import com.dskapp.data.commands.CommandApplier
import com.dskapp.data.commands.PromptCommand
import com.dskapp.di.ServiceLocator
import com.dskapp.ui.voice.SpeechReader
import com.dskapp.data.chat.ConversationEntity
import com.dskapp.data.export.ExportFormat
import com.dskapp.data.export.ExportService
import com.dskapp.ui.components.ChatComposer
import com.dskapp.data.settings.ServerPresets
import com.dskapp.ui.components.ModelPickerSheet
import com.dskapp.ui.components.modelLabel
import com.dskapp.ui.video.MediaPlayerDialog
import com.dskapp.ui.voice.VoiceChat
import com.dskapp.ui.voice.VoiceInputController
import kotlinx.coroutines.flow.map
import java.io.File
import kotlinx.coroutines.launch

/**
 * Full chat screen.
 *
 * Mirrors ChatGPT: a slim top bar with drawer + new-chat + export actions, the message list,
 * and the composer pinned above the keyboard. History is a modal drawer on phones and a
 * fixed left pane when [permanentDrawer] is true (wide screens such as an unfolded phone);
 * pickers, camera and voice input are shared by both layouts.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    conversations: List<ConversationEntity>,
    currentConversationId: Long,
    onSelectConversation: (Long) -> Unit,
    onNewChat: () -> Unit,
    onDeleteConversation: (Long) -> Unit,
    onTogglePin: (ConversationEntity) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSearch: () -> Unit,
    permanentDrawer: Boolean = false,
    startAction: StartAction? = null,
    onStartActionHandled: () -> Unit = {},
    onOpenBookmarks: () -> Unit = {},
    onOpenSchedule: () -> Unit = {},
    onOpenTools: () -> Unit = {},
    folders: FolderActions = FolderActions(),
    onMakeDocument: (request: String) -> Unit = {},
    onSpeechFile: (text: String) -> Unit = {},
    onOpenMedia: (Uri) -> Unit = {}
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val commands by remember { ServiceLocator.commands(context) }.commands.collectAsStateWithLifecycle()

    // Read-aloud engine: created on the first 🔊 tap, shut down with the screen.
    val speechReader = remember {
        SpeechReader(context) { message -> scope.launch { snackbarHostState.showSnackbar(message) } }
    }
    DisposableEffect(speechReader) {
        onDispose { speechReader.release() }
    }
    val speakingId by speechReader.speakingId.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(DrawerValue.Closed)

    var cameraCapture by remember { mutableStateOf<CameraCapture?>(null) }
    var isListening by remember { mutableStateOf(false) }

    // Speech recognizer is created lazily and released with the screen.
    val voiceController = remember {
        VoiceInputController(
            context = context,
            onPartial = viewModel::onInputChange,
            onFinal = viewModel::onInputChange,
            onError = { message ->
                isListening = false
                scope.launch { snackbarHostState.showSnackbar(message) }
            },
            onStateChanged = { isListening = it }
        )
    }

    DisposableEffect(Unit) {
        onDispose { voiceController.release() }
    }

    val micPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            voiceController.start()
        } else {
            scope.launch { snackbarHostState.showSnackbar("음성 입력에는 마이크 권한이 필요합니다.") }
        }
    }

    val toggleVoice: () -> Unit = {
        if (isListening) {
            voiceController.stop()
        } else {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

            if (granted) {
                voiceController.start()
            } else {
                micPermission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    LaunchedEffect(state.banner) {
        state.banner?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeBanner()
        }
    }

    // Several photos / files in one go. The photo picker enforces the count itself; the file
    // picker cannot, so the view model trims what does not fit and says so.
    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(ChatViewModel.MAX_PENDING_ATTACHMENTS)
    ) { uris ->
        viewModel.attachImages(uris)
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        viewModel.attachDocuments(uris)
    }

    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        cameraCapture?.let { capture ->
            // The full-size original is deleted after import (or right away when cancelled).
            if (success) viewModel.attachImage(capture.uri, tempFile = capture.file) else capture.file.delete()
        }
        cameraCapture = null
    }

    val mediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(onOpenMedia) }

    var playing by remember { mutableStateOf<Attachment?>(null) }
    playing?.let { file ->
        MediaPlayerDialog(file.localPath, file.displayName, file.mimeType, onDismiss = { playing = null })
    }

    var voiceChat by remember { mutableStateOf(false) }
    if (voiceChat) {
        VoiceChat(
            state = state,
            reader = speechReader,
            onSay = { text -> viewModel.onInputChange(text); viewModel.send() },
            onStopAnswer = viewModel::stopGenerating,
            onClose = { voiceChat = false }
        )
    }

    // Reads answers that finish while this screen is open, not the ones already there.
    val readAnswers by remember { ServiceLocator.settings(context) }.state.map { it.readAnswers }.collectAsStateWithLifecycle(false)
    var wasSending by remember(state.conversationId) { mutableStateOf(false) }
    LaunchedEffect(state.conversationId, state.isSending) {
        val finished = wasSending && !state.isSending
        wasSending = state.isSending
        val last = state.messages.lastOrNull()
        if (finished && readAnswers && !voiceChat && last != null && last.isExportable) speechReader.speak(last.id, last.content)
    }

    val pickCamera: () -> Unit = {
        val capture = createCameraCapture(context)
        if (capture != null) {
            cameraCapture = capture
            // Phones without a camera app (work profiles) throw instead of returning.
            runCatching { cameraLauncher.launch(capture.uri) }.onFailure {
                cameraCapture = null
                capture.file.delete()
                scope.launch { snackbarHostState.showSnackbar("카메라 앱을 열 수 없습니다.") }
            }
        } else {
            scope.launch { snackbarHostState.showSnackbar("카메라를 사용할 수 없습니다.") }
        }
    }

    // Launcher shortcuts "사진으로 질문" / "음성으로 질문" land here in a fresh thread.
    LaunchedEffect(startAction) {
        when (startAction) {
            StartAction.CAMERA -> pickCamera()
            StartAction.VOICE -> if (!isListening) toggleVoice()
            null -> return@LaunchedEffect
        }
        onStartActionHandled()
    }

    val chat: @Composable (onOpenDrawer: (() -> Unit)?, modifier: Modifier) -> Unit = { onOpenDrawer, modifier ->
        ChatScaffold(
            state = state,
            viewModel = viewModel,
            snackbarHostState = snackbarHostState,
            onOpenDrawer = onOpenDrawer,
            onNewChat = onNewChat,
            onAttachmentClick = { attachment ->
                if (attachment.mimeType.startsWith("audio/") || attachment.mimeType.startsWith("video/")) {
                    speechReader.stop()
                    playing = attachment
                } else {
                    openAttachment(context, attachment)
                }
            },
            onPickImage = {
                imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            onPickFile = {
                filePicker.launch(DOCUMENT_MIME_TYPES)
            },
            onPickCamera = pickCamera,
            onPickMedia = { mediaPicker.launch(arrayOf("audio/*", "video/*")) },
            onVoiceChat = { voiceChat = true },
            isListening = isListening,
            onToggleVoice = toggleVoice,
            onOpenSearch = onOpenSearch,
            commands = commands,
            onCommand = { command -> viewModel.onInputChange(CommandApplier.apply(command.prompt, state.input)) },
            speakingId = speakingId,
            onSpeak = { message -> speechReader.speak(message.id, message.content) },
            actions = MessageActions(
                onPin = viewModel::togglePinned,
                onExclude = viewModel::toggleExcluded,
                onBranch = { id -> viewModel.branchFrom(id, onSelectConversation) },
                onQuote = viewModel::quote,
                onMakeDocument = onMakeDocument,
                onSpeechFile = onSpeechFile
            ),
            modifier = modifier
        )
    }

    if (permanentDrawer) {
        Row(modifier = Modifier.fillMaxSize()) {
            ConversationDrawer(
                conversations = conversations,
                selectedId = currentConversationId,
                onSelect = onSelectConversation,
                onNewChat = onNewChat,
                onDelete = onDeleteConversation,
                onTogglePin = onTogglePin,
                onOpenSettings = onOpenSettings,
                onOpenSearch = onOpenSearch,
                modifier = Modifier.width(300.dp),
                onOpenBookmarks = onOpenBookmarks,
                onOpenSchedule = onOpenSchedule,
                onOpenTools = onOpenTools,
                folders = folders
            )
            chat(
                null,
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Start))
            )
        }
        return
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet {
                ConversationDrawer(
                    conversations = conversations,
                    selectedId = currentConversationId,
                    onSelect = {
                        onSelectConversation(it)
                        scope.launch { drawerState.close() }
                    },
                    onNewChat = {
                        onNewChat()
                        scope.launch { drawerState.close() }
                    },
                    onDelete = onDeleteConversation,
                    onTogglePin = onTogglePin,
                    onOpenSettings = {
                        scope.launch { drawerState.close() }
                        onOpenSettings()
                    },
                    onOpenSearch = {
                        scope.launch { drawerState.close() }
                        onOpenSearch()
                    },
                    onOpenBookmarks = {
                        scope.launch { drawerState.close() }
                        onOpenBookmarks()
                    },
                    onOpenSchedule = {
                        scope.launch { drawerState.close() }
                        onOpenSchedule()
                    },
                    onOpenTools = {
                        scope.launch { drawerState.close() }
                        onOpenTools()
                    },
                    folders = folders
                )
            }
        }
    ) {
        chat({ scope.launch { drawerState.open() } }, Modifier)
    }
}

/** Something to do right after the screen opens (from a launcher shortcut). */
enum class StartAction { CAMERA, VOICE }

/** What the "파일" picker offers: plain text plus Word, PowerPoint and PDF. */
private val DOCUMENT_MIME_TYPES = arrayOf(
    "text/*",
    "application/json",
    "application/xml",
    "application/pdf",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "application/vnd.openxmlformats-officedocument.presentationml.presentation"
)

/** A camera target: the cache file and the content URI handed to the camera app. */
private class CameraCapture(val file: File, val uri: Uri)

/** Creates a cache file + content URI for the camera intent. */
private fun createCameraCapture(context: Context): CameraCapture? = runCatching {
    val dir = File(context.cacheDir, "camera").apply { mkdirs() }
    val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
    file.createNewFile()
    CameraCapture(file, FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file))
}.getOrNull()

/**
 * Opens a saved attachment in whatever app handles it. The file lives in app-private
 * storage, so it is exposed through the same FileProvider used for exports.
 */
private fun openAttachment(context: Context, attachment: Attachment) {
    val file = File(attachment.localPath)
    if (!file.exists()) return

    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, attachment.mimeType)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}

/** Bar + list + composer, shared by the phone and tablet layouts. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatScaffold(
    state: ChatUiState,
    viewModel: ChatViewModel,
    snackbarHostState: SnackbarHostState,
    onOpenDrawer: (() -> Unit)?,
    onNewChat: () -> Unit,
    onAttachmentClick: (Attachment) -> Unit,
    onPickImage: () -> Unit,
    onPickCamera: () -> Unit,
    onPickMedia: () -> Unit = {},
    onVoiceChat: () -> Unit = {},
    onPickFile: () -> Unit,
    onOpenSearch: () -> Unit,
    isListening: Boolean = false,
    onToggleVoice: () -> Unit = {},
    commands: List<PromptCommand> = emptyList(),
    onCommand: (PromptCommand) -> Unit = {},
    speakingId: Long? = null,
    onSpeak: (ChatMessage) -> Unit = {},
    actions: MessageActions? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val exportService = remember { ExportService(context) }
    var showExportSheet by remember { mutableStateOf(false) }
    var showOptions by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = state.title.ifBlank { "새 대화" },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        ThreadModelPicker(
                            state = state,
                            onSelect = viewModel::setThreadModel,
                            onOpen = viewModel::refreshModels
                        )
                    }
                },
                navigationIcon = {
                    if (onOpenDrawer != null) {
                        IconButton(onClick = onOpenDrawer) {
                            Icon(
                                Icons.AutoMirrored.Filled.MenuOpen,
                                contentDescription = "대화 목록"
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { showOptions = true }) {
                        Icon(
                            Icons.Filled.Tune,
                            contentDescription = "이 대화 설정",
                            tint = if (state.options.isDefault) LocalContentColor.current else MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(onClick = onOpenSearch) {
                        Icon(Icons.Filled.Search, contentDescription = "검색")
                    }
                    IconButton(onClick = onNewChat) {
                        Icon(Icons.AutoMirrored.Filled.NoteAdd, contentDescription = "새 채팅")
                    }
                    IconButton(
                        onClick = { showExportSheet = true },
                        enabled = state.messages.any { it.isExportable }
                    ) {
                        Icon(Icons.Filled.IosShare, contentDescription = "내보내기")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        bottomBar = {
            ChatComposer(
                value = state.input,
                onValueChange = viewModel::onInputChange,
                onSend = viewModel::send,
                onStop = viewModel::stopGenerating,
                isSending = state.isSending,
                pendingAttachments = state.pendingAttachments,
                onRemoveAttachment = viewModel::removePendingAttachment,
                onPickImage = onPickImage,
                onPickCamera = onPickCamera,
                onPickMedia = onPickMedia,
                onVoiceChat = onVoiceChat,
                onPickFile = onPickFile,
                isImporting = state.isImporting,
                canSend = state.canSend,
                isListening = isListening,
                onToggleVoice = onToggleVoice,
                commands = commands,
                onCommand = onCommand,
                agentMode = state.agentMode,
                onToggleAgent = viewModel::toggleAgentMode,
                estimate = state.estimate
            )
        }
    ) { padding ->
        ChatContent(
            state = state,
            onSuggestionClick = viewModel::onSuggestionClick,
            onAttachmentClick = onAttachmentClick,
            onEdit = viewModel::editMessage,
            onRegenerate = viewModel::regenerate,
            speakingId = speakingId,
            onSpeak = onSpeak,
            onToggleBookmark = viewModel::toggleBookmark,
            onContinue = viewModel::continueAnswer,
            actions = actions,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        )
    }

    state.toolRequest?.let { ToolRequestDialog(it, viewModel::decideTool) }

    if (showOptions) {
        ThreadOptionsSheet(
            options = state.options,
            defaultEffort = state.defaultEffort,
            defaultMaxTokens = state.defaultMaxOutputTokens,
            onChange = viewModel::setOptions,
            onModel = viewModel::setThreadModel,
            onDismiss = { showOptions = false }
        )
    }

    val lastAssistant = state.messages.lastOrNull { it.isExportable }

    if (showExportSheet && lastAssistant != null) {
        ExportSheet(
            onDismiss = { showExportSheet = false },
            onExport = { format ->
                showExportSheet = false
                scope.launch {
                    val result = exportService.export(
                        markdown = lastAssistant.content,
                        title = state.title.ifBlank { "DSK 문서" },
                        format = format
                    )
                    result.fold(
                        onSuccess = { exported ->
                            snackbarHostState.showSnackbar("${exported.file.name} 생성 완료")
                            runCatching { exportService.share(exported) }
                        },
                        onFailure = {
                            snackbarHostState.showSnackbar("내보내기 실패: ${it.message}")
                        }
                    )
                }
            }
        )
    }
}


/**
 * Small "model ▾" line under the title. The choice applies to this thread only; the first
 * entry returns the thread to the default model from Settings.
 */
@Composable
private fun ThreadModelPicker(state: ChatUiState, onSelect: (String?) -> Unit, onOpen: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(
            modifier = Modifier.clickable {
                expanded = true
                onOpen()
            },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = ServerPresets.shortName(state.activeModel),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Icon(
                Icons.Filled.ArrowDropDown,
                contentDescription = "이 대화의 모델 바꾸기",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
        }
    }
    if (expanded) {
        ModelPickerSheet(
            title = "이 대화의 모델",
            selected = state.threadModel,
            onSelect = onSelect,
            onDismiss = { expanded = false },
            defaultLabel = "기본 모델 (${ServerPresets.shortName(state.defaultModel)})",
            showAuto = true
        )
    }
}

