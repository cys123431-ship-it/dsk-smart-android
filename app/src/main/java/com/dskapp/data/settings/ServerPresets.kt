package com.dskapp.data.settings

import com.dskapp.data.ai.ApiType
import kotlinx.serialization.Serializable

/** How a server charges, so flat-rate and free servers do not add up to a made-up cost. */
enum class PlanType(val label: String) {
    USAGE("쓴 만큼 냄"),
    FLAT("정액제·무제한"),
    FREE("무료")
}

/** A server the user added. [id] starts with [ServerPresets.CUSTOM_PREFIX]. */
@Serializable
data class CustomServer(val id: String, val name: String, val needsKey: Boolean = true)

data class ServerPreset(
    val id: String,
    val name: String,
    val baseUrl: String,
    val apiType: ApiType,
    val keyHint: String,
    /** False for local servers such as Ollama that take no key. */
    val needsKey: Boolean = true
)

/** UI-safe server state. Model IDs are unqualified; API key values are never included. */
data class ServerState(
    val id: String,
    val name: String,
    val baseUrl: String,
    val apiType: ApiType,
    val hasKey: Boolean,
    val models: List<String>,
    /** Extra JSON fields the user adds to every request; blank when none. */
    val extraParams: String = "",
    val needsKey: Boolean = true,
    val plan: PlanType = PlanType.USAGE
) {
    /** Can be asked: an address is set, and a key unless the server needs none. */
    val isReady: Boolean get() = baseUrl.isNotBlank() && (hasKey || !needsKey)
}

object ServerPresets {
    const val MAIN_ID = "main"
    const val CUSTOM_PREFIX = "my-"

    /** Model key that lets the app choose a model for each question. */
    const val AUTO_MODEL = "@auto"

    val ALL: List<ServerPreset> = listOf(
        ServerPreset(MAIN_ID, "기본 서버", "", ApiType.AUTO, "rv_..."),
        ServerPreset(
            "superlinked",
            "Superlinked",
            "https://api.superlinked.com/v1",
            ApiType.CHAT,
            "API 키"
        ),
        ServerPreset(
            "freegg",
            "freegg",
            "https://freegg.app/v1",
            ApiType.RESPONSES,
            "API 키"
        ),
        ServerPreset(
            "omni",
            "Omni",
            "https://sub.omniai.cc/v1",
            ApiType.RESPONSES,
            "API 키"
        )
    )

    /** Servers the user added; kept up to date by SettingsRepository. */
    @Volatile
    var custom: List<ServerPreset> = emptyList()

    val registered: List<ServerPreset> get() = ALL + custom

    fun preset(id: String): ServerPreset? = registered.firstOrNull { it.id == id }

    /** Main IDs retain their legacy representation. */
    fun qualify(serverId: String, model: String): String =
        if (serverId == MAIN_ID) model else "@$serverId/$model"

    /** Recognizes only registered server prefixes and preserves the entire remaining ID. */
    fun split(modelKey: String): Pair<String, String> {
        if (!modelKey.startsWith("@")) return MAIN_ID to modelKey
        val separator = modelKey.indexOf('/', startIndex = 1)
        if (separator <= 1) return MAIN_ID to modelKey
        val serverId = modelKey.substring(1, separator)
        // A removed server keeps its prefix: its models must not be sent to the main server.
        if (preset(serverId) == null && !serverId.startsWith(CUSTOM_PREFIX)) return MAIN_ID to modelKey
        return serverId to modelKey.substring(separator + 1)
    }

    /** Just the model's own name, for narrow places. */
    fun shortName(modelKey: String): String =
        if (modelKey == AUTO_MODEL) "자동 선택" else modelKey.substringAfterLast('/')

    fun display(modelKey: String): String {
        if (modelKey == AUTO_MODEL) return "자동 선택"
        val (serverId, model) = split(modelKey)
        return if (serverId == MAIN_ID) {
            model
        } else {
            "[${preset(serverId)?.name ?: "지운 서버"}] $model"
        }
    }
}
