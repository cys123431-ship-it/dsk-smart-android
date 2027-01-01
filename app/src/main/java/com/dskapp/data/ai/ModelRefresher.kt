package com.dskapp.data.ai

import com.dskapp.data.settings.ServerPresets
import com.dskapp.data.settings.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Keeps configured servers' saved model lists fresh without requiring a manual reload.
 * Missing-model warnings refer only to the server owning the current default model.
 */
class ModelRefresher(
    private val settings: SettingsRepository,
    private val aiClient: AiClient
) {
    private val mutex = Mutex()

    private fun hasStaleServer(maxAgeMs: Long): Boolean =
        settings.state.value.servers.any {
            it.isReady && settings.serverModelsStale(it.id, maxAgeMs)
        }

    /**
     * Returns the default model key the first time it is missing from its server's list.
     * Failures and servers without a model list are ignored.
     */
    suspend fun refreshIfStale(maxAgeMs: Long): String? {
        if (!hasStaleServer(maxAgeMs)) return null
        return mutex.withLock {
            if (!hasStaleServer(maxAgeMs)) return@withLock null
            val servers = settings.state.value.servers
            var warning: String? = null

            // Preset order keeps legacy main-server processing first.
            for (server in servers) {
                if (!server.isReady ||
                    !settings.serverModelsStale(server.id, maxAgeMs)
                ) {
                    continue
                }

                val config = settings.serverConfig(server.id)
                if (!config.isReachable) continue
                val listing = aiClient.listModelsFor(config).getOrNull() ?: continue
                if (listing.all.isEmpty()) continue

                val current = settings.state.value
                val latestServer = current.servers.firstOrNull { it.id == server.id } ?: continue
                // Do not save an in-flight result after the server configuration changes.
                if (!latestServer.isReady || latestServer.baseUrl != config.baseUrl ||
                    latestServer.apiType != config.apiType || settings.serverConfig(server.id).apiKey != config.apiKey
                ) {
                    continue
                }

                val (selectedServer, selectedModel) = ServerPresets.split(current.model)
                val models = if (server.id == ServerPresets.MAIN_ID) {
                    keep(
                        listing,
                        if (selectedServer == ServerPresets.MAIN_ID) selectedModel else ""
                    )
                } else {
                    listing.chat
                }
                settings.saveServerModels(server.id, models, fetchedFrom = config.baseUrl)
                saveInfo(server.id, listing)

                if (selectedServer != server.id) continue
                val missing = selectedModel.isNotBlank() && selectedModel !in listing.all
                when {
                    !missing -> settings.setMissingModelWarned(null)
                    settings.missingModelWarned() == current.model -> Unit
                    else -> {
                        settings.setMissingModelWarned(current.model)
                        warning = current.model
                    }
                }
            }
            warning
        }
    }

    private var catalogue: Map<String, ModelInfo> = emptyMap()
    private var catalogueAt = 0L

    /**
     * Stores what each model can do. Many servers list bare ids; for those the public
     * catalogue fills in input types and limits. The request carries no key and no model name.
     */
    suspend fun saveInfo(serverId: String, listing: ModelListing) {
        val infos = listing.infos
        val open = infos.any { it.source == InfoSource.NAME || it.contextTokens == null }
        if (open && System.currentTimeMillis() - catalogueAt > ON_START_MAX_AGE_MS) {
            loadCatalogue()?.let {
                catalogue = it
                catalogueAt = System.currentTimeMillis()
            }
        }
        // Without the catalogue, what it taught earlier is better than a guess from the name.
        val before = settings.modelInfo.of(serverId).associateBy { it.id }
        settings.modelInfo.save(
            serverId,
            infos.map { info ->
                if (catalogue.isNotEmpty()) {
                    ModelInspector.enrich(info, catalogue)
                } else {
                    before[info.id]?.takeIf { it.source == InfoSource.PUBLIC && info.source == InfoSource.NAME } ?: info
                }
            }
        )
    }

    private suspend fun loadCatalogue(): Map<String, ModelInfo>? = withContext(Dispatchers.IO) {
        runCatching {
            aiClient.testHttpClient().newCall(Request.Builder().url(CATALOGUE_URL).build()).execute().use { response ->
                if (!response.isSuccessful) return@use null
                ModelInspector.catalogue(ModelCatalog.parse(response.body?.string().orEmpty()))
            }
        }.getOrNull()
    }

    companion object {
        const val CATALOGUE_URL = "https://openrouter.ai/api/v1/models"
        const val ON_START_MAX_AGE_MS = 6 * 60 * 60 * 1000L
        const val ON_PICKER_MAX_AGE_MS = 10 * 60 * 1000L

        /** Chat models, plus the chosen main model when listed under another kind. */
        fun keep(listing: ModelListing, chosen: String): List<String> =
            if (chosen.isNotBlank() && chosen in listing.all && chosen !in listing.chat) {
                (listing.chat + chosen).sortedWith(String.CASE_INSENSITIVE_ORDER)
            } else {
                listing.chat
            }

        fun missingMessage(model: String): String =
            "기본 모델 '${ServerPresets.display(model)}'이(가) AI 서버의 모델 목록에서 빠졌습니다. " +
                "설정에서 다른 모델을 골라 주세요."
    }
}
