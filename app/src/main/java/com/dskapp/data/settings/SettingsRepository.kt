package com.dskapp.data.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.dskapp.agent.AgentLevel
import com.dskapp.data.ai.AiClient
import com.dskapp.data.ai.ApiType
import com.dskapp.data.ai.CapabilityMemory
import com.dskapp.data.ai.EffortChoice
import com.dskapp.data.ai.EffortSupport
import com.dskapp.data.ai.ModelCatalog
import com.dskapp.data.ai.ModelInfo
import com.dskapp.data.ai.ModelInfoStore
import com.dskapp.data.ai.OpenAiCompatibleClient
import com.dskapp.data.ai.ProviderConfig
import com.dskapp.data.ai.TokenUsage
import com.dskapp.data.remote.KnownPc
import com.dskapp.data.remote.KnownPcsCodec
import com.dskapp.data.search.SearchProviderType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.security.KeyStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Stores the user's OpenAI-compatible endpoint settings (base URL, API key, model) and the
 * app preferences (custom instructions, theme, font size, token prices, usage totals).
 *
 * Only the API key is secret, so only the key is encrypted: it is sealed with an
 * AES-256-GCM key that lives inside the Android Keystore and never leaves it
 * (see [KeystoreCipher]). Everything else goes to plain [SharedPreferences], which is
 * cheap to open and keeps startup fast.
 *
 * This replaces androidx.security's EncryptedSharedPreferences: that library is deprecated
 * and pulls in Tink, which is heavy to initialise. The prefs file is still excluded from
 * backup/transfer in data_extraction_rules.xml.
 */
class SettingsRepository(context: Context) : AiAccount {

    private val appContext = context.applicationContext

    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)

    private val cipher = KeystoreCipher()

    /** Separate Keystore alias so clearing the AI key never wipes the remote secret. */
    private val remoteCipher = KeystoreCipher(REMOTE_KEY_ALIAS)

    /** What each registered server's models can do. */
    val modelInfo = ModelInfoStore(File(appContext.filesDir, "models"))

    init {
        ServerPresets.custom = readCustomServers().map(::presetOf)
    }

    private val _state = MutableStateFlow(readState())
    override val state: StateFlow<AppSettings> = _state.asStateFlow()

    private val _usage = MutableStateFlow(readUsage())

    /** Token totals of the current calendar month, for the Settings screen. */
    val usage: StateFlow<MonthlyUsage> = _usage.asStateFlow()

    init {
        removeLegacyStorageOnce()
    }

    /** Credentials are decrypted on demand and never stored in public settings state. */
    fun providerConfig(): ProviderConfig = providerConfigFor(null)

    fun providerConfigFor(modelKey: String?): ProviderConfig {
        val settings = readState()
        val selected = modelKey?.takeIf { it.isNotBlank() } ?: settings.model
        val (serverId, model) = ServerPresets.split(selected)
        // A thread or task may still name a server that was removed since.
        if (ServerPresets.preset(serverId) == null) return ProviderConfig("", "", model, modelKey = selected)
        return serverConfig(serverId).copy(model = model, modelKey = selected)
    }

    /** A model-free configuration for model listing and connection checks. */
    fun serverConfig(serverId: String): ProviderConfig {
        require(ServerPresets.preset(serverId) != null) { "알 수 없는 서버입니다." }
        val settings = readState()
        val server = settings.servers.first { it.id == serverId }
        val key = if (serverId == ServerPresets.MAIN_ID) {
            readApiKey()
        } else {
            readServerApiKey(serverId)
        }
        // Reconcile both legacy main fields and the UI-safe server presence flags.
        if (key.isEmpty() && server.hasKey) refresh()
        return ProviderConfig(
            baseUrl = server.baseUrl,
            apiKey = key,
            model = "",
            apiType = server.apiType,
            // Checked when saved; a damaged value must not block every request.
            extraParams = parseExtraParams(server.extraParams).getOrNull(),
            needsKey = server.needsKey
        )
    }

    // ---------------------------------------------------------------- backup

    /** Settings worth moving to another phone. Keys, the PC link and phone control stay out. */
    fun exportSettings(): Map<String, String> = buildMap {
        for ((name, value) in prefs.all) {
            if (!SettingsBackup.mayLeave(name) || value == null || (name != "custom_instructions" && !SettingsBackup.isHarmless(value))) continue
            SettingsBackup.encode(value)?.let { put(name, it) }
        }
    }

    /**
     * Applies settings from a backup. A server that already has a key here keeps its address:
     * otherwise a crafted backup could send the stored key to someone else's server.
     */
    fun importSettings(values: Map<String, String>): Int {
        val stored = prefs.all.keys
        val accepted = values.filter { (name, _) ->
            SettingsBackup.mayLeave(name) && SettingsBackup.keyFor(name)?.let { it in stored } != true
        }
        val serversHere = readCustomServers()
        prefs.edit {
            for ((name, text) in accepted) {
                when (val value = SettingsBackup.decode(text)) {
                    is String -> putString(name, value)
                    is Boolean -> putBoolean(name, value)
                    is Int -> putInt(name, value)
                    is Long -> putLong(name, value)
                    is Float -> putFloat(name, value)
                }
            }
        }
        // Servers added on this phone stay next to the ones from the backup.
        saveCustomServers((serversHere + readCustomServers()).distinctBy { it.id })
        refresh()
        return accepted.size
    }

    // ---------------------------------------------------------------- servers the user adds

    private fun readCustomServers(): List<CustomServer> =
        prefs.getString(KEY_CUSTOM_SERVERS, null)?.let {
            runCatching { Json.decodeFromString(ListSerializer(CustomServer.serializer()), it) }.getOrNull()
        }.orEmpty().filter { it.id.startsWith(ServerPresets.CUSTOM_PREFIX) }

    private fun presetOf(server: CustomServer) = ServerPreset(
        id = server.id,
        name = server.name,
        baseUrl = "",
        apiType = ApiType.AUTO,
        keyHint = if (server.needsKey) "API 키" else "키가 없어도 됩니다",
        needsKey = server.needsKey
    )

    private fun saveCustomServers(servers: List<CustomServer>) {
        prefs.edit { putString(KEY_CUSTOM_SERVERS, Json.encodeToString(ListSerializer(CustomServer.serializer()), servers)) }
        ServerPresets.custom = servers.map(::presetOf)
    }

    /** Registers a server and returns its id. */
    fun addServer(name: String, baseUrl: String, apiKey: String, needsKey: Boolean): String {
        val id = ServerPresets.CUSTOM_PREFIX + System.currentTimeMillis().toString(36)
        saveCustomServers(readCustomServers() + CustomServer(id, name.trim().ifEmpty { "내 서버" }, needsKey))
        saveServer(id, baseUrl, apiKey, ApiType.AUTO)
        return id
    }

    fun updateCustomServer(serverId: String, name: String, needsKey: Boolean) {
        saveCustomServers(
            readCustomServers().map {
                if (it.id == serverId) it.copy(name = name.trim().ifEmpty { it.name }, needsKey = needsKey) else it
            }
        )
        refresh()
    }

    /** Forgets an added server with its key and models. Threads that used it ask for another model. */
    fun removeServer(serverId: String) {
        if (!serverId.startsWith(ServerPresets.CUSTOM_PREFIX)) return
        val usedByDefault = ServerPresets.split(readState().model).first == serverId
        saveCustomServers(readCustomServers().filterNot { it.id == serverId })
        prefs.edit {
            prefs.all.keys.filter { it.startsWith("srv_${serverId}_") }.forEach { remove(it) }
            if (usedByDefault) remove(KEY_MODEL)
        }
        modelInfo.remove(serverId)
        updateRouting { it.without(serverId) }
    }

    fun saveServerPlan(serverId: String, plan: PlanType) {
        prefs.edit { putString(serverPreferenceKey(serverId, "plan"), plan.name) }
        refresh()
    }

    // ---------------------------------------------------------------- choosing models

    @Synchronized
    fun updateRouting(change: (RoutingSettings) -> RoutingSettings) {
        val current = RoutingSettings.decode(prefs.getString(KEY_ROUTING, null))
        val updated = change(current)
        if (updated != current) prefs.edit { putString(KEY_ROUTING, updated.encode()) }
        refresh()
    }

    fun infoOf(modelKey: String): ModelInfo? {
        val (serverId, model) = ServerPresets.split(modelKey)
        return modelInfo.find(serverId, model)
    }

    /**
     * Cost in USD, or null when nobody stated a price. The user's own price for the model wins,
     * then the server's, then the single price of older versions.
     */
    override fun costOf(modelKey: String, promptTokens: Long, completionTokens: Long): Double? {
        val settings = state.value
        val (serverId, _) = ServerPresets.split(modelKey)
        val plan = settings.servers.firstOrNull { it.id == serverId }?.plan ?: PlanType.USAGE
        if (plan != PlanType.USAGE) return 0.0
        val own = settings.routing.prices[modelKey]
        val info = infoOf(modelKey)
        val input = own?.input ?: info?.priceIn
        val output = own?.output ?: info?.priceOut
        if (input == null && output == null) return settings.costUsd(promptTokens, completionTokens)
        return (promptTokens * (input ?: 0.0) + completionTokens * (output ?: 0.0)) / 1_000_000.0
    }

    /** Extra JSON fields for every request to this server; blank removes them. */
    fun saveServerExtraParams(serverId: String, json: String) {
        require(ServerPresets.preset(serverId) != null) { "알 수 없는 서버입니다." }
        parseExtraParams(json).getOrThrow()
        prefs.edit {
            val key = serverPreferenceKey(serverId, "extra")
            if (json.isBlank()) remove(key) else putString(key, json.trim())
        }
        refresh()
    }

    fun saveEffort(choice: EffortChoice) {
        prefs.edit { putString(KEY_EFFORT, choice.id) }
        refresh()
    }

    /** 0 lets the app choose; any other value is the most tokens one request may answer with. */
    fun saveMaxOutputTokens(tokens: Int) {
        val value = if (tokens <= 0) 0 else tokens.coerceIn(MIN_OUTPUT_TOKENS, MAX_OUTPUT_TOKENS)
        prefs.edit { putInt(KEY_MAX_OUTPUT, value) }
        refresh()
    }

    fun saveAutoContinue(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_AUTO_CONTINUE, enabled) }
        refresh()
    }

    /**
     * Limits learned from server rejections. They expire after [CAPABILITY_TTL_MS]: providers
     * raise limits and add effort levels, and a value kept forever would hide that.
     */
    val capabilities: CapabilityMemory = object : CapabilityMemory {
        override fun outputCap(modelKey: String): Int? =
            fresh("$CAP_OUT$modelKey")?.toIntOrNull()?.takeIf { it > 0 }

        override fun saveOutputCap(modelKey: String, cap: Int) = store("$CAP_OUT$modelKey", cap.toString())

        override fun effort(modelKey: String): EffortSupport =
            EffortSupport.decode(fresh("$CAP_EFFORT$modelKey"))

        override fun saveEffort(modelKey: String, support: EffortSupport) =
            store("$CAP_EFFORT$modelKey", support.encode())

        private fun store(key: String, value: String) =
            prefs.edit { putString(key, "${System.currentTimeMillis()}\n$value") }

        private fun fresh(key: String): String? {
            val saved = prefs.getString(key, null) ?: return null
            val age = System.currentTimeMillis() - (saved.substringBefore('\n').toLongOrNull() ?: return null)
            return saved.substringAfter('\n').takeIf { age in 0..CAPABILITY_TTL_MS }
        }
    }

    /** Forgets everything learned, so the next request tries the full limits again. */
    fun clearCapabilities() {
        prefs.edit {
            prefs.all.keys.filter { it.startsWith(CAP_OUT) || it.startsWith(CAP_EFFORT) }.forEach { remove(it) }
        }
    }

    fun saveServer(serverId: String, baseUrl: String, apiKey: String, apiType: ApiType) {
        require(ServerPresets.preset(serverId) != null) { "알 수 없는 서버입니다." }
        val trimmedKey = apiKey.trim()
        val encrypted = if (trimmedKey.isEmpty()) null else cipher.encrypt(trimmedKey)
        val urlKey = if (serverId == ServerPresets.MAIN_ID) {
            KEY_BASE_URL
        } else {
            serverPreferenceKey(serverId, "url")
        }
        val keyKey = if (serverId == ServerPresets.MAIN_ID) {
            KEY_API_KEY_ENC
        } else {
            serverPreferenceKey(serverId, "key_enc")
        }
        prefs.edit {
            putString(urlKey, baseUrl.trim().trimEnd('/'))
            putString(serverPreferenceKey(serverId, "type"), apiType.name)
            if (encrypted == null) remove(keyKey) else putString(keyKey, encrypted)
        }
        refresh()
    }

    fun saveServerModels(serverId: String, models: List<String>, fetchedFrom: String?) {
        require(ServerPresets.preset(serverId) != null) { "알 수 없는 서버입니다." }
        if (serverId == ServerPresets.MAIN_ID) {
            saveKnownModels(models, fetchedFrom)
            return
        }
        val cleaned = models.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        prefs.edit {
            putString(serverPreferenceKey(serverId, "models"), cleaned.joinToString("\n"))
            if (fetchedFrom != null) {
                putLong(serverPreferenceKey(serverId, "models_at"), System.currentTimeMillis())
                putString(serverPreferenceKey(serverId, "models_url"), fetchedFrom.trim().trimEnd('/'))
                val qualified = cleaned.map { ServerPresets.qualify(serverId, it) }.toSet()
                val flagged = prefs.getStringSet(KEY_UNAVAILABLE_MODELS, null).orEmpty()
                putStringSet(
                    KEY_UNAVAILABLE_MODELS,
                    flagged.filter {
                        ServerPresets.split(it).first != serverId || it in qualified
                    }.toSet()
                )
            } else {
                remove(serverPreferenceKey(serverId, "models_at"))
                remove(serverPreferenceKey(serverId, "models_url"))
            }
        }
        refresh()
    }

    fun serverModelsStale(serverId: String, maxAgeMs: Long): Boolean {
        require(ServerPresets.preset(serverId) != null) { "알 수 없는 서버입니다." }
        if (serverId == ServerPresets.MAIN_ID) return modelsStale(maxAgeMs)
        val at = prefs.getLong(serverPreferenceKey(serverId, "models_at"), 0L)
        val from = prefs.getString(serverPreferenceKey(serverId, "models_url"), null)
        val current = readState().servers.first { it.id == serverId }.baseUrl.trim().trimEnd('/')
        if (at == 0L || from != current) return true
        val age = System.currentTimeMillis() - at
        return age < 0 || age > maxAgeMs
    }

    fun saveConnection(baseUrl: String, apiKey: String, model: String) {
        val trimmedKey = apiKey.trim()
        val encrypted = if (trimmedKey.isEmpty()) null else cipher.encrypt(trimmedKey)
        prefs.edit {
            putString(KEY_BASE_URL, baseUrl.trim().trimEnd('/'))
            if (encrypted == null) {
                remove(KEY_API_KEY_ENC)
            } else {
                putString(KEY_API_KEY_ENC, encrypted)
            }
            putString(KEY_MODEL, model.trim())
        }
        refresh()
    }

    fun saveModel(model: String) {
        prefs.edit { putString(KEY_MODEL, model.trim()) }
        refresh()
    }

    fun clearApiKey() {
        prefs.edit { remove(KEY_API_KEY_ENC) }
        refresh()
    }

    fun saveCustomInstructions(text: String) {
        prefs.edit { putString(KEY_CUSTOM_INSTRUCTIONS, text.trim()) }
        refresh()
    }

    fun saveThemeMode(mode: ThemeMode) {
        prefs.edit { putString(KEY_THEME_MODE, mode.name) }
        refresh()
    }

    fun saveFontScale(scale: Float) {
        prefs.edit { putFloat(KEY_FONT_SCALE, scale.coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE)) }
        refresh()
    }

    /** USD per one million tokens; null clears the price (only token counts are shown). */
    fun savePrices(inputPerMillion: Double?, outputPerMillion: Double?) {
        prefs.edit {
            if (inputPerMillion == null) remove(KEY_PRICE_IN) else putFloat(KEY_PRICE_IN, inputPerMillion.toFloat())
            if (outputPerMillion == null) remove(KEY_PRICE_OUT) else putFloat(KEY_PRICE_OUT, outputPerMillion.toFloat())
        }
        refresh()
    }

    fun saveAgentLevel(level: AgentLevel) {
        prefs.edit { putString(KEY_AGENT_LEVEL, level.name) }
        refresh()
    }

    fun saveAgentMaxSteps(steps: Int) {
        prefs.edit { putInt(KEY_AGENT_MAX_STEPS, steps.coerceIn(MIN_AGENT_STEPS, MAX_AGENT_STEPS)) }
        refresh()
    }

    fun saveAgentScreenshots(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_AGENT_SCREENSHOTS, enabled) }
        refresh()
    }

    /** Package names the agent may operate even though they look like banking/payment apps. */
    fun saveAgentAllowed(packages: Set<String>) {
        prefs.edit { putStringSet(KEY_AGENT_ALLOWED, packages) }
        refresh()
    }

    /** Package names the agent must never touch, on top of the built-in finance keywords. */
    fun saveAgentBlocked(packages: Set<String>) {
        prefs.edit { putStringSet(KEY_AGENT_BLOCKED, packages) }
        refresh()
    }

    /** PC goose remote: server address, cwd, permission mode and (encrypted) secret key. */
    fun saveRemote(serverUrl: String, secretKey: String, cwd: String, mode: String) {
        val trimmedSecret = secretKey.trim()
        val encrypted = if (trimmedSecret.isEmpty()) null else remoteCipher.encrypt(trimmedSecret)
        prefs.edit {
            putString(KEY_REMOTE_URL, serverUrl.trim().trimEnd('/'))
            if (encrypted == null) remove(KEY_REMOTE_SECRET_ENC) else putString(KEY_REMOTE_SECRET_ENC, encrypted)
            putString(KEY_REMOTE_CWD, cwd.trim())
            putString(KEY_REMOTE_MODE, mode.trim())
        }
        refresh()
    }

    fun saveRemoteCwd(cwd: String) {
        prefs.edit { putString(KEY_REMOTE_CWD, cwd.trim()) }
        refresh()
    }

    fun saveRemoteMode(mode: String) {
        prefs.edit { putString(KEY_REMOTE_MODE, mode.trim()) }
        refresh()
    }

    /** PCs this phone has connected to, newest first. */
    fun knownPcs(): List<KnownPc> =
        KnownPcsCodec.decode(prefs.getString(KEY_REMOTE_KNOWN, null))

    /**
     * Remembers [pc] so the next launch can offer it (or fall back to it) without a scan.
     * Also makes it the active address, because a successful connection means it works.
     */
    fun rememberPc(pc: KnownPc) {
        val merged = KnownPcsCodec.merge(knownPcs(), pc)
        prefs.edit {
            putString(KEY_REMOTE_KNOWN, KnownPcsCodec.encode(merged))
            putString(KEY_REMOTE_URL, pc.address.trim().trimEnd('/'))
        }
        refresh()
    }

    fun forgetPc(address: String) {
        val remaining = knownPcs().filterNot { it.address.equals(address, ignoreCase = true) }
        prefs.edit { putString(KEY_REMOTE_KNOWN, KnownPcsCodec.encode(remaining)) }
        refresh()
    }

    fun clearKnownPcs() {
        prefs.edit { remove(KEY_REMOTE_KNOWN) }
        refresh()
    }

    /** Decrypts the remote secret on demand; empty when none is stored or it is unreadable. */
    fun remoteSecret(): String {
        val blob = prefs.getString(KEY_REMOTE_SECRET_ENC, null) ?: return ""
        val plain = remoteCipher.decrypt(blob)
        if (plain == null) {
            prefs.edit { remove(KEY_REMOTE_SECRET_ENC) }
            remoteCipher.deleteKey()
            refresh()
            return ""
        }
        return plain
    }

    fun saveAppLock(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_APP_LOCK, enabled) }
        refresh()
    }

    fun saveAutoReadLinks(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_AUTO_READ_LINKS, enabled) }
        refresh()
    }

    fun saveReadAnswers(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_READ_ANSWERS, enabled) }
        refresh()
    }

    fun saveWebSearch(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_WEB_SEARCH, enabled) }
        refresh()
    }

    fun saveSearchProvider(provider: SearchProviderType) {
        prefs.edit { putString(KEY_SEARCH_PROVIDER, provider.name) }
        refresh()
    }

    /**
     * Remembers the server's model list so the per-thread picker works offline.
     * [fetchedFrom] is the base URL the list came from; null (a placeholder list after a
     * server change) leaves the list "never fetched" so the next check loads it at once.
     */
    fun saveKnownModels(models: List<String>, fetchedFrom: String? = null) {
        prefs.edit {
            putString(KEY_KNOWN_MODELS, models.joinToString("\n"))
            if (fetchedFrom != null) {
                putLong(KEY_MODELS_FETCHED_AT, System.currentTimeMillis())
                putString(KEY_MODELS_FETCHED_URL, fetchedFrom.trim().trimEnd('/'))
                // A refresh only clears unavailable flags belonging to this server.
                val flagged = prefs.getStringSet(KEY_UNAVAILABLE_MODELS, null).orEmpty()
                putStringSet(
                    KEY_UNAVAILABLE_MODELS,
                    flagged.filter {
                        ServerPresets.split(it).first != ServerPresets.MAIN_ID || it in models
                    }.toSet()
                )
            } else {
                remove(KEY_MODELS_FETCHED_AT)
                remove(KEY_MODELS_FETCHED_URL)
            }
        }
        refresh()
    }

    /**
     * True when the saved model list is older than [maxAgeMs] or came from another server.
     * Providers add and drop models without telling anyone, so the app re-reads the list on
     * its own instead of waiting for the user to press "모델 목록 불러오기".
     */
    fun modelsStale(maxAgeMs: Long): Boolean {
        val at = prefs.getLong(KEY_MODELS_FETCHED_AT, 0L)
        val from = prefs.getString(KEY_MODELS_FETCHED_URL, null)
        val current = readState().baseUrl.trim().trimEnd('/')
        if (at == 0L || from != current) return true
        val age = System.currentTimeMillis() - at
        return age < 0 || age > maxAgeMs
    }

    /** Model the user was last warned about as missing from the server list, to warn once. */
    fun missingModelWarned(): String? = prefs.getString(KEY_MISSING_MODEL_WARNED, null)

    fun setMissingModelWarned(model: String?) {
        prefs.edit {
            if (model == null) remove(KEY_MISSING_MODEL_WARNED) else putString(KEY_MISSING_MODEL_WARNED, model)
        }
    }

    /**
     * A model the server listed but could not answer with ("route unavailable", "not found").
     * Shown with a warning in the pickers until it answers once or the list is refreshed
     * without it.
     */
    fun markModelUnavailable(model: String) {
        if (model.isBlank()) return
        val current = prefs.getStringSet(KEY_UNAVAILABLE_MODELS, null).orEmpty()
        if (model in current) return
        prefs.edit { putStringSet(KEY_UNAVAILABLE_MODELS, current + model) }
        refresh()
    }

    fun markModelWorking(model: String) {
        val current = prefs.getStringSet(KEY_UNAVAILABLE_MODELS, null).orEmpty()
        if (model !in current) return
        prefs.edit { putStringSet(KEY_UNAVAILABLE_MODELS, current - model) }
        refresh()
    }

    /** Adds one call's tokens to this month's total. Called for every AI request. */
    @Synchronized
    override fun recordUsage(usage: TokenUsage) {
        val month = currentMonth()
        val current = readUsage()
        val base = if (current.month == month) current else MonthlyUsage(month, 0L, 0L)
        val updated = base.copy(
            promptTokens = base.promptTokens + usage.promptTokens,
            completionTokens = base.completionTokens + usage.completionTokens
        )
        prefs.edit {
            putString(KEY_USAGE_MONTH, updated.month)
            putLong(KEY_USAGE_IN, updated.promptTokens)
            putLong(KEY_USAGE_OUT, updated.completionTokens)
        }
        _usage.value = updated
    }

    private fun refresh() {
        _state.value = readState()
    }

    /**
     * Decrypts the stored key. If a blob exists but can no longer be decrypted (corrupt,
     * key invalidated/removed) we drop the blob and the Keystore entry so the UI asks the
     * user to re-enter the key instead of retrying forever.
     */
    private fun readApiKey(): String {
        val blob = prefs.getString(KEY_API_KEY_ENC, null) ?: return ""
        val plain = cipher.decrypt(blob)
        if (plain == null) {
            prefs.edit { remove(KEY_API_KEY_ENC) }
            cipher.deleteKey()
            refresh()
            return ""
        }
        return plain
    }

    private fun serverPreferenceKey(serverId: String, suffix: String): String =
        "srv_${serverId}_$suffix"

    private fun readExtraParams(serverId: String): String =
        prefs.getString(serverPreferenceKey(serverId, "extra"), null).orEmpty()

    private fun readPlan(serverId: String): PlanType =
        prefs.getString(serverPreferenceKey(serverId, "plan"), null)
            ?.let { name -> PlanType.entries.firstOrNull { it.name == name } } ?: PlanType.USAGE

    private fun readServerApiType(preset: ServerPreset): ApiType =
        prefs.getString(serverPreferenceKey(preset.id, "type"), null)
            ?.let { name -> ApiType.entries.firstOrNull { it.name == name } }
            ?: preset.apiType

    /** A damaged secondary blob must not delete the Keystore key shared with main. */
    private fun readServerApiKey(serverId: String): String {
        val preferenceKey = serverPreferenceKey(serverId, "key_enc")
        val blob = prefs.getString(preferenceKey, null) ?: return ""
        val plain = cipher.decrypt(blob)
        if (plain == null) {
            prefs.edit { remove(preferenceKey) }
            refresh()
            return ""
        }
        return plain
    }

    private fun readState(): AppSettings {
        val baseUrl = prefs.getString(KEY_BASE_URL, null)?.takeIf { it.isNotBlank() }
            ?: OpenAiCompatibleClient.DEFAULT_BASE_URL
        val model = prefs.getString(KEY_MODEL, null)?.takeIf { it.isNotBlank() }
            ?: OpenAiCompatibleClient.DEFAULT_MODEL
        val (selectedServer, selectedModel) = ServerPresets.split(model)
        // Preserve legacy filtering and suggested defaults for the main server.
        val mainModels = prefs.getString(KEY_KNOWN_MODELS, null)
            ?.split('\n')?.filter { it.isNotBlank() }
            ?.filter {
                (selectedServer == ServerPresets.MAIN_ID && it == selectedModel) ||
                    ModelCatalog.isChatModel(it)
            }
            ?.takeIf { it.isNotEmpty() }
            ?: OpenAiCompatibleClient.SUGGESTED_MODELS
        // Presence checks are deliberately cheap: startup never decrypts API keys.
        val servers = ServerPresets.registered.map { preset ->
            if (preset.id == ServerPresets.MAIN_ID) {
                ServerState(
                    id = preset.id,
                    name = preset.name,
                    baseUrl = baseUrl,
                    apiType = readServerApiType(preset),
                    hasKey = prefs.contains(KEY_API_KEY_ENC),
                    models = mainModels,
                    extraParams = readExtraParams(preset.id),
                    plan = readPlan(preset.id)
                )
            } else {
                ServerState(
                    id = preset.id,
                    name = preset.name,
                    baseUrl = prefs.getString(serverPreferenceKey(preset.id, "url"), null)
                        ?: preset.baseUrl,
                    apiType = readServerApiType(preset),
                    hasKey = prefs.contains(serverPreferenceKey(preset.id, "key_enc")),
                    models = prefs.getString(serverPreferenceKey(preset.id, "models"), null)
                        .orEmpty().split('\n').filter { it.isNotBlank() }.distinct(),
                    extraParams = readExtraParams(preset.id),
                    needsKey = preset.needsKey,
                    plan = readPlan(preset.id)
                )
            }
        }
        val knownModels = mainModels + servers
            .filter { it.id != ServerPresets.MAIN_ID && it.isReady }
            .flatMap { server ->
                server.models.map { ServerPresets.qualify(server.id, it) }
            }
        return AppSettings(
            baseUrl = baseUrl,
            // Cheap presence check: never decrypt during startup.
            hasApiKey = prefs.contains(KEY_API_KEY_ENC),
            model = model,
            customInstructions = prefs.getString(KEY_CUSTOM_INSTRUCTIONS, null).orEmpty(),
            themeMode = prefs.getString(KEY_THEME_MODE, null)
                ?.let { name -> ThemeMode.entries.firstOrNull { it.name == name } }
                ?: ThemeMode.SYSTEM,
            fontScale = prefs.getFloat(KEY_FONT_SCALE, 1f),
            priceInputPerMillion = prefs.takeIf { it.contains(KEY_PRICE_IN) }
                ?.getFloat(KEY_PRICE_IN, 0f)?.toDouble(),
            priceOutputPerMillion = prefs.takeIf { it.contains(KEY_PRICE_OUT) }
                ?.getFloat(KEY_PRICE_OUT, 0f)?.toDouble(),
            knownModels = knownModels,
            unavailableModels = prefs.getStringSet(KEY_UNAVAILABLE_MODELS, null).orEmpty().toSet(),
            autoReadLinks = prefs.getBoolean(KEY_AUTO_READ_LINKS, true),
            readAnswers = prefs.getBoolean(KEY_READ_ANSWERS, false),
            webSearch = prefs.getBoolean(KEY_WEB_SEARCH, true),
            searchProvider = SearchProviderType.fromName(prefs.getString(KEY_SEARCH_PROVIDER, null)),
            appLock = prefs.getBoolean(KEY_APP_LOCK, false),
            agentLevel = prefs.getString(KEY_AGENT_LEVEL, null)
                ?.let { name -> AgentLevel.entries.firstOrNull { it.name == name } }
                ?: AgentLevel.CONTROL,
            agentMaxSteps = prefs.getInt(KEY_AGENT_MAX_STEPS, DEFAULT_AGENT_STEPS),
            agentScreenshots = prefs.getBoolean(KEY_AGENT_SCREENSHOTS, false),
            agentAllowed = prefs.getStringSet(KEY_AGENT_ALLOWED, null).orEmpty().toSet(),
            // Previously hard-coded to emptySet(): the allow-list had nothing to override and
            // a user could never block an extra package beyond the built-in keyword list.
            agentBlocked = prefs.getStringSet(KEY_AGENT_BLOCKED, null).orEmpty().toSet(),
            remoteUrl = prefs.getString(KEY_REMOTE_URL, null).orEmpty(),
            hasRemoteSecret = prefs.contains(KEY_REMOTE_SECRET_ENC),
            remoteCwd = prefs.getString(KEY_REMOTE_CWD, null).orEmpty(),
            remoteMode = prefs.getString(KEY_REMOTE_MODE, null)?.takeIf { it.isNotBlank() } ?: "approve",
            servers = servers,
            routing = RoutingSettings.decode(prefs.getString(KEY_ROUTING, null)),
            apiType = servers.first { it.id == ServerPresets.MAIN_ID }.apiType,
            effort = EffortChoice.fromId(prefs.getString(KEY_EFFORT, null)) ?: EffortChoice.SERVER_DEFAULT,
            maxOutputTokens = prefs.getInt(KEY_MAX_OUTPUT, 0),
            autoContinue = prefs.getBoolean(KEY_AUTO_CONTINUE, true)
        )
    }

    private fun readUsage(): MonthlyUsage {
        val month = currentMonth()
        if (prefs.getString(KEY_USAGE_MONTH, null) != month) return MonthlyUsage(month, 0L, 0L)
        return MonthlyUsage(
            month = month,
            promptTokens = prefs.getLong(KEY_USAGE_IN, 0L),
            completionTokens = prefs.getLong(KEY_USAGE_OUT, 0L)
        )
    }

    private fun currentMonth(): String = SimpleDateFormat("yyyy-MM", Locale.US).format(Date())

    /**
     * Runs the migration/cleanup exactly once. The old encrypted prefs file and its Tink
     * master key are useless now; the user re-enters the key a single time.
     */
    private fun removeLegacyStorageOnce() {
        if (prefs.getBoolean(KEY_LEGACY_REMOVED, false)) return
        runCatching { appContext.deleteSharedPreferences(LEGACY_PREFS_FILE) }
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(LEGACY_MASTER_KEY_ALIAS)) {
                keyStore.deleteEntry(LEGACY_MASTER_KEY_ALIAS)
            }
        }
        prefs.edit { putBoolean(KEY_LEGACY_REMOVED, true) }
    }

    /** UI-safe view of settings: never contains the API key itself. */
    data class AppSettings(
        val baseUrl: String,
        val hasApiKey: Boolean,
        val model: String,
        val customInstructions: String = "",
        val themeMode: ThemeMode = ThemeMode.SYSTEM,
        val fontScale: Float = 1f,
        val priceInputPerMillion: Double? = null,
        val priceOutputPerMillion: Double? = null,
        val knownModels: List<String> = OpenAiCompatibleClient.SUGGESTED_MODELS,
        /** Listed by the server but failed to answer recently; pickers mark these. */
        val unavailableModels: Set<String> = emptySet(),
        /** Fetch web pages for URLs in a sent message and attach their text. */
        val autoReadLinks: Boolean = true,
        /** Reads every finished answer aloud while the chat is open. */
        val readAnswers: Boolean = false,
        /** Let the model ask for web searches; [searchProvider] runs them. */
        val webSearch: Boolean = true,
        val searchProvider: SearchProviderType = SearchProviderType.DUCKDUCKGO,
        /** Ask for fingerprint / face / screen lock when the app is opened. */
        val appLock: Boolean = false,
        /** Phone agent: how far it may go, how many steps, extra screenshot input, allow-list. */
        val agentLevel: AgentLevel = AgentLevel.CONTROL,
        val agentMaxSteps: Int = DEFAULT_AGENT_STEPS,
        val agentScreenshots: Boolean = false,
        val agentAllowed: Set<String> = emptySet(),
        val agentBlocked: Set<String> = emptySet(),
        /** PC goose (Agent Client Protocol) server, e.g. "ws://100.64.0.5:3284/acp". */
        val remoteUrl: String = "",
        val hasRemoteSecret: Boolean = false,
        /** Working directory the remote agent opens. Empty = the app sends ~/goose default. */
        val remoteCwd: String = "",
        /** ACP mode id: auto / approve / smart_approve / chat. */
        val remoteMode: String = "approve",
        val servers: List<ServerState> = emptyList(),
        val apiType: ApiType = ApiType.AUTO,
        /** Reasoning level for threads and tasks that do not choose their own. */
        val effort: EffortChoice = EffortChoice.SERVER_DEFAULT,
        /** Most tokens per request; 0 = chosen by the app. */
        val maxOutputTokens: Int = 0,
        /** Ask for the rest automatically when an answer is cut off. */
        val autoContinue: Boolean = true,
        val routing: RoutingSettings = RoutingSettings()
    ) {
        /** Tokens to request: the thread's own limit, else the app's, where 0 means automatic. */
        fun outputTokens(conversation: Int?): Int =
            (conversation ?: maxOutputTokens).takeIf { it > 0 } ?: AiClient.AUTO_MAX_TOKENS

        val isConfigured: Boolean
            get() {
                if (servers.isEmpty()) {
                    return hasApiKey && baseUrl.isNotBlank() && model.isNotBlank()
                }
                if (model == ServerPresets.AUTO_MODEL) return servers.any { it.isReady }
                val (serverId, wireModel) = ServerPresets.split(model)
                return wireModel.isNotBlank() && servers.any { it.id == serverId && it.isReady }
            }

        val isRemoteConfigured: Boolean
            get() = remoteUrl.isNotBlank() && hasRemoteSecret

        /** Cost in USD for the given tokens, or null when no price is set. */
        fun costUsd(promptTokens: Long, completionTokens: Long): Double? {
            if (priceInputPerMillion == null && priceOutputPerMillion == null) return null
            return (promptTokens * (priceInputPerMillion ?: 0.0) +
                completionTokens * (priceOutputPerMillion ?: 0.0)) / 1_000_000.0
        }
    }

    data class MonthlyUsage(val month: String, val promptTokens: Long, val completionTokens: Long)

    enum class ThemeMode { SYSTEM, LIGHT, DARK }

    companion object {
        const val MIN_FONT_SCALE = 0.85f
        const val MAX_FONT_SCALE = 1.4f
        const val MIN_AGENT_STEPS = 5
        const val MAX_AGENT_STEPS = 40
        const val DEFAULT_AGENT_STEPS = 25
        const val MIN_OUTPUT_TOKENS = 256
        const val MAX_OUTPUT_TOKENS = 1_000_000

        /** Blank is "no extra fields"; anything else must be one JSON object. */
        fun parseExtraParams(text: String): Result<JsonObject?> {
            if (text.isBlank()) return Result.success(null)
            val parsed = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                ?: return Result.failure(
                    IllegalArgumentException("추가 매개변수는 {\"top_p\": 0.9} 같은 JSON 형식이어야 합니다.")
                )
            return Result.success(parsed)
        }

        private const val CAPABILITY_TTL_MS = 7L * 24 * 60 * 60 * 1000
        private const val CAP_OUT = "cap_out_"
        private const val CAP_EFFORT = "cap_effort_"
        private const val KEY_EFFORT = "reasoning_effort"
        private const val KEY_MAX_OUTPUT = "max_output_tokens"
        private const val KEY_AUTO_CONTINUE = "auto_continue"

        private const val KEY_CUSTOM_SERVERS = "custom_servers"
        private const val KEY_ROUTING = "routing"

        private const val PREFS_FILE = "dsk_settings"
        private const val KEY_BASE_URL = "provider_base_url"
        private const val KEY_API_KEY_ENC = "provider_api_key_enc"
        private const val KEY_MODEL = "provider_model"
        private const val KEY_LEGACY_REMOVED = "legacy_prefs_removed"
        private const val KEY_CUSTOM_INSTRUCTIONS = "custom_instructions"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_FONT_SCALE = "font_scale"
        private const val KEY_PRICE_IN = "price_input_per_million"
        private const val KEY_PRICE_OUT = "price_output_per_million"
        private const val KEY_KNOWN_MODELS = "known_models"
        private const val KEY_MODELS_FETCHED_AT = "known_models_fetched_at"
        private const val KEY_MODELS_FETCHED_URL = "known_models_fetched_url"
        private const val KEY_UNAVAILABLE_MODELS = "unavailable_models"
        private const val KEY_MISSING_MODEL_WARNED = "missing_model_warned"
        private const val KEY_AUTO_READ_LINKS = "auto_read_links"
        private const val KEY_READ_ANSWERS = "read_answers"
        private const val KEY_WEB_SEARCH = "web_search"
        private const val KEY_SEARCH_PROVIDER = "search_provider"
        private const val KEY_APP_LOCK = "app_lock"
        private const val KEY_AGENT_LEVEL = "agent_level"
        private const val KEY_AGENT_MAX_STEPS = "agent_max_steps"
        private const val KEY_AGENT_SCREENSHOTS = "agent_screenshots"
        private const val KEY_AGENT_ALLOWED = "agent_allowed"
        private const val KEY_AGENT_BLOCKED = "agent_blocked"
        private const val KEY_REMOTE_URL = "remote_goose_url"
        private const val KEY_REMOTE_SECRET_ENC = "remote_goose_secret_enc"
        private const val KEY_REMOTE_CWD = "remote_goose_cwd"
        private const val KEY_REMOTE_MODE = "remote_goose_mode"
        private const val KEY_REMOTE_KNOWN = "remote_goose_known_pcs"
        private const val KEY_USAGE_MONTH = "usage_month"
        private const val KEY_USAGE_IN = "usage_prompt_tokens"
        private const val KEY_USAGE_OUT = "usage_completion_tokens"

        private const val LEGACY_PREFS_FILE = "dsk_secure_prefs"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val LEGACY_MASTER_KEY_ALIAS = "_androidx_security_master_key_"
        private const val REMOTE_KEY_ALIAS = "dsk_remote_secret"
    }
}
