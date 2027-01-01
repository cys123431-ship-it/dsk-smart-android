package com.dskapp.data.settings

import com.dskapp.data.ai.ApiType

data class ServerPreset(
    val id: String,
    val name: String,
    val baseUrl: String,
    val apiType: ApiType,
    val keyHint: String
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
    val extraParams: String = ""
)

object ServerPresets {
    const val MAIN_ID = "main"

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

    fun preset(id: String): ServerPreset? = ALL.firstOrNull { it.id == id }

    /** Main IDs retain their legacy representation. */
    fun qualify(serverId: String, model: String): String =
        if (serverId == MAIN_ID) model else "@$serverId/$model"

    /** Recognizes only registered server prefixes and preserves the entire remaining ID. */
    fun split(modelKey: String): Pair<String, String> {
        if (!modelKey.startsWith("@")) return MAIN_ID to modelKey
        val separator = modelKey.indexOf('/', startIndex = 1)
        if (separator <= 1) return MAIN_ID to modelKey
        val serverId = modelKey.substring(1, separator)
        if (preset(serverId) == null) return MAIN_ID to modelKey
        return serverId to modelKey.substring(separator + 1)
    }

    fun display(modelKey: String): String {
        val (serverId, model) = split(modelKey)
        return if (serverId == MAIN_ID) {
            model
        } else {
            "[${preset(serverId)?.name ?: serverId}] $model"
        }
    }
}
