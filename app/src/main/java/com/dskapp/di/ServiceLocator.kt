package com.dskapp.di

import android.content.Context
import com.dskapp.data.ai.AiClient
import com.dskapp.data.ai.OpenAiCompatibleClient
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
            chatRepository ?: ChatRepository.create(context.applicationContext, drafts(context)).also {
                chatRepository = it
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
                OpenAiCompatibleClient(
                    client = httpClient,
                    configProvider = { settings.providerConfigFor(it) },
                    usageRecorder = settings::recordUsage,
                    modelHealth = object : OpenAiCompatibleClient.ModelHealth {
                        override fun unavailable(model: String) = settings.markModelUnavailable(model)
                        override fun worked(model: String) = settings.markModelWorking(model)
                    },
                    capabilities = settings.capabilities
                ).also { aiClient = it }
            }
        }
}

