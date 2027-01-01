package com.dskapp.data.settings

import com.dskapp.data.ai.Capability
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What "자동 선택" looks at first. */
@Serializable
enum class AutoPreference(val label: String) {
    BALANCED("골고루"),
    QUALITY("품질"),
    SPEED("속도"),
    COST("비용"),
    STABILITY("안정성")
}

/** USD per one million tokens, typed by the user for one model. */
@Serializable
data class ModelPrice(val input: Double, val output: Double)

/** Which model answers: favourites, stand-ins, per-feature choices, prices and the budget. */
@Serializable
data class RoutingSettings(
    val favorites: List<String> = emptyList(),
    /** Newest first. */
    val recents: List<String> = emptyList(),
    /**
     * Models the user allowed to answer when the chosen one fails, in this order. Empty means
     * never: switching sends the conversation to another company's server.
     */
    val fallbacks: List<String> = emptyList(),
    /** Model key per [Capability] name, e.g. the one that looks at pictures. */
    val byCapability: Map<String, String> = emptyMap(),
    val autoPreference: AutoPreference = AutoPreference.BALANCED,
    val prices: Map<String, ModelPrice> = emptyMap(),
    val monthlyBudgetUsd: Double? = null,
    /** Refuse to send past the limit; otherwise only warn. */
    val stopAtBudget: Boolean = false
) {
    fun modelFor(capability: Capability): String? = byCapability[capability.name]

    fun withModel(capability: Capability, model: String?): RoutingSettings = copy(
        byCapability = if (model == null) byCapability - capability.name else byCapability + (capability.name to model)
    )

    fun toggleFavorite(model: String): RoutingSettings =
        copy(favorites = if (model in favorites) favorites - model else favorites + model)

    fun used(model: String): RoutingSettings =
        if (recents.firstOrNull() == model) this else copy(recents = (listOf(model) + (recents - model)).take(MAX_RECENTS))

    /** Drops everything that points at a removed server. */
    fun without(serverId: String): RoutingSettings {
        fun gone(key: String) = ServerPresets.split(key).first == serverId
        return copy(
            favorites = favorites.filterNot(::gone),
            recents = recents.filterNot(::gone),
            fallbacks = fallbacks.filterNot(::gone),
            byCapability = byCapability.filterValues { !gone(it) },
            prices = prices.filterKeys { !gone(it) }
        )
    }

    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        private const val MAX_RECENTS = 8
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            coerceInputValues = true
        }

        fun decode(text: String?): RoutingSettings =
            text?.let { runCatching { json.decodeFromString(serializer(), it) }.getOrNull() } ?: RoutingSettings()
    }
}
