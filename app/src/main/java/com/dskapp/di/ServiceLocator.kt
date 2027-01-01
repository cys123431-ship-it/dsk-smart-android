package com.dskapp.di

import android.content.Context
import com.dskapp.BuildConfig
import com.dskapp.data.ai.AiClient
import com.dskapp.data.audio.AudioHandler
import com.dskapp.data.audio.Speaker
import com.dskapp.data.audio.Transcriber
import com.dskapp.data.chat.ConversationOptions
import com.dskapp.data.mcp.McpRepository
import com.dskapp.data.media.ImageHandler
import com.dskapp.data.media.MediaClient
import com.dskapp.data.media.MediaMaker
import com.dskapp.data.search.SearchProtocol
import com.dskapp.data.settings.RoleStore
import com.dskapp.data.tools.AppTools
import com.dskapp.data.tools.ChatTool
import com.dskapp.data.tools.ToolContext
import com.dskapp.data.tools.ToolLog
import com.dskapp.data.tools.ToolPolicy
import com.dskapp.data.tools.ToolPolicyStore
import com.dskapp.data.tools.ToolRunner
import com.dskapp.data.video.VideoHandler
import com.dskapp.data.video.VideoTools
import com.dskapp.data.work.TaskHandler
import com.dskapp.data.ai.OpenAiCompatibleClient
import com.dskapp.data.ai.RoutedAiClient
import com.dskapp.data.chat.ChatDatabase
import com.dskapp.data.chat.ChatRepository
import com.dskapp.data.chat.DraftStore
import com.dskapp.data.commands.CommandRepository
import com.dskapp.data.link.LinkReader
import com.dskapp.data.search.DuckDuckGoSearch
import com.dskapp.data.search.PageExcerpt
import com.dskapp.data.search.SearchProviderType
import com.dskapp.data.search.WebSearchProvider
import com.dskapp.data.search.WebSearchRunner
import com.dskapp.data.settings.SettingsRepository
import com.dskapp.data.document.DocumentHandler
import com.dskapp.data.github.CodeHandler
import com.dskapp.data.github.GitHubRepository
import com.dskapp.data.library.LibraryRepository
import com.dskapp.data.usage.UsageRepository
import com.dskapp.data.work.WorkRunner
import com.dskapp.data.work.WorkService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File
import okhttp3.OkHttpClient

/**
 * Minimal manual DI.
 *
 * One place decides *how* AI calls are made. Today [OpenAiCompatibleClient] talks directly
 * to the OpenAI-compatible endpoint from Settings (River AI by default). Adding a relay
 * server later means implementing [AiClient] and swapping the binding here; no ViewModel or
 * UI code changes.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object ServiceLocator {

    @Volatile
    private var settingsRepository: SettingsRepository? = null

    @Volatile
    private var chatRepository: ChatRepository? = null

    @Volatile
    private var draftStore: DraftStore? = null

    @Volatile
    private var aiClient: AiClient? = null

    @Volatile
    private var commandRepository: CommandRepository? = null

    @Volatile
    private var modelRefresher: com.dskapp.data.ai.ModelRefresher? = null

    /** Re-reads the provider's model list when the saved one is old. */
    fun modelRefresher(context: Context): com.dskapp.data.ai.ModelRefresher =
        modelRefresher ?: synchronized(this) {
            modelRefresher ?: com.dskapp.data.ai.ModelRefresher(settings(context), aiClient(context))
                .also { modelRefresher = it }
        }

    /** One connection pool for the AI server and web links alike. */
    private val httpClient: OkHttpClient by lazy { OpenAiCompatibleClient.defaultHttpClient() }

    private val linkReader: LinkReader by lazy { LinkReader(httpClient) }

    fun links(): LinkReader = linkReader

    private val duckDuckGo: WebSearchProvider by lazy { DuckDuckGoSearch(httpClient) }

    /**
     * Web search with the engine chosen in Settings. A new engine (Brave, Tavily) is one
     * more branch here plus its [SearchProviderType] entry.
     */
    fun webSearch(context: Context): WebSearchRunner {
        val settings = settings(context)
        return WebSearchRunner(
            provider = {
                when (settings.state.value.searchProvider) {
                    SearchProviderType.DUCKDUCKGO -> duckDuckGo
                }
            },
            pageReader = { url ->
                linkReader.read(url).map { PageExcerpt(it.url, it.title, it.text) }
            }
        )
    }

    fun commands(context: Context): CommandRepository =
        commandRepository ?: synchronized(this) {
            commandRepository ?: CommandRepository(context.applicationContext).also {
                commandRepository = it
            }
        }

    fun settings(context: Context): SettingsRepository =
        settingsRepository ?: synchronized(this) {
            settingsRepository ?: SettingsRepository(context.applicationContext).also {
                settingsRepository = it
            }
        }

    fun chats(context: Context): ChatRepository =
        chatRepository ?: synchronized(this) {
            chatRepository ?: ChatRepository(database(context).chatDao(), drafts(context)).also {
                chatRepository = it
            }
        }

    @Volatile
    private var database: ChatDatabase? = null

    private fun database(context: Context): ChatDatabase =
        database ?: synchronized(this) {
            database ?: ChatRepository.openDatabase(context.applicationContext).also { database = it }
        }

    /** For work that must outlive a screen. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var libraryRepository: LibraryRepository? = null

    fun library(context: Context): LibraryRepository =
        libraryRepository ?: synchronized(this) {
            libraryRepository ?: LibraryRepository(context.applicationContext, database(context).libraryDao()).also {
                libraryRepository = it
            }
        }

    @Volatile
    private var gitHubRepository: GitHubRepository? = null

    fun github(context: Context): GitHubRepository =
        gitHubRepository ?: synchronized(this) {
            gitHubRepository ?: GitHubRepository(context.applicationContext, httpClient, aiClient(context), settings(context))
                .also { gitHubRepository = it }
        }

    @Volatile
    private var mcpRepository: McpRepository? = null

    fun mcp(context: Context): McpRepository =
        mcpRepository ?: synchronized(this) {
            mcpRepository ?: McpRepository(context.applicationContext, httpClient, BuildConfig.VERSION_NAME).also { mcpRepository = it }
        }

    @Volatile
    private var toolLog: ToolLog? = null

    fun toolLog(context: Context): ToolLog =
        toolLog ?: synchronized(this) {
            toolLog ?: ToolLog(File(context.applicationContext.filesDir, "tool_log.json")).also { toolLog = it }
        }

    @Volatile
    private var roleStore: RoleStore? = null

    fun roles(context: Context): RoleStore =
        roleStore ?: synchronized(this) {
            roleStore ?: RoleStore(context.applicationContext).also { roleStore = it }
        }

    @Volatile
    private var mediaMaker: MediaMaker? = null

    fun media(context: Context): MediaMaker =
        mediaMaker ?: synchronized(this) {
            mediaMaker ?: run {
                val settings = settings(context)
                MediaMaker(MediaClient(httpClient) { settings.providerConfigFor(it) }, aiClient(context), settings, usage(context), library(context))
                    .also { mediaMaker = it }
            }
        }

    @Volatile
    private var speakerInstance: Speaker? = null

    fun speaker(context: Context): Speaker =
        speakerInstance ?: synchronized(this) {
            speakerInstance ?: Speaker(context.applicationContext, media(context)).also { speakerInstance = it }
        }

    fun appTools(context: Context): AppTools {
        val app = context.applicationContext
        return AppTools(app, ToolPolicyStore(app), library(app), github(app), media(app), speaker(app)) { work(app) }
    }

    /** The MCP servers chosen for a conversation; null means the ones switched on everywhere. */
    private suspend fun mcpServersOf(context: Context, conversationId: Long?): List<String>? =
        conversationId?.let { chats(context).conversation(it) }?.let { ConversationOptions.decode(it.options).mcpServers }

    /** For work that runs while nobody can answer a question: only tools that need none. */
    suspend fun unattendedTools(context: Context, own: List<ChatTool>, mcpServers: List<String>?): ToolRunner =
        ToolRunner(
            (own + mcp(context).tools(mcpServers)).filter { it.spec.policy == ToolPolicy.ALLOW },
            approve = { _, _ -> false },
            log = toolLog(context)::add
        )

    @Volatile
    private var workRunner: WorkRunner? = null

    /** The queue of long jobs. */
    fun work(context: Context): WorkRunner =
        workRunner ?: synchronized(this) {
            workRunner ?: run {
                val app = context.applicationContext
                WorkRunner(
                    dao = database(app).workDao(),
                    ai = aiClient(app),
                    settings = { settings(app) },
                    handlers = listOf(
                        DocumentHandler(app, library(app), chats(app), settings(app)) { job, scene ->
                            val maker = media(app)
                            val model = maker.require(com.dskapp.data.ai.Capability.IMAGE_GEN)
                            maker.draw(com.dskapp.data.media.ImageRequest(model, scene), job.item.conversationId, "문서 그림").first()
                        },
                        CodeHandler(github(app), settings(app)),
                        ImageHandler(media(app), library(app), chats(app)),
                        AudioHandler(app, library(app), chats(app), media(app), speaker(app), Transcriber(media(app))),
                        VideoHandler(app, library(app), chats(app), media(app), speaker(app), Transcriber(media(app)), VideoTools(app)),
                        TaskHandler(
                            chats = chats(app),
                            tools = { job ->
                                val spec = TaskHandler.decode(job.payload.spec)
                                val target = ToolContext(job.item.conversationId, spec.model)
                                unattendedTools(app, appTools(app).tools(target, forJob = true), mcpServersOf(app, job.item.conversationId))
                            },
                            search = { queries, last -> SearchProtocol.resultsMessage(webSearch(app).run(queries), last) }
                        )
                    ),
                    keepAlive = { WorkService.start(app) },
                    onFinished = { WorkService.notifyFinished(app, it) }
                ).also { workRunner = it }
            }
        }

    @Volatile
    private var usageRepository: UsageRepository? = null

    /** Every request with its time and cost, and the monthly budget. */
    fun usage(context: Context): UsageRepository =
        usageRepository ?: synchronized(this) {
            usageRepository ?: UsageRepository(database(context).usageDao(), settings(context)).also {
                usageRepository = it
            }
        }

    /** Unsent text and answers in progress, so neither is lost when Android kills the app. */
    fun drafts(context: Context): DraftStore =
        draftStore ?: synchronized(this) {
            draftStore ?: DraftStore(File(context.applicationContext.filesDir, "drafts")).also {
                draftStore = it
            }
        }

    /**
     * Each request resolves its server through [SettingsRepository.providerConfigFor],
     * so changes to server settings and per-thread model choices apply immediately.
     */
    fun aiClient(context: Context): AiClient =
        aiClient ?: synchronized(this) {
            aiClient ?: run {
                val settings = settings(context)
                val direct = OpenAiCompatibleClient(
                    client = httpClient,
                    configProvider = { settings.providerConfigFor(it) },
                    usageRecorder = settings::recordUsage,
                    modelHealth = object : OpenAiCompatibleClient.ModelHealth {
                        override fun unavailable(model: String) = settings.markModelUnavailable(model)
                        override fun worked(model: String) = settings.markModelWorking(model)
                    },
                    capabilities = settings.capabilities
                )
                RoutedAiClient(direct, usage(context)).also { aiClient = it }
            }
        }
}

