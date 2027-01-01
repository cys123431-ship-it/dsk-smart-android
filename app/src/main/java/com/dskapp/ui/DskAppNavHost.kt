package com.dskapp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.dskapp.data.schedule.ScheduleRepository
import com.dskapp.di.ServiceLocator
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.HealthAndSafety
import com.dskapp.ui.bookmarks.BookmarksScreen
import com.dskapp.ui.compare.CompareScreen
import com.dskapp.ui.compare.CompareViewModel
import com.dskapp.ui.diagnostics.DiagnosticsScreen
import com.dskapp.ui.diagnostics.DiagnosticsViewModel
import com.dskapp.ui.tools.ToolEntry
import com.dskapp.ui.tools.ToolsScreen
import com.dskapp.ui.usage.UsageScreen
import com.dskapp.ui.usage.UsageViewModel
import com.dskapp.ui.bookmarks.BookmarksViewModel
import com.dskapp.ui.schedule.ScheduleScreen
import com.dskapp.ui.schedule.ScheduleViewModel
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.History
import androidx.compose.runtime.rememberCoroutineScope
import com.dskapp.data.audio.AudioHandler
import com.dskapp.data.audio.AudioSpec
import com.dskapp.data.work.WorkPayload
import com.dskapp.ui.chat.ChatScreen
import com.dskapp.ui.chat.FolderActions
import android.widget.Toast
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Movie
import com.dskapp.data.attachment.AttachmentStore
import com.dskapp.ui.video.VideoStudioScreen
import com.dskapp.ui.video.VideoStudioViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.dskapp.ui.audio.AudioStudioScreen
import com.dskapp.ui.audio.AudioStudioViewModel
import com.dskapp.ui.image.ImageStudioScreen
import com.dskapp.ui.image.ImageStudioViewModel
import com.dskapp.ui.mcp.McpScreen
import com.dskapp.ui.mcp.McpViewModel
import com.dskapp.ui.mcp.ToolLogScreen
import com.dskapp.ui.role.RolesScreen
import com.dskapp.ui.share.SharedContent
import com.dskapp.ui.task.TaskScreen
import com.dskapp.ui.task.TaskViewModel
import com.dskapp.ui.voice.SpeechText
import kotlinx.coroutines.launch
import com.dskapp.ui.chat.ChatViewModel
import com.dskapp.ui.chat.ConversationListViewModel
import com.dskapp.ui.chat.SearchScreen
import com.dskapp.ui.chat.SearchViewModel
import com.dskapp.ui.settings.SettingsScreen
import com.dskapp.ui.settings.SettingsViewModel
import com.dskapp.ui.remote.RemoteChatScreen
import com.dskapp.ui.remote.RemoteChatViewModel
import com.dskapp.ui.remote.RemoteSessionsScreen
import com.dskapp.ui.remote.RemoteSessionsViewModel
import androidx.navigation.toRoute
import com.dskapp.ui.chat.StartAction
import com.dskapp.ui.share.LaunchAction
import com.dskapp.ui.document.DocumentScreen
import com.dskapp.ui.document.DocumentViewModel
import com.dskapp.ui.github.CodeReviewScreen
import com.dskapp.ui.github.CodeReviewViewModel
import com.dskapp.ui.github.GitHubScreen
import com.dskapp.ui.github.RepoScreen
import com.dskapp.ui.github.RepoViewModel
import com.dskapp.ui.github.GitHubViewModel
import com.dskapp.ui.library.LibraryScreen
import com.dskapp.ui.library.LibraryViewModel
import com.dskapp.ui.work.WorkScreen
import com.dskapp.ui.work.WorkViewModel
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderOpen
import com.dskapp.ui.share.LaunchInbox
import kotlinx.serialization.Serializable

@Serializable
private data object ChatRoute

@Serializable
private data object SettingsRoute

@Serializable
private data object SearchRoute

@Serializable
private data object BookmarksRoute

@Serializable
private data object ScheduleRoute

@Serializable
private data object RemoteSessionsRoute

@Serializable
private data object ToolsRoute

@Serializable
private data object UsageRoute

@Serializable
private data object DiagnosticsRoute

@Serializable
private data object CompareRoute

/** [conversationId] 0 starts without a conversation. */
@Serializable
private data class DocumentRoute(val conversationId: Long = 0, val request: String = "", val source: Long = 0)

/** [id] 0 shows the list. */
@Serializable
private data class WorkRoute(val id: Long = 0)

@Serializable
private data object LibraryRoute

@Serializable
private data object GitHubRoute

@Serializable
private data object McpRoute

@Serializable
private data object ToolLogRoute

@Serializable
private data class TaskRoute(val conversationId: Long = 0)

@Serializable
private data object RolesRoute

/** [item] is a file of the library to start with, 0 none. */
@Serializable
private data class ImageRoute(val item: Long = 0, val conversationId: Long = 0)

@Serializable
private data class VideoRoute(val item: Long = 0, val conversationId: Long = 0)

@Serializable
private data class AudioRoute(val item: Long = 0, val conversationId: Long = 0)

/** [key] is LinkedRepo.key. */
@Serializable
private data class RepoRoute(val key: String)

@Serializable
private data class CodeReviewRoute(val workId: Long)

/** [sessionId] empty starts a new PC session; otherwise that goose chat is loaded. */
@Serializable
private data class RemoteChatRoute(val sessionId: String = "", val title: String = "")

/**
 * App shell.
 *
 * A single chat destination keeps the selected conversation in local state, so switching
 * threads does not pile up back-stack entries. Window width decides the presentation:
 * permanent history pane on tablets (>= 840dp), modal drawer on phones - the same
 * responsive split ChatGPT uses.
 */
@Composable
fun DskAppNavHost() {
    val navController = rememberNavController()
    val context = LocalContext.current

    val chatRepository = ServiceLocator.chats(context)
    val settingsRepository = ServiceLocator.settings(context)
    val aiClient = ServiceLocator.aiClient(context)

    val listViewModel: ConversationListViewModel = viewModel(
        factory = ConversationListViewModel.factory(chatRepository)
    )
    val conversations by listViewModel.conversations.collectAsStateWithLifecycle()

    var selectedId by rememberSaveable { mutableLongStateOf(0L) }

    // A launch request (share, launcher shortcut) waiting for the thread created for it.
    var launchTarget by remember { mutableStateOf<Pair<Long, LaunchAction>?>(null) }

    // Follow the newest thread until the user picks one explicitly.
    LaunchedEffect(conversations) {
        // A thread just created for a launch may not be in a stale list yet; keep it selected.
        if (launchTarget?.first == selectedId) return@LaunchedEffect
        if (selectedId == 0L || conversations.none { it.id == selectedId }) {
            conversations.firstOrNull()?.let { selectedId = it.id }
        }
    }

    // One ViewModelStore for the open thread only, cleared when another thread is selected.
    // Keying viewModel() by id in the shared back-stack entry kept every thread ever opened
    // (and its DB observers) alive until the app was killed. It lives outside the NavHost so
    // a trip to Settings/Search keeps the draft, pending photos and a running answer.
    val chatOwner = remember(selectedId) { ConversationViewModelOwner() }
    DisposableEffect(chatOwner) {
        onDispose { chatOwner.viewModelStore.clear() }
    }

    // Shares and launcher shortcuts open in a fresh thread; a notification opens its thread.
    val pendingLaunch by LaunchInbox.pending.collectAsStateWithLifecycle()
    LaunchedEffect(pendingLaunch) {
        val action = pendingLaunch ?: return@LaunchedEffect
        LaunchInbox.consume(action)
        navController.popBackStack(ChatRoute, inclusive = false)
        if (action is LaunchAction.OpenConversation) {
            selectedId = action.conversationId
        } else {
            listViewModel.newConversation { id ->
                launchTarget = id to action
                selectedId = id
            }
        }
    }

    val scope = rememberCoroutineScope()

    /** Opens a fresh thread with [text] in its input. */
    fun openWithText(text: String) = LaunchInbox.offer(LaunchAction.Share(SharedContent(text, emptyList())))

    NavHost(navController = navController, startDestination = ChatRoute) {
        composable<ChatRoute> {
            if (selectedId == 0L) {
                PreparingScreen()
                return@composable
            }

            val chatViewModel: ChatViewModel = viewModel(
                viewModelStoreOwner = chatOwner,
                factory = ChatViewModel.factory(
                    context = context,
                    conversationId = selectedId,
                    chatRepository = chatRepository,
                    settingsRepository = settingsRepository,
                    aiClient = aiClient
                )
            )

            val target = launchTarget?.takeIf { it.first == selectedId }
            val startAction = when (target?.second) {
                is LaunchAction.Camera -> StartAction.CAMERA
                is LaunchAction.Voice -> StartAction.VOICE
                else -> null
            }
            if (target != null && startAction == null) {
                LaunchedEffect(target) {
                    (target.second as? LaunchAction.Share)?.let {
                        chatViewModel.acceptShare(it.content.text, it.content.uris)
                    }
                    launchTarget = null
                }
            }

            ChatScreen(
                viewModel = chatViewModel,
                conversations = conversations,
                currentConversationId = selectedId,
                onSelectConversation = { selectedId = it },
                onNewChat = { listViewModel.newConversation { id -> selectedId = id } },
                onDeleteConversation = listViewModel::delete,
                onTogglePin = listViewModel::togglePin,
                onOpenSettings = { navController.navigate(SettingsRoute) },
                onOpenSearch = { navController.navigate(SearchRoute) },
                permanentDrawer = LocalConfiguration.current.screenWidthDp >= TABLET_MIN_WIDTH_DP,
                startAction = startAction,
                onStartActionHandled = { launchTarget = null },
                onOpenBookmarks = { navController.navigate(BookmarksRoute) },
                onOpenSchedule = { navController.navigate(ScheduleRoute) },
                onOpenTools = { navController.navigate(ToolsRoute) },
                folders = FolderActions(listViewModel::rename, listViewModel::move, listViewModel::renameFolder),
                // The text travels as a file: a long answer does not fit into a navigation route.
                onMakeDocument = { text ->
                    scope.launch {
                        val item = ServiceLocator.library(context).create("대화 내용.md", "text/markdown", "대화", conversationId = selectedId) { it.writeText(text) }
                        navController.navigate(DocumentRoute(selectedId, "이 내용을 바탕으로 문서를 만들어 주세요.", item.id))
                    }
                },
                onOpenMedia = { uri ->
                    scope.launch {
                        val mime = context.contentResolver.getType(uri) ?: "audio/mpeg"
                        val item = runCatching {
                            withContext(Dispatchers.IO) {
                                requireNotNull(context.contentResolver.openInputStream(uri)).use { stream ->
                                    ServiceLocator.library(context).import(stream, AttachmentStore.displayName(context, uri) ?: "녹음", mime)
                                }
                            }
                        }.getOrNull()
                        if (item == null) {
                            Toast.makeText(context, "파일을 불러오지 못했습니다.", Toast.LENGTH_SHORT).show()
                        } else {
                            navController.navigate(if (mime.startsWith("video/")) VideoRoute(item.id, selectedId) else AudioRoute(item.id, selectedId))
                        }
                    }
                },
                onSpeechFile = { text ->
                    scope.launch {
                        val spoken = SpeechText.chunks(text).joinToString("\n\n")
                        val id = ServiceLocator.work(context).add(
                            AudioHandler.KIND, "음성 만들기", WorkPayload(AudioSpec(speakText = spoken, title = "답변 음성").encode()), selectedId
                        )
                        navController.navigate(WorkRoute(id))
                    }
                }
            )
        }

        composable<ToolsRoute> {
            ToolsScreen(
                groups = listOf(
                    "만들기" to listOf(
                        ToolEntry("문서 만들기", "긴 보고서와 자료를 목차부터 차례로 쓰고 Word·PDF·PPT·Excel로 만듭니다.", Icons.Filled.Description) {
                            navController.navigate(DocumentRoute())
                        },
                        ToolEntry("이미지 만들기·고치기", "그림을 그리고, 사진의 일부를 바꾸거나 배경을 지웁니다.", Icons.Filled.Brush) {
                            navController.navigate(ImageRoute())
                        },
                        ToolEntry("음성 작업", "녹음을 글로 옮기고 요약하며, 소리를 자르고 다듬고 글을 음성으로 만듭니다.", Icons.Filled.GraphicEq) {
                            navController.navigate(AudioRoute())
                        },
                        ToolEntry("영상 작업", "영상을 자르고 붙이고, 자막과 요약을 만들고, 사진이나 글로 영상을 만듭니다.", Icons.Filled.Movie) {
                            navController.navigate(VideoRoute())
                        },
                        ToolEntry("여러 단계 작업", "큰 일을 단계로 나누고 여러 모델이 나누어 맡아 끝까지 처리합니다.", Icons.Filled.AccountTree) {
                            navController.navigate(TaskRoute())
                        },
                        ToolEntry("진행 중인 작업", "오래 걸리는 작업의 진행 상황을 보고 멈추거나 이어서 합니다.", Icons.Filled.Checklist) {
                            navController.navigate(WorkRoute())
                        },
                        ToolEntry("파일 보관함", "만든 문서와 받은 파일을 모아 보고 공유합니다.", Icons.Filled.FolderOpen) {
                            navController.navigate(LibraryRoute)
                        }
                    ),
                    "연결" to listOf(
                        ToolEntry("GitHub", "저장소를 살펴보고 AI가 고친 코드를 확인해 커밋합니다.", Icons.Filled.Code) {
                            navController.navigate(GitHubRoute)
                        },
                        ToolEntry("MCP 서버", "외부 도구와 자료를 연결하고 어디까지 허용할지 정합니다.", Icons.Filled.Extension) {
                            navController.navigate(McpRoute)
                        },
                        ToolEntry("도구 실행 기록", "AI가 어떤 도구를 언제 무엇으로 실행했는지 봅니다.", Icons.Filled.History) {
                            navController.navigate(ToolLogRoute)
                        }
                    ),
                    "모델" to listOf(
                        ToolEntry("모델 비교", "같은 질문을 여러 모델에 보내 답을 나란히 보고 하나로 합칩니다.", Icons.AutoMirrored.Filled.CompareArrows) {
                            navController.navigate(CompareRoute)
                        }
                    ),
                    "관리" to listOf(
                        ToolEntry("역할", "조사원, 글쓴이처럼 자주 쓰는 AI 역할을 저장합니다.", Icons.Filled.Groups) {
                            navController.navigate(RolesRoute)
                        },
                        ToolEntry("비용과 통계", "날짜·모델·서버별 사용량을 보고 한 달 한도를 정합니다.", Icons.Filled.BarChart) {
                            navController.navigate(UsageRoute)
                        },
                        ToolEntry("진단센터", "서버 연결과 모델 기능을 검사하고 진단 기록을 내보냅니다.", Icons.Filled.HealthAndSafety) {
                            navController.navigate(DiagnosticsRoute)
                        }
                    )
                ),
                onBack = { navController.popBackStack() }
            )
        }

        composable<DocumentRoute> { entry ->
            val route = entry.toRoute<DocumentRoute>()
            val documentViewModel: DocumentViewModel = viewModel(factory = DocumentViewModel.factory(context))
            var sourceAdded by rememberSaveable { mutableStateOf(route.source == 0L) }
            LaunchedEffect(Unit) {
                if (sourceAdded) return@LaunchedEffect
                sourceAdded = true
                val library = ServiceLocator.library(context)
                library.get(route.source)?.let { documentViewModel.importSources(listOf(library.uri(it))) }
            }
            DocumentScreen(
                viewModel = documentViewModel,
                onStarted = { id ->
                    navController.navigate(WorkRoute(id)) { popUpTo<DocumentRoute> { inclusive = true } }
                },
                onOpenLibrary = { navController.navigate(LibraryRoute) },
                onBack = { navController.popBackStack() },
                conversationId = route.conversationId.takeIf { it != 0L },
                initialRequest = route.request
            )
        }

        composable<WorkRoute> { entry ->
            WorkScreen(
                viewModel = viewModel(
                    factory = WorkViewModel.factory(ServiceLocator.work(context), ServiceLocator.library(context), settingsRepository)
                ),
                initialId = entry.toRoute<WorkRoute>().id.takeIf { it != 0L },
                onOpenReview = { id -> navController.navigate(CodeReviewRoute(id)) },
                onOpenLibrary = { navController.navigate(LibraryRoute) },
                onOpenConversation = { id ->
                    selectedId = id
                    navController.popBackStack(ChatRoute, inclusive = false)
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable<LibraryRoute> {
            LibraryScreen(
                viewModel = viewModel(factory = LibraryViewModel.factory(context)),
                onEditAudio = { item -> navController.navigate(AudioRoute(item.id)) },
                onEditVideo = { item -> navController.navigate(VideoRoute(item.id)) },
                onEditImage = { item -> navController.navigate(ImageRoute(item.id)) },
                onRewrite = { item -> navController.navigate(DocumentRoute(request = "이 문서를 다듬어 다시 써 주세요.", source = item.id)) },
                onBack = { navController.popBackStack() }
            )
        }

        composable<GitHubRoute> {
            GitHubScreen(
                viewModel = viewModel(factory = GitHubViewModel.factory(ServiceLocator.github(context))),
                onOpenRepo = { key -> navController.navigate(RepoRoute(key)) },
                onBack = { navController.popBackStack() }
            )
        }

        composable<McpRoute> {
            McpScreen(
                viewModel = viewModel(factory = McpViewModel.factory(ServiceLocator.mcp(context))),
                onOpenLog = { navController.navigate(ToolLogRoute) },
                onUseText = { text -> openWithText(text) },
                onBack = { navController.popBackStack() }
            )
        }

        composable<ToolLogRoute> {
            ToolLogScreen(ServiceLocator.toolLog(context), onBack = { navController.popBackStack() })
        }

        composable<TaskRoute> { entry ->
            TaskScreen(
                viewModel = viewModel(factory = TaskViewModel.factory(context)),
                onStarted = { id -> navController.navigate(WorkRoute(id)) { popUpTo<TaskRoute> { inclusive = true } } },
                onOpenRoles = { navController.navigate(RolesRoute) },
                onBack = { navController.popBackStack() },
                conversationId = entry.toRoute<TaskRoute>().conversationId.takeIf { it != 0L }
            )
        }

        composable<RolesRoute> {
            RolesScreen(ServiceLocator.roles(context), onBack = { navController.popBackStack() })
        }

        composable<ImageRoute> { entry ->
            val route = entry.toRoute<ImageRoute>()
            ImageStudioScreen(
                viewModel = viewModel(factory = ImageStudioViewModel.factory(context)),
                onOpenWork = { id -> navController.navigate(WorkRoute(id)) },
                onOpenLibrary = { navController.navigate(LibraryRoute) },
                onBack = { navController.popBackStack() },
                startWith = route.item.takeIf { it != 0L },
                conversationId = route.conversationId.takeIf { it != 0L }
            )
        }

        composable<VideoRoute> { entry ->
            val route = entry.toRoute<VideoRoute>()
            VideoStudioScreen(
                viewModel = viewModel(factory = VideoStudioViewModel.factory(context)),
                onOpenWork = { id -> navController.navigate(WorkRoute(id)) },
                onOpenLibrary = { navController.navigate(LibraryRoute) },
                onBack = { navController.popBackStack() },
                startWith = route.item.takeIf { it != 0L },
                conversationId = route.conversationId.takeIf { it != 0L }
            )
        }

        composable<AudioRoute> { entry ->
            val route = entry.toRoute<AudioRoute>()
            AudioStudioScreen(
                viewModel = viewModel(factory = AudioStudioViewModel.factory(context)),
                onOpenWork = { id -> navController.navigate(WorkRoute(id)) },
                onOpenLibrary = { navController.navigate(LibraryRoute) },
                onBack = { navController.popBackStack() },
                startWith = route.item.takeIf { it != 0L },
                conversationId = route.conversationId.takeIf { it != 0L }
            )
        }

        composable<RepoRoute> { entry ->
            RepoScreen(
                viewModel = viewModel(factory = RepoViewModel.factory(context, entry.toRoute<RepoRoute>().key)),
                onOpenWork = { id -> navController.navigate(WorkRoute(id)) },
                onOpenConversation = { id ->
                    selectedId = id
                    navController.popBackStack(ChatRoute, inclusive = false)
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable<CodeReviewRoute> { entry ->
            CodeReviewScreen(
                viewModel = viewModel(factory = CodeReviewViewModel.factory(context, entry.toRoute<CodeReviewRoute>().workId)),
                onOpenWork = { id -> navController.navigate(WorkRoute(id)) },
                onBack = { navController.popBackStack() }
            )
        }

        composable<UsageRoute> {
            UsageScreen(
                viewModel = viewModel(factory = UsageViewModel.factory(ServiceLocator.usage(context), settingsRepository)),
                onBack = { navController.popBackStack() }
            )
        }

        composable<DiagnosticsRoute> {
            DiagnosticsScreen(
                viewModel = viewModel(factory = DiagnosticsViewModel.factory(context)),
                onBack = { navController.popBackStack() }
            )
        }

        composable<CompareRoute> {
            CompareScreen(
                viewModel = viewModel(factory = CompareViewModel.factory(aiClient, settingsRepository, chatRepository)),
                onOpenConversation = { id ->
                    selectedId = id
                    navController.popBackStack(ChatRoute, inclusive = false)
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable<SettingsRoute> {
            SettingsScreen(
                viewModel = viewModel(
                    factory = SettingsViewModel.factory(
                        context,
                        settingsRepository,
                        chatRepository,
                        aiClient,
                        ServiceLocator.commands(context)
                    )
                ),
                onBack = { navController.popBackStack() },
                onOpenSchedule = { navController.navigate(ScheduleRoute) },
                onOpenRemoteSessions = { navController.navigate(RemoteSessionsRoute) }
            )
        }

        composable<RemoteSessionsRoute> {
            RemoteSessionsScreen(
                viewModel = viewModel(factory = RemoteSessionsViewModel.factory(settingsRepository, aiClient)),
                onOpenSession = { session ->
                    navController.navigate(RemoteChatRoute(session.sessionId, session.title))
                },
                onOpenNewSession = { navController.navigate(RemoteChatRoute()) },
                onBack = { navController.popBackStack() }
            )
        }

        composable<RemoteChatRoute> { entry ->
            val route = entry.toRoute<RemoteChatRoute>()
            RemoteChatScreen(
                viewModel = viewModel(factory = RemoteChatViewModel.factory(settingsRepository, aiClient)),
                title = route.title,
                loadSessionId = route.sessionId.ifBlank { null },
                onBack = { navController.popBackStack() },
                onOpenSessions = { navController.navigate(RemoteSessionsRoute) }
            )
        }

        composable<BookmarksRoute> {
            BookmarksScreen(
                viewModel = viewModel(factory = BookmarksViewModel.factory(chatRepository)),
                onOpenConversation = { id ->
                    selectedId = id
                    navController.popBackStack(ChatRoute, inclusive = false)
                },
                onBack = { navController.popBackStack() }
            )
        }

        composable<ScheduleRoute> {
            ScheduleScreen(
                viewModel = viewModel(
                    factory = ScheduleViewModel.factory(
                        context,
                        ScheduleRepository.get(context),
                        settingsRepository
                    )
                ),
                onBack = { navController.popBackStack() },
                onOpenConversation = { id ->
                    selectedId = id
                    navController.popBackStack(ChatRoute, inclusive = false)
                }
            )
        }

        composable<SearchRoute> {
            SearchScreen(
                viewModel = viewModel(factory = SearchViewModel.factory(chatRepository)),
                onOpenConversation = { id ->
                    selectedId = id
                    navController.popBackStack()
                },
                onBack = { navController.popBackStack() }
            )
        }
    }
}

/** Owns the ChatViewModel of the currently open thread only. */
private class ConversationViewModelOwner : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
}

/** Shown for the instant before the first conversation row exists. */
@Composable
private fun PreparingScreen() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "대화를 준비하는 중…",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

/** Window width at which the history becomes a permanent pane (Material 3 breakpoint). */
private const val TABLET_MIN_WIDTH_DP = 840

