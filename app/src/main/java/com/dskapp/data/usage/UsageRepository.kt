package com.dskapp.data.usage

import com.dskapp.data.ai.AiError
import com.dskapp.data.ai.Capability
import com.dskapp.data.ai.ModelInfo
import com.dskapp.data.ai.ModelRouter
import com.dskapp.data.ai.RoutedAiClient
import com.dskapp.data.ai.TokenUsage
import com.dskapp.data.ai.averagePrice
import com.dskapp.data.ai.forModel
import com.dskapp.data.settings.AutoPreference
import com.dskapp.data.settings.PlanType
import com.dskapp.data.settings.ServerPresets
import com.dskapp.data.settings.SettingsRepository
import kotlinx.coroutines.flow.Flow

/** The usage log, the monthly budget, and what [RoutedAiClient] needs to choose a model. */
class UsageRepository(
    private val dao: UsageDao,
    private val settings: SettingsRepository,
    private val now: () -> Long = System::currentTimeMillis
) : RoutedAiClient.Environment {

    fun observeSince(since: Long): Flow<List<UsageEntry>> = dao.observeSince(since)

    suspend fun monthCost(): Double = dao.costSince(UsageStats.monthStart(now()))

    /** Older rows only slow the statistics down. */
    suspend fun trim() = dao.deleteBefore(now() - KEEP_MS)

    /** "이번 달 비용이 …" once the limit is near or passed, else null. */
    suspend fun budgetWarning(): String? {
        val limit = settings.state.value.routing.monthlyBudgetUsd?.takeIf { it > 0 } ?: return null
        val spent = monthCost()
        if (spent < limit * WARN_AT) return null
        return String.format(java.util.Locale.US, "이번 달 예상 비용이 한도의 %.0f%%입니다 ($%.2f / $%.2f).", spent / limit * 100, spent, limit)
    }

    /** The last 30 days of one model; "자동 선택" has no numbers of its own. */
    suspend fun recent(modelKey: String): UsageSummary? =
        UsageStats.byModel(dao.since(now() - RECENT_MS).filter { it.model == modelKey }).firstOrNull()

    override val defaultModel: String get() = settings.state.value.model

    override suspend fun candidates(): List<ModelRouter.Candidate> {
        val current = settings.state.value
        val stats = UsageStats.byModel(dao.since(now() - RECENT_MS))
        // Favourites, when there are any, are the user's own short list.
        val keys = current.routing.favorites.filter { it in current.knownModels }.ifEmpty { current.knownModels }
        return keys.filterNot { it in current.unavailableModels }
            .filter { key ->
                val serverId = ServerPresets.split(key).first
                current.servers.any { it.id == serverId && it.isReady }
            }
            .map { key -> ModelRouter.Candidate(key, infoOf(key), stats.forModel(key), priceOf(key)) }
    }

    private fun priceOf(key: String): Double? {
        val current = settings.state.value
        val server = current.servers.firstOrNull { it.id == ServerPresets.split(key).first }
        if (server != null && server.plan != PlanType.USAGE) return 0.0
        current.routing.prices[key]?.let { return averagePrice(it.input, it.output) }
        val info = infoOf(key)
        return averagePrice(info?.priceIn, info?.priceOut)
    }

    override fun preference(): AutoPreference = settings.state.value.routing.autoPreference

    override fun fallbacks(): List<String> = settings.state.value.routing.fallbacks

    override fun modelFor(capability: Capability): String? = settings.state.value.routing.modelFor(capability)

    override fun infoOf(modelKey: String): ModelInfo? = settings.infoOf(modelKey)

    override fun costOf(modelKey: String, usage: TokenUsage): Double? =
        settings.costOf(modelKey, usage.promptTokens.toLong(), usage.completionTokens.toLong())

    override suspend fun overBudget(): AiError.OverBudget? {
        val routing = settings.state.value.routing
        val limit = routing.monthlyBudgetUsd?.takeIf { routing.stopAtBudget } ?: return null
        val spent = runCatching { monthCost() }.getOrDefault(0.0)
        return if (spent >= limit) AiError.OverBudget(spent, limit) else null
    }

    /** A full disk must not turn a finished answer into an error. */
    override suspend fun log(entry: UsageEntry) {
        runCatching { dao.insert(entry) }
    }

    private companion object {
        const val WARN_AT = 0.8
        const val RECENT_MS = 30L * 24 * 60 * 60 * 1000
        const val KEEP_MS = 400L * 24 * 60 * 60 * 1000
    }
}
