package com.dskapp.data.ai

import com.dskapp.data.settings.AutoPreference
import com.dskapp.data.usage.UsageSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelRouterTest {

    @Test
    fun `rank keeps only models that satisfy every needed capability`() {
        val candidates = listOf(
            candidate("chat", caps = setOf(Capability.CHAT)),
            candidate("seer", caps = setOf(Capability.CHAT, Capability.VISION)),
            candidate("pictures-only", caps = setOf(Capability.VISION))
        )

        val ranked = ModelRouter.rank(
            candidates = candidates,
            needs = setOf(Capability.CHAT, Capability.VISION),
            inputTokens = 0,
            preference = AutoPreference.BALANCED
        )

        assertEquals(listOf("seer"), ranked.map { it.key })
    }

    @Test
    fun `rank drops a model whose context leaves no room for an answer`() {
        val candidates = listOf(
            candidate("too-small", contextTokens = 1_124),
            candidate("large", contextTokens = 1_125),
            candidate("unknown-size", contextTokens = null)
        )

        val ranked = ModelRouter.rank(
            candidates = candidates,
            needs = setOf(Capability.CHAT),
            inputTokens = 100,
            preference = AutoPreference.BALANCED
        )

        assertEquals(setOf("large", "unknown-size"), ranked.map { it.key }.toSet())
    }

    @Test
    fun `each preference puts its expected winner first`() {
        val balanced = candidate(
            "balanced",
            stats = stats("balanced", failures = 1, firstTokenMs = 2_000),
            price = 1.0
        )
        val lopsided = candidate(
            "lopsided",
            quality = 100,
            stats = stats("lopsided", failures = 5, firstTokenMs = 60_000),
            price = 100.0
        )
        assertEquals(
            "balanced",
            winner(AutoPreference.BALANCED, lopsided, balanced)
        )

        assertEquals(
            "high-quality",
            winner(
                AutoPreference.QUALITY,
                candidate("low-quality", quality = 10),
                candidate("high-quality", quality = 100)
            )
        )

        assertEquals(
            "fast",
            winner(
                AutoPreference.SPEED,
                candidate("slow", stats = stats("slow", firstTokenMs = 40_000)),
                candidate("fast", stats = stats("fast", firstTokenMs = 0))
            )
        )

        assertEquals(
            "cheap",
            winner(
                AutoPreference.COST,
                candidate("expensive", price = 100.0),
                candidate("cheap", price = 0.0)
            )
        )

        assertEquals(
            "stable",
            winner(
                AutoPreference.STABILITY,
                candidate("flaky", stats = stats("flaky", failures = 10)),
                candidate("stable", stats = stats("stable", failures = 0))
            )
        )
    }

    @Test
    fun `unknown model information may chat but may not be chosen for pictures`() {
        val unknown = ModelRouter.Candidate(key = "unknown", info = null)

        val chat = ModelRouter.rank(
            candidates = listOf(unknown),
            needs = setOf(Capability.CHAT),
            inputTokens = 0,
            preference = AutoPreference.BALANCED
        )
        val pictures = ModelRouter.rank(
            candidates = listOf(unknown),
            needs = setOf(Capability.CHAT, Capability.VISION),
            inputTokens = 0,
            preference = AutoPreference.BALANCED
        )

        assertEquals(listOf("unknown"), chat.map { it.key })
        assertTrue(pictures.isEmpty())
    }

    @Test
    fun `estimateTokens counts Korean more heavily than English`() {
        val korean = ModelRouter.estimateTokens("가나다라마바사아자차카타")
        val english = ModelRouter.estimateTokens("abcdefghijkl")

        assertEquals(8, korean)
        assertEquals(3, english)
        assertTrue(korean > english)
    }

    private fun winner(
        preference: AutoPreference,
        vararg candidates: ModelRouter.Candidate
    ): String = ModelRouter.rank(
        candidates = candidates.toList(),
        needs = setOf(Capability.CHAT),
        inputTokens = 0,
        preference = preference
    ).first().key

    private fun candidate(
        key: String,
        quality: Int = 70,
        contextTokens: Int? = 100_000,
        caps: Set<Capability> = setOf(Capability.CHAT),
        stats: UsageSummary? = null,
        price: Double? = null
    ): ModelRouter.Candidate = ModelRouter.Candidate(
        key = key,
        info = ModelInfo(
            id = key,
            caps = caps,
            source = InfoSource.SERVER,
            contextTokens = contextTokens,
            quality = quality
        ),
        stats = stats,
        price = price
    )

    private fun stats(
        key: String,
        failures: Int = 0,
        firstTokenMs: Long? = 1_000
    ): UsageSummary = UsageSummary(
        key = key,
        requests = 10,
        failures = failures,
        promptTokens = 0,
        completionTokens = 0,
        costUsd = 0.0,
        unpriced = 0,
        medianFirstTokenMs = firstTokenMs,
        tokensPerSecond = null
    )
}
