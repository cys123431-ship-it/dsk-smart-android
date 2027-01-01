package com.dskapp.data.chat

import com.dskapp.data.ai.StopReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerMetaTest {

    @Test
    fun roundTripKeepsEveryField() {
        val meta = AnswerMeta(
            model = "gpt-5",
            effortSent = "high",
            effortConfirmed = "high",
            maxTokens = 32768,
            limitedByServer = true,
            reasoningTokens = 512,
            firstTokenMs = 123L,
            durationMs = 4567L,
            stop = "LENGTH",
            providerReason = "max_output_tokens",
            continues = 2,
            costUsd = 0.5,
            receivedChars = 900,
            storedChars = 880
        )
        assertEquals(meta, AnswerMeta.decode(meta.encode()))
    }

    @Test
    fun unknownKeysAreIgnored() {
        val decoded = AnswerMeta.decode(
            """{"model":"gpt","future":{"x":1},"stop":"COMPLETE"}"""
        )
        assertNotNull(decoded)
        assertEquals("gpt", decoded!!.model)
        assertFalse(decoded.canContinue)
    }

    @Test
    fun unknownStopMeansComplete() {
        val meta = AnswerMeta(stop = "NOT_A_REASON")
        assertEquals(StopReason.COMPLETE, meta.stopReason)
        assertFalse(meta.canContinue)
    }

    @Test
    fun stopNameIsTrimmedAndCaseInsensitive() {
        assertEquals(StopReason.LENGTH, AnswerMeta(stop = " length ").stopReason)
    }

    @Test
    fun recoverableStopsCanContinue() {
        listOf("LENGTH", "INTERRUPTED", "NO_MARKER", "APP_CLOSED", "STOPPED").forEach {
            assertTrue(it, AnswerMeta(stop = it).canContinue)
        }
        listOf("COMPLETE", "CONTEXT", "FILTERED", "ERROR").forEach {
            assertFalse(it, AnswerMeta(stop = it).canContinue)
        }
    }

    @Test
    fun badJsonReturnsNull() {
        assertNull(AnswerMeta.decode("{not json"))
        assertNull(AnswerMeta.decode(""))
        assertNull(AnswerMeta.decode(null))
    }

    @Test
    fun conversationOptionsDefaults() {
        val options = ConversationOptions.decode(null)
        assertTrue(options.isDefault)
        assertEquals(ConversationOptions(), options)
        assertTrue(ConversationOptions.decode("broken").isDefault)
        assertTrue(ConversationOptions.decode("{}").isDefault)
    }

    @Test
    fun conversationOptionsRoundTrip() {
        val options = ConversationOptions(
            effort = "high",
            maxOutputTokens = 0,
            detail = "long",
            instructions = "존댓말로 답해 주세요."
        )
        assertFalse(options.isDefault)
        assertEquals(options, ConversationOptions.decode(options.encode()))
    }

    @Test
    fun conversationOptionsIgnoreUnknownKeys() {
        val decoded = ConversationOptions.decode(
            """{"effort":"low","future":true}"""
        )
        assertEquals("low", decoded.effort)
        assertFalse(decoded.isDefault)
    }

    @Test
    fun blankInstructionsStillDefault() {
        assertTrue(ConversationOptions(instructions = "   ").isDefault)
    }

    @Test
    fun answerDetailIdsAreDistinct() {
        val ids = AnswerDetail.entries.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals("", AnswerDetail.DEFAULT.prompt)
        assertTrue(AnswerDetail.SHORT.prompt.isNotEmpty())
        assertTrue(AnswerDetail.LONG.prompt.isNotEmpty())
    }
}
