package com.dskapp.data.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SendEstimatorTest {

    @Test
    fun askedTokensUnderstandsCharacterAndPageAmounts() {
        assertEquals(20_000, SendEstimator.askedTokens("3만 자로 작성해 주세요"))
        assertEquals(3_333, SendEstimator.askedTokens("5,000자 이상으로 써 주세요"))
        assertEquals(13_333, SendEstimator.askedTokens("20쪽 분량으로 작성해 주세요"))
    }

    @Test
    fun askedTokensIgnoresSourcePagesAndBareNumbers() {
        assertNull(SendEstimator.askedTokens("3쪽을 요약해 줘"))
        assertNull(SendEstimator.askedTokens("숫자 3"))
    }

    @Test
    fun tooLongOutputWarnsAboutExtraCostWithAutoContinue() {
        val estimate = SendEstimator.estimate(
            inputTokens = 100,
            request = "3만 자로 작성해 주세요",
            maxOutputTokens = 1_000,
            autoContinue = true,
            info = null,
            stats = null,
            cost = { _, _ -> 0.0 }
        )

        assertTrue(estimate.warning.orEmpty().contains("자동 이어쓰기로 나눠 받으며"))
        assertTrue(estimate.warning.orEmpty().contains("비용이 늘어납니다"))
    }

    @Test
    fun tooLongOutputWarnsAboutCutOffWithoutAutoContinue() {
        val estimate = SendEstimator.estimate(
            inputTokens = 100,
            request = "3만 자로 작성해 주세요",
            maxOutputTokens = 1_000,
            autoContinue = false,
            info = null,
            stats = null,
            cost = { _, _ -> 0.0 }
        )

        assertTrue(estimate.warning.orEmpty().contains("중간에 끊길 수 있습니다"))
        assertTrue(estimate.warning.orEmpty().contains("자동 이어쓰기를 켜 주세요"))
    }

    @Test
    fun inputAtContextLimitProducesContextWarning() {
        val estimate = SendEstimator.estimate(
            inputTokens = 1_000,
            request = "짧게 답해 주세요",
            maxOutputTokens = 100,
            autoContinue = false,
            info = ModelInfo(id = "model", contextTokens = 1_000),
            stats = null,
            cost = { _, _ -> 0.0 }
        )

        assertTrue(estimate.warning.orEmpty().contains("입력 한도"))
        assertTrue(estimate.warning.orEmpty().contains("새 대화를 시작하거나"))
    }

    @Test
    fun unknownPriceProducesNoCost() {
        val estimate = SendEstimator.estimate(
            inputTokens = 100,
            request = "5,000자 이상으로 써 주세요",
            maxOutputTokens = 10_000,
            autoContinue = false,
            info = null,
            stats = null,
            cost = { _, _ -> null }
        )

        assertNull(estimate.costUsd)
        assertEquals("입력 약 100토큰", estimate.text)
    }
}
