package com.dskapp.data.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinuationTest {

    @Test
    fun removesRepeatedTextAtTheSeam() {
        assertEquals(
            "서울은 대한민국의 수도이고 인구가 많다.",
            Continuation.merge("서울은 대한민국의 수도이고 인", "대한민국의 수도이고 인구가 많다.")
        )
        assertEquals(
            "one two three four five",
            Continuation.merge("one two three", "\n\n two three four five".replace("\n\n ", "\n\none "))
        )
    }

    @Test
    fun joinsWithoutAddingAnything() {
        assertEquals("안녕하세요", Continuation.merge("안녕하", "세요"))
        assertEquals("첫 줄\n둘째 줄", Continuation.merge("첫 줄\n", "둘째 줄"))
    }

    @Test
    fun shortChanceMatchesAreKept() {
        assertEquals("가나다 다라마", Continuation.merge("가나다 ", "다라마"))
        assertEquals("1, 2, 2, 3", Continuation.merge("1, 2, ", "2, 3"))
    }

    @Test
    fun dropsAReopenedFence() {
        assertEquals(
            "```kotlin\nval a = 1\nval b = 2\n```",
            Continuation.merge("```kotlin\nval a = 1\n", "```kotlin\nval b = 2\n```")
        )
        assertEquals("```\na\n", Continuation.merge("```\na\n", "```kot"))
    }

    @Test
    fun keepsTheFenceThatClosesTheBlock() {
        assertEquals("```kotlin\nval a = 1\n```\n설명", Continuation.merge("```kotlin\nval a = 1\n", "```\n설명"))
        assertEquals("```\na\n```\n그리고\n```\nb\n```", Continuation.merge("```\na", "\n```\n그리고\n```\nb\n```"))
        assertEquals("```\na\nb\n```", Continuation.merge("```\na\n", "```\nb\n```"))
    }

    @Test
    fun keepsANewFenceOutsideCode() {
        assertEquals("설명:\n```\nx\n```", Continuation.merge("설명:\n", "```\nx\n```"))
    }

    @Test
    fun blankPartsChangeNothing() {
        assertEquals("a", Continuation.merge("a", "  \n"))
        assertEquals("b", Continuation.merge("", "b"))
    }

    @Test
    fun wholeNextPartMayBeARepeat() {
        assertEquals("abcdefghijkl", Continuation.merge("abcdefghijkl", "efghijkl"))
        assertEquals("xyxyxyxyxyxyz", Continuation.merge("xyxyxyxyxyxy", "xyxyxyxyxyxyz"))
    }

    @Test
    fun onlyCutOffAnswersContinue() {
        assertTrue(Continuation.shouldContinue(StopReason.LENGTH, 0, "a"))
        assertTrue(Continuation.shouldContinue(StopReason.INTERRUPTED, 4, "a"))
        assertFalse(Continuation.shouldContinue(StopReason.LENGTH, Continuation.MAX_ROUNDS, "a"))
        assertFalse(Continuation.shouldContinue(StopReason.COMPLETE, 0, "a"))
        assertFalse(Continuation.shouldContinue(StopReason.LENGTH, 0, " "))
    }

    @Test
    fun mapsFinishReasons() {
        assertEquals(StopReason.LENGTH, stopReasonFor("length"))
        assertEquals(StopReason.LENGTH, stopReasonFor("max_output_tokens"))
        assertEquals(StopReason.CONTEXT, stopReasonFor("model_context_window_exceeded"))
        assertEquals(StopReason.FILTERED, stopReasonFor("content_filter"))
        assertEquals(StopReason.NO_MARKER, stopReasonFor(null))
        assertEquals(StopReason.COMPLETE, stopReasonFor("stop"))
    }
}
