package com.dskapp.data.ai

import com.dskapp.data.settings.ServerPresets
import com.dskapp.data.usage.UsageEntry
import com.dskapp.data.usage.UsageSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow

/**
 * Sits in front of [OpenAiCompatibleClient] and decides which model answers: resolves
 * "자동 선택", hands pictures to a model that can see them, and when a server fails before
 * any text arrived asks the next model the user allowed. Every request ends up in the usage log.
 */
class RoutedAiClient(
    private val delegate: AiClient,
    private val env: Environment
) : AiClient by delegate {

    /** What routing needs to know; the app's settings and usage log implement it. */
    interface Environment {
        val defaultModel: String

        /** Models "자동 선택" may use. */
        suspend fun candidates(): List<ModelRouter.Candidate>
        fun preference(): com.dskapp.data.settings.AutoPreference
        fun fallbacks(): List<String>
        fun modelFor(capability: Capability): String?
        fun infoOf(modelKey: String): ModelInfo?
        fun costOf(modelKey: String, usage: TokenUsage): Double?

        /** Set when the user's monthly limit is reached and nothing more may be sent. */
        suspend fun overBudget(): AiError.OverBudget?
        suspend fun log(entry: UsageEntry)
    }

    override suspend fun complete(
        systemPrompt: String,
        messages: List<AiMessage>,
        maxTokens: Int,
        model: String?,
        options: RequestOptions
    ): AiResult {
        env.overBudget()?.let { return AiResult.Failure(it) }
        val plan = plan(model, systemPrompt, messages, options)
        var result: AiResult = AiResult.Failure(noModel(messages))
        for ((index, key) in plan.withIndex()) {
            val startedAt = System.currentTimeMillis()
            result = delegate.complete(systemPrompt, messages, maxTokens, key, options)
            val success = result as? AiResult.Success
            val error = (result as? AiResult.Failure)?.error
            log(key, options, startedAt, null, success?.usage, error)
            if (success != null) {
                return if (key == (model ?: env.defaultModel)) {
                    success
                } else {
                    success.copy(report = (success.report ?: StreamReport(StopReason.COMPLETE)).copy(answeredBy = key))
                }
            }
            if (index == plan.lastIndex || error == null || !canSwitch(error) || env.overBudget() != null) return result
        }
        return result
    }

    override fun stream(
        systemPrompt: String,
        messages: List<AiMessage>,
        maxTokens: Int,
        model: String?,
        options: RequestOptions,
        onText: (String) -> Unit,
        onError: (AiError) -> Unit,
        onUsage: (TokenUsage) -> Unit,
        onReasoning: (String) -> Unit,
        onTruncated: () -> Unit,
        onEnd: (StreamReport) -> Unit
    ): Flow<Unit> = flow {
        env.overBudget()?.let {
            onError(it)
            return@flow
        }
        val plan = plan(model, systemPrompt, messages, options)
        if (plan.isEmpty()) onError(noModel(messages))
        for ((index, key) in plan.withIndex()) {
            val startedAt = System.currentTimeMillis()
            var firstAt: Long? = null
            var failure: AiError? = null
            var used: TokenUsage? = null
            fun mark() {
                if (firstAt == null) firstAt = System.currentTimeMillis()
            }
            try {
                delegate.stream(
                    systemPrompt = systemPrompt,
                    messages = messages,
                    maxTokens = maxTokens,
                    model = key,
                    options = options,
                    onText = {
                        mark()
                        onText(it)
                    },
                    onError = { failure = it },
                    onUsage = {
                        used = it
                        onUsage(it)
                    },
                    onReasoning = {
                        mark()
                        onReasoning(it)
                    },
                    onTruncated = onTruncated,
                    onEnd = { end -> onEnd(if (key == (model ?: env.defaultModel)) end else end.copy(answeredBy = key)) }
                ).collect()
            } finally {
                // Also when the user pressed stop: what was sent still counts.
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    log(key, options, startedAt, firstAt?.minus(startedAt), used, failure)
                }
            }
            val error = failure ?: return@flow
            // Text already on screen belongs to this model; another one would start over.
            if (firstAt != null || index == plan.lastIndex || !canSwitch(error) || env.overBudget() != null) {
                onError(error)
                return@flow
            }
        }
    }

    private fun noModel(messages: List<AiMessage>): AiError = AiError.Unexpected(
        if (Capability.VISION in ModelRouter.needs(messages)) {
            "등록한 모델 가운데 이미지를 볼 수 있는 모델을 찾지 못했습니다. 대화 위쪽에서 모델을 직접 골라 주세요."
        } else {
            "자동으로 고를 수 있는 모델이 없습니다. 설정에서 모델 목록을 불러오거나 모델을 직접 골라 주세요."
        }
    )

    /** Models to ask, in order. Empty only when "자동 선택" finds none that fits. */
    private suspend fun plan(
        model: String?,
        systemPrompt: String,
        messages: List<AiMessage>,
        options: RequestOptions
    ): List<String> {
        val asked = model ?: env.defaultModel
        val needs = ModelRouter.needs(messages)
        if (asked == ServerPresets.AUTO_MODEL) {
            val size = ModelRouter.estimateTokens(messages) + ModelRouter.estimateTokens(systemPrompt)
            val ranked = ModelRouter.rank(env.candidates(), needs, size, env.preference())
            // Everything ranked is the user's own choice of servers, so the next best may step in.
            return ranked.map { it.key }.take(MAX_AUTO_TRIES)
        }
        if (!options.allowFallback) return listOf(asked)
        val first = if (Capability.VISION in needs && ModelRouter.surelyLacks(env.infoOf(asked), Capability.VISION)) {
            env.modelFor(Capability.VISION) ?: asked
        } else {
            asked
        }
        val standIns = env.fallbacks().filter { key ->
            key != first && needs.none { ModelRouter.surelyLacks(env.infoOf(key), it) }
        }
        return (listOf(first) + standIns).distinct()
    }

    /** Faults of the server or the account; a question the model refused would fail anywhere. */
    private fun canSwitch(error: AiError): Boolean = when (error) {
        is AiError.Network, is AiError.RateLimited, is AiError.Unauthorized,
        is AiError.ModelUnavailable, AiError.NotConfigured -> true
        is AiError.Provider -> error.status >= 500 || error.status == 402 || error.status == 408
        is AiError.Unexpected, is AiError.OverBudget -> false
    }

    private suspend fun log(
        key: String,
        options: RequestOptions,
        startedAt: Long,
        firstTokenMs: Long?,
        usage: TokenUsage?,
        error: AiError?
    ) {
        if (error is AiError.NotConfigured) return
        env.log(
            UsageEntry(
                at = startedAt,
                model = key,
                feature = options.feature,
                promptTokens = usage?.promptTokens ?: 0,
                completionTokens = usage?.completionTokens ?: 0,
                costUsd = usage?.let { env.costOf(key, it) },
                durationMs = System.currentTimeMillis() - startedAt,
                firstTokenMs = firstTokenMs,
                ok = error == null,
                error = error?.let(::kindOf)
            )
        )
    }

    private fun kindOf(error: AiError): String = when (error) {
        is AiError.Provider -> "HTTP ${error.status}"
        else -> error::class.simpleName ?: "Error"
    }

    private companion object {
        const val MAX_AUTO_TRIES = 3
    }
}

/** Average of the in and out price, the single number models are compared by. */
fun averagePrice(input: Double?, output: Double?): Double? =
    listOfNotNull(input, output).takeIf { it.isNotEmpty() }?.average()

/** Statistics of one model by key, as [ModelRouter.Candidate] expects them. */
fun List<UsageSummary>.forModel(key: String): UsageSummary? = firstOrNull { it.key == key }
