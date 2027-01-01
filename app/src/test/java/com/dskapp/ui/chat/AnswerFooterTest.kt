package com.dskapp.ui.chat

import com.dskapp.data.chat.AnswerMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerFooterTest {

    @Test
    fun footerHasAllParts() {
        val meta = AnswerMeta(
            model = "openai/gpt-5",
            effortSent = "high",
            effortConfirmed = "high",
            maxTokens = 128_000,
            reasoningTokens = 120,
            firstTokenMs = 400,
            durationMs = 12_300,
            stop = "COMPLETE",
            providerReason = "stop",
            costUsd = 0.0123,
            receivedChars = 10,
            storedChars = 10
        )

        assertEquals(
            "입력 1,234 · 출력 567 (추론 120) 토큰 · 12.3초 · 약 \$0.0123 · 추론 높음",
            answerFooterText(1234, 567, meta)
        )
    }

    @Test
    fun footerLeavesOutMissingParts() {
        assertNull(answerFooterText(null, null, null))
        assertNull(answerFooterText(null, null, AnswerMeta()))
        assertEquals("입력 1,234 토큰", answerFooterText(1234, null, null))
    }

    @Test
    fun footerUsesMinutesAfterSixtySeconds() {
        val meta = AnswerMeta(durationMs = 125_000)

        assertEquals("2분 5초", answerFooterText(null, null, meta))
    }

    @Test
    fun detailsShowModelAndEffortConfirmedEqual() {
        val meta = AnswerMeta(
            model = "openai/gpt-5",
            effortSent = "high",
            effortConfirmed = "high"
        )

        val details = answerDetailsText(100, 50, meta)

        assertTrue(details.contains("모델: gpt-5"))
        assertTrue(details.contains("추론 단계: 높음 (서버 확인됨)"))
    }

    @Test
    fun detailsShowEffortConfirmedDifferent() {
        val meta = AnswerMeta(effortSent = "high", effortConfirmed = "low")

        val details = answerDetailsText(null, null, meta)

        assertTrue(details.contains("추론 단계: 요청 높음 → 서버 적용 low"))
    }

    @Test
    fun detailsShowEffortNotConfirmed() {
        val meta = AnswerMeta(effortSent = "high")

        val details = answerDetailsText(null, null, meta)

        assertTrue(details.contains("추론 단계: 높음으로 요청함 (서버가 적용 여부를 알려 주지 않음)"))
    }

    @Test
    fun detailsShowNoEffortSent() {
        val details = answerDetailsText(null, null, AnswerMeta())

        assertTrue(details.contains("추론 단계: 보내지 않음 (서버 기본값)"))
    }

    @Test
    fun detailsShowLimitedByServerNote() {
        val meta = AnswerMeta(maxTokens = 8192, limitedByServer = true)

        val details = answerDetailsText(null, null, meta)

        assertTrue(details.contains("요청한 최대 출력 토큰: 8,192 — 서버 한도에 맞춰 낮춤"))
    }

    @Test
    fun detailsSkipZeroDurationAndFormatCost() {
        val meta = AnswerMeta(durationMs = 0, costUsd = 0.5)

        val details = answerDetailsText(null, null, meta)

        assertTrue(!details.contains("전체 시간"))
        assertTrue(details.contains("예상 비용: \$0.5000"))
    }
}

