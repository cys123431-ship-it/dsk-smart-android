package com.dskapp.ui.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.dskapp.data.ai.AiClient
import com.dskapp.data.ai.AiMessage
import com.dskapp.data.ai.AiResult
import com.dskapp.data.ai.AiRole
import com.dskapp.data.ai.ApiType
import com.dskapp.data.ai.ModelRefresher
import com.dskapp.data.ai.OpenAiCompatibleClient
import com.dskapp.data.ai.ProviderConfig
import com.dskapp.data.ai.userMessage
import com.dskapp.data.backup.BackupCommand
import com.dskapp.data.backup.BackupResult
import com.dskapp.data.backup.BackupService
import com.dskapp.data.chat.ChatRepository
import com.dskapp.data.commands.CommandRepository
import com.dskapp.data.commands.PromptCommand
import com.dskapp.data.log.ErrorLog
import com.dskapp.data.remote.AcpClient
import com.dskapp.data.remote.AcpJson
import com.dskapp.data.remote.KnownPc
import com.dskapp.data.remote.NetworkRoute
import com.dskapp.data.remote.PairingCode
import com.dskapp.data.remote.PcDiscovery
import com.dskapp.agent.AgentLevel
import com.dskapp.ui.lock.AppLock
import com.dskapp.data.settings.ServerPresets
import com.dskapp.data.settings.ServerState
import com.dskapp.data.settings.SettingsRepository
import com.dskapp.di.ServiceLocator
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUiState(
    val serverId: String = ServerPresets.MAIN_ID,
    val baseUrl: String = OpenAiCompatibleClient.DEFAULT_BASE_URL,
    val apiKey: String = "",
    val model: String = OpenAiCompatibleClient.DEFAULT_MODEL,
    val apiType: ApiType = ApiType.AUTO,
    val hasStoredKey: Boolean = false,
    val servers: List<ServerState> = emptyList(),
    val availableModels: List<String> = OpenAiCompatibleClient.SUGGESTED_MODELS,
    /** Listed by the server but failed to answer recently; the picker marks these. */
    val unavailableModels: Set<String> = emptySet(),
    val isLoadingModels: Boolean = false,
    val isTesting: Boolean = false,
    val message: String? = null,
    val isSaved: Boolean = false,
    val customInstructions: String = "",
    val themeMode: SettingsRepository.ThemeMode = SettingsRepository.ThemeMode.SYSTEM,
    val fontScale: Float = 1f,
    val priceInput: String = "",
    val priceOutput: String = "",
    val usage: SettingsRepository.MonthlyUsage? = null,
    val estimatedCostUsd: Double? = null,
    val isBackupRunning: Boolean = false,
    val autoReadLinks: Boolean = true,
    val readAnswers: Boolean = false,
    val webSearch: Boolean = true,
    val searchEngine: String = "",
    val appLock: Boolean = false,
    val agentLevel: AgentLevel = AgentLevel.CONTROL,
    val agentMaxSteps: Int = 25,
    val agentScreenshots: Boolean = false,
    val agentAllowedText: String = "",
    val agentBlockedText: String = "",
    val errorCount: Int = 0,
    val lastErrorTime: String? = null,
    // PC goose remote
    val remoteUrl: String = "",
    val remoteSecret: String = "",
    val remoteCwd: String = "",
    val remoteMode: String = "approve",
    val hasRemoteSecret: Boolean = false,
    val isRemoteTesting: Boolean = false,
    /** True while the user is typing in the remote fields; the state collector leaves them alone. */
    val isRemoteEditing: Boolean = false,
    val remoteStatus: String? = null,
    /** True while the phone is scanning the LAN for a PC running the DSK server. */
    val isDiscovering: Boolean = false,
    /** Addresses where the DSK port answered; the user picks one or it is auto-used. */
    val discoveredPcs: List<String> = emptyList(),
    /** Remembers PCs that connected before, newest first. */
    val knownPcs: List<KnownPc> = emptyList(),
    /** How this phone can reach the PC right now (Wi-Fi address, Tailscale, subnet). */
    val networkSummary: String = "",
    /** True while the QR scanner camera is open; it is shut as soon as a code is read. */
    val isScanningQr: Boolean = false,
    /** A backup just read that also holds settings, waiting for the user's yes or no. */
    val offeredSettings: BackupResult? = null,
    /** Shown when the camera cannot start; the section then explains the manual way. */
    val qrMessage: String? = null
)

/**
 * Settings for the OpenAI-compatible endpoint plus the personalisation, usage and backup
 * controls on the same screen. All three connection inputs are required, and the base URL is
 * pre-filled with River AI so the common path needs no typing beyond the key.
 */
class SettingsViewModel(
    private val appContext: Context,
    private val repository: SettingsRepository,
    private val chatRepository: ChatRepository,
    private val aiClient: AiClient,
    private val commandRepository: CommandRepository
) : ViewModel() {

    /** Saved one-tap commands, edited in the "나만의 명령어" section. */
    val commands: StateFlow<List<PromptCommand>> = commandRepository.commands

    private var modelRequestJob: Job? = null
    private var connectionTestJob: Job? = null

    private val _uiState = MutableStateFlow(
        SettingsUiState(
            baseUrl = repository.state.value.baseUrl,
            model = repository.state.value.model,
            apiType = repository.state.value.apiType,
            hasStoredKey = repository.state.value.hasApiKey,
            servers = repository.state.value.servers,
            availableModels = repository.state.value.knownModels,
            customInstructions = repository.state.value.customInstructions,
            themeMode = repository.state.value.themeMode,
            fontScale = repository.state.value.fontScale,
            priceInput = formatPrice(repository.state.value.priceInputPerMillion),
            priceOutput = formatPrice(repository.state.value.priceOutputPerMillion),
            usage = repository.usage.value,
            remoteUrl = repository.state.value.remoteUrl,
            remoteCwd = repository.state.value.remoteCwd,
            remoteMode = repository.state.value.remoteMode,
            hasRemoteSecret = repository.state.value.hasRemoteSecret,
            knownPcs = repository.knownPcs()
        )
    )
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        refreshErrorLog()
        verifyStoredKey()
        refreshNetwork()
        refreshModelsQuietly()
        // Usage and stored settings change from other screens (chat writes tokens, the theme
        // can be toggled elsewhere); recombine so cost and appearance stay in sync without
        // the screen re-reading the repository on every recomposition.
        viewModelScope.launch {
            combine(repository.state, repository.usage) { settings, usage -> settings to usage }
                .collect { (settings, usage) ->
                    _uiState.update { current ->
                        current.copy(
                            servers = settings.servers,
                            availableModels = settings.knownModels,
                            hasStoredKey = if (current.serverId == ServerPresets.MAIN_ID) {
                                settings.hasApiKey
                            } else {
                                settings.servers.any { it.id == current.serverId && it.hasKey }
                            },
                            unavailableModels = settings.unavailableModels,
                            themeMode = settings.themeMode,
                            fontScale = settings.fontScale,
                            autoReadLinks = settings.autoReadLinks,
                            readAnswers = settings.readAnswers,
                            webSearch = settings.webSearch,
                            searchEngine = settings.searchProvider.label,
                            appLock = settings.appLock,
                            agentLevel = settings.agentLevel,
                            agentMaxSteps = settings.agentMaxSteps,
                            agentScreenshots = settings.agentScreenshots,
                            agentAllowedText = settings.agentAllowed.sorted().joinToString("\n"),
                            agentBlockedText = settings.agentBlocked.sorted().joinToString("\n"),
                            remoteUrl = if (current.isRemoteEditing) current.remoteUrl else settings.remoteUrl,
                            remoteCwd = if (current.isRemoteEditing) current.remoteCwd else settings.remoteCwd,
                            remoteMode = settings.remoteMode,
                            hasRemoteSecret = settings.hasRemoteSecret,
                            usage = usage,
                            estimatedCostUsd = settings.costUsd(
                                usage.promptTokens,
                                usage.completionTokens
                            )
                        )
                    }
                }
        }
    }

    /**
     * The prefs file only says a key blob exists. If the Keystore key was invalidated (device
     * restore, lock-screen change on some ROMs) the blob can no longer be decrypted, and every
     * request would fail with 401 while the screen still claimed "저장된 키 사용 중".
     * Decrypt once on entry and tell the user clearly when it is gone.
     */
    private fun verifyStoredKey() {
        if (!repository.state.value.hasApiKey) return
        val key = repository.serverConfig(ServerPresets.MAIN_ID).apiKey
        if (key.isNotEmpty()) return
        _uiState.update {
            if (it.serverId != ServerPresets.MAIN_ID) {
                it
            } else {
                it.copy(
                    hasStoredKey = false,
                    message = "저장된 API 키를 읽을 수 없습니다(기기 보안 키가 바뀜). API 키를 다시 입력해 주세요."
                )
            }
        }
        ErrorLog.record("settings", "stored API key could not be decrypted; asked the user to re-enter it")
    }

    fun selectServer(id: String) {
        val preset = ServerPresets.preset(id) ?: return
        val settings = repository.state.value
        val server = settings.servers.firstOrNull { it.id == id }
        val isMain = id == ServerPresets.MAIN_ID

        cancelConnectionRequests()
        _uiState.update {
            it.copy(
                serverId = id,
                baseUrl = if (isMain) settings.baseUrl else server?.baseUrl ?: preset.baseUrl,
                apiKey = "",
                apiType = if (isMain) settings.apiType else server?.apiType ?: preset.apiType,
                hasStoredKey = if (isMain) settings.hasApiKey else server?.hasKey == true,
                servers = settings.servers,
                availableModels = settings.knownModels,
                isLoadingModels = false,
                isTesting = false,
                isSaved = false,
                message = null
            )
        }
        refreshModelsQuietly()
    }

    fun onBaseUrlChange(value: String) {
        cancelConnectionRequests()
        _uiState.update {
            it.copy(
                baseUrl = value,
                isLoadingModels = false,
                isTesting = false,
                isSaved = false,
                message = null
            )
        }
    }

    fun onApiKeyChange(value: String) {
        cancelConnectionRequests()
        _uiState.update {
            it.copy(
                apiKey = value,
                isLoadingModels = false,
                isTesting = false,
                isSaved = false,
                message = null
            )
        }
    }

    fun onApiTypeChange(type: ApiType) {
        cancelConnectionRequests()
        _uiState.update {
            it.copy(
                apiType = type,
                isLoadingModels = false,
                isTesting = false,
                isSaved = false,
                message = null
            )
        }
    }

    fun onModelChange(value: String) {
        connectionTestJob?.cancel()
        connectionTestJob = null
        _uiState.update {
            it.copy(
                model = value,
                isTesting = false,
                isSaved = false,
                message = null
            )
        }
    }

    private fun cancelConnectionRequests() {
        modelRequestJob?.cancel()
        modelRequestJob = null
        connectionTestJob?.cancel()
        connectionTestJob = null
    }

    private fun storedBaseUrlFor(serverId: String): String {
        val settings = repository.state.value
        return if (serverId == ServerPresets.MAIN_ID) {
            settings.baseUrl
        } else {
            settings.servers.firstOrNull { it.id == serverId }?.baseUrl
                ?: ServerPresets.preset(serverId)?.baseUrl.orEmpty()
        }
    }

    /** Reuse only this provider's key, and only when the host still matches. */
    private fun storedKeyFor(serverId: String, baseUrl: String): String? =
        if (sameServer(baseUrl, storedBaseUrlFor(serverId))) {
            repository.serverConfig(serverId).apiKey.takeIf { it.isNotBlank() }
        } else {
            null
        }

    /** Applies or drops the settings found in the backup that was just read. */
    fun answerSettingsOffer(apply: Boolean) {
        val offer = _uiState.value.offeredSettings ?: return
        _uiState.update { it.copy(offeredSettings = null) }
        if (!apply) return
        repository.importSettings(offer.settings)
        val known = commandRepository.commands.value.map { it.label to it.prompt }.toSet()
        offer.commands.filterNot { (it.label to it.prompt) in known }.forEach { commandRepository.add(it.label, it.prompt) }
        val settings = repository.state.value
        selectServer(_uiState.value.serverId)
        _uiState.update {
            it.copy(
                model = settings.model,
                customInstructions = settings.customInstructions,
                message = "설정을 적용했습니다. 키는 백업에 없으니 서버마다 다시 입력해 주세요."
            )
        }
    }

    private fun needsKey(serverId: String): Boolean = ServerPresets.preset(serverId)?.needsKey ?: true

    private fun modelForServer(serverId: String, modelKey: String): String {
        val (selectedServerId, model) = ServerPresets.split(modelKey)
        return if (selectedServerId == serverId) model else ""
    }

    private fun modelsForServer(serverId: String): List<String> {
        val settings = repository.state.value
        val server = settings.servers.firstOrNull { it.id == serverId }
        if (server != null) return server.models
        if (serverId != ServerPresets.MAIN_ID) return emptyList()

        // Support legacy settings that do not yet expose server states.
        return settings.knownModels.mapNotNull { modelKey ->
            val (id, model) = ServerPresets.split(modelKey)
            model.takeIf { id == ServerPresets.MAIN_ID && it.isNotBlank() }
        }
    }

    private fun redactApiKey(text: String, apiKey: String): String =
        if (apiKey.isBlank()) text else text.replace(apiKey, "[API 키 숨김]")

    private fun sameServer(a: String, b: String): Boolean {
        val hostA = hostOf(a) ?: return false
        return hostA == hostOf(b)
    }

    private fun hostOf(url: String): String? =
        runCatching { java.net.URI(url.trim()).host?.lowercase() }.getOrNull()

    fun consumeMessage() {
        _uiState.update { it.copy(message = null) }
    }

    fun save() {
        val state = _uiState.value
        val baseUrl = state.baseUrl.trim()
        val model = state.model.trim()
        val apiKey = state.apiKey.trim()

        when {
            baseUrl.isBlank() -> {
                _uiState.update { it.copy(message = "서버 주소를 입력해 주세요.") }
                return
            }
            model.isBlank() -> {
                _uiState.update { it.copy(message = "모델 이름을 입력해 주세요.") }
                return
            }
            apiKey.isBlank() && !state.hasStoredKey && needsKey(state.serverId) -> {
                _uiState.update { it.copy(message = "API 키를 입력해 주세요.") }
                return
            }
        }

        // An empty field preserves only the edited provider's key for the same host.
        val effectiveKey = apiKey.ifBlank { storedKeyFor(state.serverId, baseUrl).orEmpty() }
        if (effectiveKey.isBlank() && needsKey(state.serverId)) {
            _uiState.update { it.copy(message = NEW_SERVER_NEEDS_KEY) }
            return
        }

        val serverChanged = !sameServer(baseUrl, storedBaseUrlFor(state.serverId))
        cancelConnectionRequests()
        repository.saveServer(state.serverId, baseUrl, effectiveKey, state.apiType)
        repository.saveModel(model)
        if (serverChanged) {
            // Never store another provider's qualified selection in this server's cache.
            val localModel = modelForServer(state.serverId, model)
            repository.saveServerModels(
                serverId = state.serverId,
                models = if (localModel.isBlank()) emptyList() else listOf(localModel),
                fetchedFrom = null
            )
        }

        _uiState.update {
            it.copy(
                baseUrl = storedBaseUrlFor(state.serverId),
                model = model,
                apiKey = "",
                hasStoredKey = effectiveKey.isNotBlank(),
                servers = repository.state.value.servers,
                isLoadingModels = false,
                isTesting = false,
                isSaved = true,
                availableModels = repository.state.value.knownModels,
                message = if (serverChanged) {
                    "저장했습니다. 다른 서버로 바꿨으니 모델 목록을 눌러 새 서버의 모델을 불러오세요."
                } else {
                    "저장했습니다."
                }
            )
        }
    }

    /**
     * Opening Settings re-reads the server's list when the saved one is a few minutes old,
     * so a model the provider dropped or added shows up without pressing a button.
     */
    private fun refreshModelsQuietly() {
        val state = _uiState.value
        if (state.isLoadingModels) return
        if (!repository.serverModelsStale(state.serverId, ModelRefresher.ON_PICKER_MAX_AGE_MS)) return

        val baseUrl = state.baseUrl.trim()
        if (baseUrl.isBlank()) return
        val effectiveKey = state.apiKey.trim().ifBlank {
            storedKeyFor(state.serverId, baseUrl).orEmpty()
        }
        if (effectiveKey.isBlank() && needsKey(state.serverId)) return

        val cfg = ProviderConfig(
            baseUrl = baseUrl,
            apiKey = effectiveKey,
            model = "",
            apiType = state.apiType,
            needsKey = needsKey(state.serverId)
        )

        modelRequestJob?.cancel()
        modelRequestJob = viewModelScope.launch {
            val result = aiClient.listModelsFor(cfg)
            currentCoroutineContext().ensureActive()
            result.onSuccess { listing ->
                val current = _uiState.value
                val currentModel = modelForServer(state.serverId, current.model.trim())
                val models = if (state.serverId == ServerPresets.MAIN_ID) {
                    ModelRefresher.keep(listing, currentModel)
                } else {
                    listing.chat
                }

                if (models.isNotEmpty()) {
                    repository.saveServerModels(
                        serverId = state.serverId,
                        models = models,
                        fetchedFrom = baseUrl
                    )
                    launch { ServiceLocator.modelRefresher(appContext).saveInfo(state.serverId, listing) }
                }

                val missing = currentModel.isNotBlank() &&
                    listing.all.isNotEmpty() &&
                    currentModel !in listing.all
                val missingMessage = if (missing) {
                    "지금 모델 '${ServerPresets.display(current.model.trim())}'은(는) 목록에 없습니다 - " +
                        "다른 모델을 골라 저장해 주세요."
                } else {
                    null
                }

                _uiState.update {
                    it.copy(
                        servers = repository.state.value.servers,
                        availableModels = repository.state.value.knownModels,
                        message = missingMessage?.let { message ->
                            redactApiKey(message, effectiveKey)
                        } ?: it.message
                    )
                }
            }
        }
    }

    /** Calls GET /models so the user can pick a model without leaving the app. */
    fun loadModels() {
        val state = _uiState.value
        if (state.isLoadingModels) return

        val baseUrl = state.baseUrl.trim()
        if (baseUrl.isBlank()) {
            _uiState.update { it.copy(message = "서버 주소를 입력해 주세요.") }
            return
        }

        val effectiveKey = state.apiKey.trim().ifBlank {
            storedKeyFor(state.serverId, baseUrl).orEmpty()
        }
        if (effectiveKey.isBlank() && needsKey(state.serverId)) {
            _uiState.update {
                it.copy(
                    message = if (state.hasStoredKey) {
                        NEW_SERVER_NEEDS_KEY
                    } else {
                        "API 키를 입력해 주세요."
                    }
                )
            }
            return
        }

        val cfg = ProviderConfig(
            baseUrl = baseUrl,
            apiKey = effectiveKey,
            model = "",
            apiType = state.apiType,
            needsKey = needsKey(state.serverId)
        )

        modelRequestJob?.cancel()
        _uiState.update { it.copy(isLoadingModels = true, message = null) }
        modelRequestJob = viewModelScope.launch {
            val result = aiClient.listModelsFor(cfg)
            currentCoroutineContext().ensureActive()
            result.fold(
                onSuccess = { listing ->
                    val current = _uiState.value
                    val currentModel = modelForServer(state.serverId, current.model.trim())

                    // Keep only this server's unqualified model IDs in its cache.
                    val models = if (state.serverId == ServerPresets.MAIN_ID) {
                        ModelRefresher.keep(listing, currentModel)
                    } else {
                        listing.chat
                    }
                    if (models.isNotEmpty()) {
                        repository.saveServerModels(
                            serverId = state.serverId,
                            models = models,
                            fetchedFrom = baseUrl
                        )
                        launch { ServiceLocator.modelRefresher(appContext).saveInfo(state.serverId, listing) }
                    }

                    val hidden = listing.all.size - models.size
                    val counted = "채팅용 모델 ${models.size}개를 불러왔습니다" +
                        (if (hidden > 0) " (임베딩·OCR 등 채팅용이 아닌 $hidden 개는 숨김)" else "")
                    val message = when {
                        listing.all.isEmpty() -> "서버가 모델 목록을 제공하지 않습니다."
                        currentModel.isNotEmpty() && currentModel !in listing.all ->
                            "$counted. 지금 모델 '${ServerPresets.display(current.model.trim())}'은(는) 목록에 없습니다 - " +
                                "다른 모델을 골라 저장해 주세요."
                        else -> "$counted."
                    }

                    // A server whose key is not saved yet is left out of the combined list;
                    // show what was just loaded so a model can be picked before "저장".
                    val combined = repository.state.value.knownModels.let { known ->
                        if (state.serverId == ServerPresets.MAIN_ID) known
                        else (known + models.map { ServerPresets.qualify(state.serverId, it) }).distinct()
                    }
                    _uiState.update {
                        it.copy(
                            isLoadingModels = false,
                            servers = repository.state.value.servers,
                            availableModels = combined,
                            message = redactApiKey(message, effectiveKey)
                        )
                    }
                },
                onFailure = { error ->
                    val message = error.message ?: "모델 목록을 불러오지 못했습니다."
                    _uiState.update {
                        it.copy(
                            isLoadingModels = false,
                            message = redactApiKey(message, effectiveKey)
                        )
                    }
                }
            )
        }
    }

    /**
     * Verifies URL + key + model together with one short call.
     *
     * Two details keep this in step with normal chat, which is why the old version could
     * fail while chat worked: (1) the token budget must leave room for a reasoning model's
     * hidden thinking, and (2) the *screen's* values are tested even before "저장", falling
     * back to the stored key when the field is left blank, otherwise the test used the
     * previous endpoint while the user was editing a new one.
     */
    fun testConnection() {
        val state = _uiState.value
        if (state.isTesting) return

        val baseUrl = state.baseUrl.trim()
        if (baseUrl.isBlank()) {
            _uiState.update { it.copy(message = "서버 주소와 모델을 먼저 입력해 주세요.") }
            return
        }

        val (selectedServerId, selectedModel) = ServerPresets.split(state.model.trim())
        val testModel = if (selectedServerId == state.serverId) {
            selectedModel
        } else {
            modelsForServer(state.serverId).firstOrNull()?.trim().orEmpty()
        }
        if (testModel.isBlank()) {
            _uiState.update { it.copy(message = "먼저 '모델 목록'을 눌러 주세요.") }
            return
        }

        // A test must never borrow the selected model's key from another provider.
        val effectiveKey = state.apiKey.trim().ifBlank {
            storedKeyFor(state.serverId, baseUrl).orEmpty()
        }
        if (effectiveKey.isBlank() && needsKey(state.serverId)) {
            _uiState.update { it.copy(message = NEW_SERVER_NEEDS_KEY) }
            return
        }

        val cfg = ProviderConfig(
            baseUrl = baseUrl,
            apiKey = effectiveKey,
            model = testModel,
            apiType = state.apiType,
            modelKey = ServerPresets.qualify(state.serverId, testModel),
            needsKey = needsKey(state.serverId)
        )

        connectionTestJob?.cancel()
        _uiState.update { it.copy(isTesting = true, message = "연결 테스트 중…") }
        connectionTestJob = viewModelScope.launch {
            val testClient = OpenAiCompatibleClient(
                client = aiClient.testHttpClient(),
                configProvider = { _ -> cfg }
            )

            val startedAt = System.currentTimeMillis()
            val result = testClient.complete(
                systemPrompt = "당신은 연결 테스트 도우미입니다. 인사 없이 짧게 답하세요.",
                messages = listOf(
                    AiMessage(role = AiRole.USER, text = "연결 확인. '연결 성공'이라고만 답하세요.")
                ),
                // Leave enough room for reasoning models' hidden thinking.
                maxTokens = 512
            )
            currentCoroutineContext().ensureActive()
            val elapsed = System.currentTimeMillis() - startedAt

            val message = when (result) {
                is AiResult.Success -> {
                    val usage = result.usage
                    buildString {
                        append("연결 성공 (").append(elapsed).append("ms)")
                        append(" · 모델 ").append(ServerPresets.display(cfg.modelKey))
                        if (usage != null) {
                            append(" · 토큰 ").append(usage.promptTokens).append('+')
                                .append(usage.completionTokens)
                        }
                        val preview = redactApiKey(result.text, effectiveKey)
                            .replace('\n', ' ')
                            .trim()
                            .take(40)
                        if (preview.isNotEmpty()) append(" · \"").append(preview).append('"')
                    }
                }
                is AiResult.Failure -> {
                    // Do not log server error bodies, which may echo credentials.
                    ErrorLog.record("test", "connection test failed")
                    "연결 실패: " + result.error.userMessage
                }
            }

            _uiState.update {
                it.copy(
                    isTesting = false,
                    message = redactApiKey(message, effectiveKey)
                )
            }
        }
    }

    fun onCustomInstructionsChange(value: String) {
        _uiState.update { it.copy(customInstructions = value) }
    }

    fun saveCustomInstructions() {
        repository.saveCustomInstructions(_uiState.value.customInstructions)
        _uiState.update { it.copy(message = "지시문을 저장했습니다.") }
    }

    fun setThemeMode(mode: SettingsRepository.ThemeMode) {
        // Persist immediately: the theme applies app-wide, so a deferred save would flash.
        repository.saveThemeMode(mode)
        _uiState.update { it.copy(themeMode = mode) }
    }

    fun onFontScaleChange(scale: Float) {
        // Drag preview only; persisting on every frame would rewrite prefs constantly.
        _uiState.update { it.copy(fontScale = scale) }
    }

    fun saveFontScale() {
        repository.saveFontScale(_uiState.value.fontScale)
    }

    fun onPriceInputChange(value: String) {
        _uiState.update { it.copy(priceInput = value) }
    }

    fun onPriceOutputChange(value: String) {
        _uiState.update { it.copy(priceOutput = value) }
    }

    fun savePrices() {
        val state = _uiState.value
        val input = state.priceInput.trim()
        val output = state.priceOutput.trim()
        val inputPrice = parsePrice(input)
        val outputPrice = parsePrice(output)
        // Blank clears a price; anything else must be a non-negative number.
        if ((input.isNotEmpty() && inputPrice == null) || (output.isNotEmpty() && outputPrice == null)) {
            _uiState.update { it.copy(message = "단가는 0 이상의 숫자로 입력해 주세요.") }
            return
        }
        repository.savePrices(inputPrice, outputPrice)
        _uiState.update { it.copy(message = "단가를 저장했습니다.") }
    }

    fun addCommand(label: String, prompt: String) = commandRepository.add(label, prompt)
    fun updateCommand(command: PromptCommand) = commandRepository.update(command)
    fun deleteCommand(id: String) = commandRepository.delete(id)
    fun moveCommand(id: String, up: Boolean) = commandRepository.move(id, up)
    fun resetCommands() = commandRepository.resetDefaults()

    fun setAutoReadLinks(enabled: Boolean) = repository.saveAutoReadLinks(enabled)

    fun setReadAnswers(enabled: Boolean) = repository.saveReadAnswers(enabled)

    fun setWebSearch(enabled: Boolean) = repository.saveWebSearch(enabled)

    fun setAgentLevel(level: AgentLevel) = repository.saveAgentLevel(level)
    fun setAgentMaxSteps(steps: Int) = repository.saveAgentMaxSteps(steps)
    fun setAgentScreenshots(enabled: Boolean) = repository.saveAgentScreenshots(enabled)

    fun saveAgentAllowed(text: String) {
        val packages = text.split('\n', ',', ' ').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        repository.saveAgentAllowed(packages)
        _uiState.update { it.copy(message = "허용 목록을 저장했습니다 (${packages.size}개).") }
    }

    /** Extra packages the agent must never touch (on top of the built-in finance keywords). */
    fun saveAgentBlocked(text: String) {
        val packages = text.split('\n', ',', ' ').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        repository.saveAgentBlocked(packages)
        _uiState.update { it.copy(message = "차단 목록을 저장했습니다 (${packages.size}개).") }
    }

    // ---- PC goose remote (ACP over WebSocket) --------------------------------------

    fun onRemoteUrlChange(value: String) {
        _uiState.update { it.copy(remoteUrl = value, isRemoteEditing = true, remoteStatus = null) }
    }

    fun onRemoteSecretChange(value: String) {
        _uiState.update { it.copy(remoteSecret = value, isRemoteEditing = true, remoteStatus = null) }
    }

    fun onRemoteCwdChange(value: String) {
        _uiState.update { it.copy(remoteCwd = value, isRemoteEditing = true, remoteStatus = null) }
    }

    /** Persisted at once: the per-chat remote toggle reads it before a chat starts. */
    fun onRemoteModeChange(mode: String) {
        repository.saveRemoteMode(mode)
        _uiState.update { it.copy(remoteMode = mode, isRemoteEditing = false) }
    }

    /** Empties the field and tells the user to re-enter the key (blank on save keeps it). */
    fun saveRemoteSettings() {
        val state = _uiState.value
        val url = AcpJson.normalizeServerUrl(state.remoteUrl)
        if (url.isBlank()) {
            _uiState.update { it.copy(remoteStatus = "PC 주소를 입력해 주세요 (예: ws://100.64.0.5:3284/acp).") }
            return
        }
        val typed = state.remoteSecret.trim()
        val effectiveSecret = typed.ifBlank { repository.remoteSecret() }
        if (effectiveSecret.isBlank()) {
            _uiState.update { it.copy(remoteStatus = "Secret Key를 입력해 주세요 (PC의 GOOSE_SERVER__SECRET_KEY).") }
            return
        }
        repository.saveRemote(url, effectiveSecret, state.remoteCwd.trim(), state.remoteMode)
        _uiState.update {
            it.copy(
                remoteUrl = url,
                remoteSecret = "",
                remoteStatus = "저장했습니다. '연결 테스트'로 확인해 보세요.",
                isRemoteEditing = false
            )
        }
    }

    fun onQrScannerVisibilityChange(visible: Boolean) {
        _uiState.update { it.copy(isScanningQr = visible) }
    }

    /**
     * A QR code read from the PC's DSK-Remote window. The code carries the address *and* the
     * key, so one scan replaces both the scanning and the typing. The address is tried
     * straight away: a code that does not answer the ACP handshake is a stale one (old IP,
     * different key) and saying so is more useful than silently saving it.
     */
    fun applyPcQr(raw: String) {
        _uiState.update { it.copy(isScanningQr = false) }
        val pair = PairingCode.parse(raw)
        if (pair == null) {
            _uiState.update { it.copy(qrMessage = "이 QR 은 DSK 페어링 코드가 아닙니다. PC 화면의 DSK-Remote 창에 있는 QR 을 찍어 주세요.") }
            return
        }
        val url = AcpJson.normalizeServerUrl(pair.address)
        if (url.isBlank()) {
            _uiState.update { it.copy(qrMessage = "QR 에 적힌 주소를 읽을 수 없습니다.") }
            return
        }
        if (pair.secret.length < 8) {
            _uiState.update { it.copy(qrMessage = "QR 의 Secret Key 가 올바르지 않습니다. PC 화면의 QR 을 다시 찍어 주세요.") }
            return
        }
        if (_uiState.value.isRemoteTesting) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isRemoteTesting = true,
                    // Hold the scanned address in the fields while connecting, so a settings
                    // refresh cannot swap the old saved address back in next to the new key.
                    isRemoteEditing = true,
                    remoteUrl = url,
                    remoteSecret = pair.secret,
                    qrMessage = null,
                    remoteStatus = "QR 의 주소로 연결하는 중… (${pair.address})"
                )
            }
            val client = AcpClient(aiClient.testHttpClient(), url, pair.secret)
            val startedAt = System.currentTimeMillis()
            var paired = false
            val status = try {
                client.connect()
                val init = client.initialize()
                val elapsed = System.currentTimeMillis() - startedAt
                val pc = KnownPc(
                    address = pair.address,
                    name = pair.name.ifBlank { "PC" },
                    kind = pair.kind,
                    lastUsed = System.currentTimeMillis()
                )
                // Leaving the manual edit open would let a stale field overwrite the scanned
                // address on the next save, so the scan saves the connection itself.
                repository.saveRemote(url, pair.secret, _uiState.value.remoteCwd.trim(), _uiState.value.remoteMode)
                repository.rememberPc(pc)
                paired = true
                buildString {
                    append("PC 를 찾았습니다 (").append(elapsed).append("ms)")
                    if (init.agentName.isNotBlank()) append(" · ").append(init.agentName)
                    if (init.agentVersion.isNotBlank()) append(' ').append(init.agentVersion)
                }
            } catch (e: Exception) {
                val msg = e.message ?: e::class.java.simpleName
                ErrorLog.record("remote", "qr pairing failed: $msg")
                "QR 은 읽었지만 연결하지 못했습니다: $msg · PC 에서 DSK-Remote.bat 이 켜져 있는지, 같은 Wi-Fi 또는 Tailscale 인지 확인해 주세요."
            } finally {
                runCatching { client.close() }
            }
            // Success: the scan saved address + key itself, so the fields show the saved state.
            // Failure: nothing was saved; the scanned address and key stay together in the
            // fields, so pressing 저장 stores that pair instead of the old address + new key.
            _uiState.update {
                it.copy(
                    isRemoteTesting = false,
                    isRemoteEditing = !paired,
                    remoteSecret = if (paired) "" else it.remoteSecret,
                    hasRemoteSecret = repository.remoteSecret().isNotBlank(),
                    knownPcs = repository.knownPcs(),
                    remoteStatus = status
                )
            }
        }
    }

    fun dismissQrMessage() {
        _uiState.update { it.copy(qrMessage = null) }
    }

    /** Opens a throwaway ACP connection, runs initialize and reports agent + mode support. */
    fun testRemote() {
        val state = _uiState.value
        if (state.isRemoteTesting) return
        val url = AcpJson.normalizeServerUrl(state.remoteUrl)
        if (url.isBlank()) {
            _uiState.update { it.copy(remoteStatus = "PC 주소를 입력해 주세요.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isRemoteTesting = true, remoteStatus = "PC goose에 연결하는 중…") }
            val secret = state.remoteSecret.trim().ifBlank { repository.remoteSecret() }
            val client = AcpClient(aiClient.testHttpClient(), url, secret)
            val startedAt = System.currentTimeMillis()
            var connected = false
            val status = try {
                client.connect()
                val init = client.initialize()
                val elapsed = System.currentTimeMillis() - startedAt
                // The handshake worked, so this address is good: remember it for next time.
                repository.rememberPc(
                    KnownPc(
                        address = state.remoteUrl.trim(),
                        name = if (state.remoteUrl.contains("100.")) "Tailscale" else "Wi-Fi",
                        kind = if (state.remoteUrl.contains("100.")) KnownPc.KIND_TAILSCALE else KnownPc.KIND_LAN,
                        lastUsed = System.currentTimeMillis()
                    )
                )
                connected = true
                buildString {
                    append("연결 성공 (").append(elapsed).append("ms)")
                    if (init.agentName.isNotBlank()) append(" · ").append(init.agentName)
                    if (init.agentVersion.isNotBlank()) append(' ').append(init.agentVersion)
                    append(" · 프로토콜 ").append(init.protocolVersion)
                    append(if (init.canListSessions) " · 세션 목록 지원" else " · 세션 목록 미지원")
                    append(if (init.canLoadSession) " · 이어하기 지원" else " · 이어하기 미지원")
                }
            } catch (e: Exception) {
                val msg = e.message ?: e::class.java.simpleName
                ErrorLog.record("remote", "remote connection test failed: $msg")
                "연결 실패: $msg"
            } finally {
                runCatching { client.close() }
            }
            _uiState.update {
                it.copy(
                    isRemoteTesting = false,
                    remoteStatus = status,
                    knownPcs = if (connected) repository.knownPcs() else it.knownPcs
                )
            }
        }
    }

    /** Refreshes how this phone can reach the PC (Wi-Fi address, Tailscale, subnet). */
    fun refreshNetwork() {
        // Cheap but not free, and the settings screen calls this while being created; the
        // runCatching keeps a missing permission or a ROM quirk from closing the app.
        val snapshot = runCatching { NetworkRoute.snapshot(appContext) }.getOrDefault(NetworkRoute.Snapshot())
        val summary = buildString {
            when {
                snapshot.isOnLan -> append("Wi-Fi ").append(snapshot.localIp)
                else -> append("Wi-Fi 연결 없음")
            }
            if (snapshot.hasTailscale) {
                append(" · Tailscale ").append(snapshot.tailscaleIp)
            } else {
                append(" · Tailscale 연결 안 됨")
            }
        }
        _uiState.update { it.copy(networkSummary = summary, knownPcs = repository.knownPcs()) }
    }

    /**
     * Pressed once when the user opens the remote section: tries every address the app
     * already knows (newest first), then scans the local network. The first address that
     * answers the ACP handshake becomes the saved one, so the user never types an IP.
     */
    fun autoConnect() {
        val state = _uiState.value
        if (state.isRemoteTesting || state.isDiscovering) return
        val secret = state.remoteSecret.trim().ifBlank { repository.remoteSecret() }
        if (secret.isBlank()) {
            _uiState.update { it.copy(remoteStatus = "PC의 Secret Key를 한 번만 입력해 주세요. (DSK-Remote.bat 화면에 나옵니다)") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isDiscovering = true, remoteStatus = "PC를 찾는 중…") }
            refreshNetwork()
            val snapshot = runCatching { NetworkRoute.snapshot(appContext) }.getOrDefault(NetworkRoute.Snapshot())
            val candidates = buildList {
                // Remembered addresses first: they worked before and they are instant to test.
                addAll(repository.knownPcs().map { it.address })
                // The Tailscale address never changes, so it is worth a direct try.
                if (snapshot.hasTailscale) add(snapshot.tailscaleIp + ":" + PcDiscovery.DEFAULT_PORT)
                if (state.remoteUrl.isNotBlank()) add(AcpJson.normalizeServerUrl(state.remoteUrl))
            }.distinct()

            lastHandshakeError = null
            var found: KnownPc? = tryCandidates(candidates, secret)

            // Tailscale before Wi-Fi: the PC's tailnet address never changes, so finding it
            // once means "집 밖에서도 자동 연결" from then on.
            //
            // MagicDNS first. A tailnet is 4,194,304 addresses, so walking it in /24 blocks
            // can only sample a sliver of one /16 - the scan missed a real PC at
            // 100.127.10.20 because its block was never in the plan. Asking DNS for the
            // PC's name is exact and takes milliseconds.
            if (found == null && snapshot.hasTailscale) {
                val names = repository.knownPcs()
                    .filter { it.isTailscale }
                    .map { it.host }
                    .filter { !it.matches(Regex("^[0-9.]+$")) }
                    .distinct()
                if (names.isNotEmpty()) {
                    _uiState.update { it.copy(remoteStatus = "Tailscale 이름으로 PC를 찾는 중…") }
                    val resolved = names.flatMap { name ->
                        PcDiscovery.resolveName(name).map { "$it:${PcDiscovery.DEFAULT_PORT}" }
                    }.distinct()
                    if (resolved.isNotEmpty()) {
                        _uiState.update { it.copy(discoveredPcs = resolved) }
                        found = tryCandidates(resolved, secret)
                    }
                }
            }

            if (found == null && snapshot.hasTailscale) {
                // A tailnet has no subnet to walk, so this probes tens of thousands of
                // addresses and takes a minute and a half. Say so rather than looking frozen.
                _uiState.update { it.copy(remoteStatus = "Tailscale에서 PC를 찾는 중… (최대 3분 정도 걸릴 수 있습니다)") }
                val hosts = PcDiscovery.scanTailnet(snapshot.tailscaleIp, PcDiscovery.DEFAULT_PORT)
                _uiState.update { it.copy(discoveredPcs = hosts.map { it.url }) }
                found = tryCandidates(hosts.map { it.url }, secret, portAnswered = true)
            }

            if (found == null && snapshot.isOnLan) {
                _uiState.update { it.copy(remoteStatus = "Wi-Fi에서 PC를 찾는 중… (${snapshot.lanSubnet}.0)") }
                val hosts = PcDiscovery.scanSubnet(snapshot.lanSubnet, PcDiscovery.DEFAULT_PORT, snapshot.localIp)
                _uiState.update { it.copy(discoveredPcs = hosts.map { it.url }) }
                found = tryCandidates(hosts.map { it.url }, secret, portAnswered = true)
            }

            if (found != null) {
                // Store the key that just worked together with the address. Remembering only
                // the address left a key typed for this search unsaved, and the chat then
                // used the old (or no) key while this screen said the key was set.
                repository.saveRemote(found.address, secret, state.remoteCwd.trim(), state.remoteMode)
                repository.rememberPc(found)
                _uiState.update {
                    it.copy(
                        isDiscovering = false,
                        isRemoteEditing = false,
                        remoteUrl = found.address,
                        remoteSecret = "",
                        hasRemoteSecret = true,
                        knownPcs = repository.knownPcs(),
                        remoteStatus = "PC를 찾았습니다 · ${found.address} (${if (found.isTailscale) "Tailscale" else "Wi-Fi"})"
                    )
                }
            } else {
                val handshakeError = lastHandshakeError
                _uiState.update {
                    it.copy(
                        isDiscovering = false,
                        knownPcs = repository.knownPcs(),
                        remoteStatus = if (handshakeError != null) {
                            // Something answered on the port but refused the handshake: that is
                            // a wrong key or a half-started server, not "no PC found". Hiding
                            // this reason is what kept a real cause invisible for many versions.
                            "PC로 보이는 주소는 찾았지만 연결하지 못했습니다: $handshakeError"
                        } else if (snapshot.hasTailscale) {
                            "PC를 찾지 못했습니다. PC에서 DSK-Remote.bat이 실행 중인지, " +
                                "폰과 PC가 같은 Tailscale 계정인지 확인해 주세요."
                        } else {
                            "PC를 찾지 못했습니다. PC에서 DSK-Remote.bat이 실행 중인지 확인해 주세요."
                        }
                    )
                }
            }
        }
    }

    /** Why a host that answered on the port still failed the ACP handshake (last one seen). */
    private var lastHandshakeError: String? = null

    /**
     * Tries each address until the ACP handshake succeeds. Bad addresses are skipped
     * quietly; only success produces a [KnownPc].
     */
    private suspend fun tryCandidates(
        addresses: List<String>,
        secret: String,
        portAnswered: Boolean = false
    ): KnownPc? {
        for (address in addresses) {
            val url = AcpJson.normalizeServerUrl(address)
            if (url.isBlank()) continue
            val client = AcpClient(aiClient.testHttpClient(), url, secret)
            val ok = try {
                client.connect()
                client.initialize()
                true
            } catch (e: kotlinx.coroutines.CancellationException) {
                runCatching { client.close() }
                throw e
            } catch (e: Exception) {
                // Only worth telling the user when the port was open: a remembered address
                // that is simply offline is the normal case and would drown the real reason.
                if (portAnswered) lastHandshakeError = e.message ?: e::class.java.simpleName
                false
            }
            runCatching { client.close() }
            if (ok) {
                // Only the host decides: "192.168.100.5" contains "100." but is a home address.
                val host = url.substringAfter("://").substringBefore('/').substringBefore(':')
                val isTs = NetworkRoute.isTailscale(host) || host.endsWith(".ts.net", ignoreCase = true)
                return KnownPc(
                    address = address.trim(),
                    name = if (isTs) "Tailscale" else "Wi-Fi",
                    kind = if (isTs) KnownPc.KIND_TAILSCALE else KnownPc.KIND_LAN,
                    lastUsed = System.currentTimeMillis()
                )
            }
        }
        return null
    }

    /** Uses a remembered PC without scanning. */
    fun useKnownPc(pc: KnownPc) {
        repository.rememberPc(pc.copy(lastUsed = System.currentTimeMillis()))
        _uiState.update {
            it.copy(
                remoteUrl = pc.address,
                isRemoteEditing = false,
                knownPcs = repository.knownPcs(),
                remoteStatus = "PC 주소를 '${pc.address}'로 설정했습니다."
            )
        }
    }

    fun forgetKnownPc(address: String) {
        repository.forgetPc(address)
        _uiState.update { it.copy(knownPcs = repository.knownPcs()) }
    }

    /** The lock needs a phone PIN / pattern / password to fall back on. */
    fun setAppLock(enabled: Boolean) {
        if (enabled && !AppLock.isDeviceSecure(appContext)) {
            _uiState.update { it.copy(message = "휴대폰 화면 잠금(PIN·패턴·비밀번호)을 먼저 설정해 주세요.") }
            return
        }
        repository.saveAppLock(enabled)
        _uiState.update { it.copy(message = if (enabled) "앱 잠금을 켰습니다." else "앱 잠금을 껐습니다.") }
    }

    fun readErrorLog(): String = ErrorLog.read()

    fun clearErrorLog() {
        ErrorLog.clear()
        refreshErrorLog()
    }

    /** The log is a plain file, so the counts are re-read whenever the screen may show them. */
    fun refreshErrorLog() {
        _uiState.update {
            it.copy(errorCount = ErrorLog.entryCount(), lastErrorTime = ErrorLog.lastEntryTime())
        }
    }

    fun exportBackup(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBackupRunning = true, message = null) }
            val result = runCatching {
                val output = appContext.contentResolver.openOutputStream(uri)
                    ?: error("저장 위치를 열 수 없습니다.")
                output.use { BackupService(appContext, chatRepository).export(
                        it,
                        settings = repository.exportSettings(),
                        commands = commandRepository.commands.value.map { c -> BackupCommand(c.label, c.prompt) }
                    ) }
            }
            _uiState.update { current ->
                result.fold(
                    onSuccess = { r ->
                        current.copy(
                            isBackupRunning = false,
                            message = "대화 ${r.conversations}개, 메시지 ${r.messages}개, " +
                                "파일 ${r.files}개를 백업했습니다."
                        )
                    },
                    onFailure = { e ->
                        current.copy(
                            isBackupRunning = false,
                            message = "백업 실패: ${e.message}"
                        )
                    }
                )
            }
        }
    }

    fun importBackup(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBackupRunning = true, message = null) }
            val result = runCatching {
                val input = appContext.contentResolver.openInputStream(uri)
                    ?: error("파일을 열 수 없습니다.")
                input.use { BackupService(appContext, chatRepository).import(it) }
            }
            _uiState.update { current ->
                result.fold(
                    onSuccess = { r ->
                        current.copy(
                            isBackupRunning = false,
                            offeredSettings = r.takeIf { it.settings.isNotEmpty() || it.commands.isNotEmpty() },
                            message = "대화 ${r.conversations}개를 불러왔습니다. " +
                                "(메시지 ${r.messages}개, 파일 ${r.files}개)"
                        )
                    },
                    onFailure = { e ->
                        current.copy(
                            isBackupRunning = false,
                            message = "불러오기 실패: ${e.message}"
                        )
                    }
                )
            }
        }
    }

    companion object {
        /** Shown instead of silently sending the old server's key to a new server. */
        private const val NEW_SERVER_NEEDS_KEY =
            "서버 주소를 다른 곳으로 바꿨습니다. 이전 서버의 API 키를 새 서버로 보내지 않도록, 새 서버의 API 키를 입력해 주세요."

        fun factory(
            context: Context,
            repository: SettingsRepository,
            chatRepository: ChatRepository,
            aiClient: AiClient,
            commandRepository: CommandRepository
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                SettingsViewModel(
                    context.applicationContext,
                    repository,
                    chatRepository,
                    aiClient,
                    commandRepository
                )
            }
        }

        /** Renders a stored price without exponent or trailing zeros; null -> "". */
        private fun formatPrice(value: Double?): String =
            value?.toBigDecimal()?.stripTrailingZeros()?.toPlainString() ?: ""

        /**
         * A non-negative price, or null for blank / unparsable text. Comma is accepted as a
         * decimal separator because some keyboards only offer it.
         */
        private fun parsePrice(text: String): Double? =
            text.replace(',', '.').toDoubleOrNull()?.takeIf { it >= 0.0 && it.isFinite() }
    }
}
