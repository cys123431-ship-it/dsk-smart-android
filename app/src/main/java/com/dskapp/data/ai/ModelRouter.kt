package com.dskapp.data.ai

import com.dskapp.data.settings.AutoPreference
import com.dskapp.data.usage.UsageSummary

/** Picks a model for "자동 선택" and for features the chosen model lacks. No I/O. */
object ModelRouter {

    class Candidate(
        val key: String,
        val info: ModelInfo?,
        /** Recent requests to this model; null when it was never used. */
        val stats: UsageSummary? = null,
        /** USD per one million tokens, in and out averaged; null when unknown. */
        val price: Double? = null
    )

    /** What a conversation needs, read from the messages themselves. */
    fun needs(messages: List<AiMessage>): Set<Capability> = buildSet {
        add(Capability.CHAT)
        if (messages.any { it.images.isNotEmpty() }) add(Capability.VISION)
    }

    /** A rough size: Korean runs at about one token per 1.5 characters, English at 4. */
    fun estimateTokens(text: String): Int {
        val wide = text.count { it.code >= 0x1100 }
        return (wide / 1.5 + (text.length - wide) / 4.0).toInt()
    }

    fun estimateTokens(messages: List<AiMessage>): Int =
        messages.sumOf { estimateTokens(it.text) + it.images.size * TOKENS_PER_IMAGE }

    /** True when it is known, not merely guessed from the name, that [info] lacks [capability]. */
    fun surelyLacks(info: ModelInfo?, capability: Capability): Boolean =
        info != null && !info.can(capability) && info.sourceOf(capability) != InfoSource.NAME

    /** Best first. Models that cannot do what is needed, or are too small for it, are left out. */
    fun rank(
        candidates: List<Candidate>,
        needs: Set<Capability>,
        inputTokens: Int,
        preference: AutoPreference
    ): List<Candidate> = candidates
        .filter { candidate ->
            val info = candidate.info
            needs.all { info?.can(it) ?: (it == Capability.CHAT) } &&
                (info?.contextTokens?.let { it > inputTokens + MIN_ANSWER_TOKENS } ?: true)
        }
        .sortedByDescending { score(it, preference) }

    private fun score(candidate: Candidate, preference: AutoPreference): Double {
        // Unknown values sit in the middle, so a new model is neither favoured nor shut out.
        val quality = candidate.info?.quality?.let { it / 70.0 }?.coerceAtMost(1.0) ?: 0.5
        val stats = candidate.stats?.takeIf { it.requests >= MIN_SAMPLES }
        val stable = stats?.successRate ?: 0.8
        val speed = stats?.medianFirstTokenMs?.let { 1.0 / (1.0 + it / 4000.0) } ?: 0.5
        val cheap = candidate.price?.let { 1.0 / (1.0 + it / 2.0) } ?: 0.5
        val weights = when (preference) {
            AutoPreference.BALANCED -> Weights(0.35, 0.25, 0.15, 0.25)
            AutoPreference.QUALITY -> Weights(0.75, 0.05, 0.05, 0.15)
            AutoPreference.SPEED -> Weights(0.1, 0.65, 0.05, 0.2)
            AutoPreference.COST -> Weights(0.1, 0.05, 0.7, 0.15)
            AutoPreference.STABILITY -> Weights(0.1, 0.05, 0.05, 0.8)
        }
        return quality * weights.quality + speed * weights.speed + cheap * weights.cost + stable * weights.stability
    }

    private class Weights(val quality: Double, val speed: Double, val cost: Double, val stability: Double)

    private const val TOKENS_PER_IMAGE = 1100
    private const val MIN_ANSWER_TOKENS = 1024
    private const val MIN_SAMPLES = 3
}
