package com.dskapp.data.ai

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Everything known about the models of each registered server, in one JSON file per server.
 * Keys of [models] are server ids; picture and speech models are kept too, not only chat ones.
 */
class ModelInfoStore(private val dir: File) {

    @Serializable
    private data class Saved(val at: Long, val models: List<ModelInfo>)

    private val json = Json { ignoreUnknownKeys = true }
    private val _models = MutableStateFlow(load())
    val models: StateFlow<Map<String, List<ModelInfo>>> = _models.asStateFlow()

    fun of(serverId: String): List<ModelInfo> = _models.value[serverId].orEmpty()

    fun find(serverId: String, model: String): ModelInfo? = of(serverId).firstOrNull { it.id == model }

    /** Replaces a server's list; test results of models that are still there stay. */
    @Synchronized
    fun save(serverId: String, models: List<ModelInfo>, now: Long = System.currentTimeMillis()) {
        val before = of(serverId).associateBy { it.id }
        put(serverId, models.map { it.copy(tested = before[it.id]?.tested.orEmpty() + it.tested) }, now)
    }

    @Synchronized
    fun saveTest(serverId: String, model: String, capability: Capability, works: Boolean) {
        val current = of(serverId)
        val known = current.firstOrNull { it.id == model } ?: ModelInfo(model, ModelInspector.capsFromName(model))
        val updated = known.copy(tested = known.tested + (capability to works))
        put(serverId, current.filterNot { it.id == model } + updated, System.currentTimeMillis())
    }

    @Synchronized
    fun remove(serverId: String) {
        file(serverId).delete()
        _models.value = _models.value - serverId
    }

    private fun put(serverId: String, models: List<ModelInfo>, at: Long) {
        _models.value = _models.value + (serverId to models)
        runCatching {
            dir.mkdirs()
            val temp = File(dir, "$serverId.tmp")
            temp.writeText(json.encodeToString(Saved.serializer(), Saved(at, models)))
            if (!temp.renameTo(file(serverId))) {
                file(serverId).delete()
                temp.renameTo(file(serverId))
            }
        }
    }

    private fun load(): Map<String, List<ModelInfo>> =
        dir.listFiles { file -> file.extension == "json" }.orEmpty().mapNotNull { file ->
            runCatching {
                file.nameWithoutExtension to json.decodeFromString(Saved.serializer(), file.readText()).models
            }.getOrNull()
        }.toMap()

    private fun file(serverId: String) = File(dir, "$serverId.json")
}
