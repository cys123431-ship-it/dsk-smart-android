package com.dskapp.data.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReasoningTest {

    private fun learn(sent: ReasoningEffort, message: String, status: Int = 400) =
        EffortNegotiator.learn(EffortSupport(), sent, status, message)

    @Test
    fun readsTheListAServerOffers() {
        val message = "Unsupported value: 'reasoning_effort' does not support 'minimal' with this model. " +
            "Supported values are: 'low', 'medium', 'high', and 'xhigh'."
        val learned = learn(ReasoningEffort.MINIMAL, message)!!
        assertEquals(
            setOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH, ReasoningEffort.XHIGH),
            learned.supported
        )
        assertEquals(ReasoningEffort.XHIGH, EffortNegotiator.pick(EffortChoice.HIGHEST, learned))
        assertEquals(ReasoningEffort.LOW, EffortNegotiator.pick(EffortChoice.MINIMAL, learned))
    }

    @Test
    fun readsPydanticStyleList() {
        val learned = learn(ReasoningEffort.MAX, "reasoning_effort: Input should be 'low', 'medium' or 'high'", 422)!!
        assertEquals(ReasoningEffort.HIGH, EffortNegotiator.pick(EffortChoice.MAX, learned))
    }

    @Test
    fun dropsAnUnknownParameter() {
        val learned = learn(ReasoningEffort.HIGH, "Unrecognized request argument supplied: reasoning_effort")!!
        assertTrue(learned.parameterRejected)
        assertNull(EffortNegotiator.pick(EffortChoice.HIGH, learned))
    }

    @Test
    fun ignoresOtherErrors() {
        assertNull(learn(ReasoningEffort.HIGH, "max_tokens is too large"))
        assertNull(learn(ReasoningEffort.HIGH, "reasoning service unavailable", status = 503))
    }

    @Test
    fun defaultSendsNothing() {
        assertNull(EffortNegotiator.pick(EffortChoice.SERVER_DEFAULT, EffortSupport()))
        assertEquals(ReasoningEffort.MAX, EffortNegotiator.pick(EffortChoice.HIGHEST, EffortSupport()))
    }

    @Test
    fun highestNeverTurnsThinkingOff() {
        assertNull(EffortNegotiator.pick(EffortChoice.HIGHEST, EffortSupport(supported = setOf(ReasoningEffort.NONE))))
    }

    @Test
    fun retriesAlwaysEnd() {
        val messages = listOf("bad reasoning effort", "reasoning_effort must be one of: low, high", "thinking: invalid")
        for (message in messages) {
            var support = EffortSupport()
            var steps = 0
            while (true) {
                val sent = EffortNegotiator.pick(EffortChoice.HIGHEST, support) ?: break
                val next = EffortNegotiator.learn(support, sent, 400, message)!!
                assertNotEquals(support, next)
                support = next
                assertTrue("$message did not end", ++steps <= 10)
            }
        }
    }

    @Test
    fun supportSurvivesStorage() {
        val cases = listOf(
            EffortSupport(),
            EffortSupport(supported = setOf(ReasoningEffort.LOW, ReasoningEffort.HIGH), rejected = setOf(ReasoningEffort.MAX)),
            EffortSupport(supported = emptySet(), parameterRejected = true)
        )
        cases.forEach { assertEquals(it, EffortSupport.decode(it.encode())) }
        assertEquals(EffortSupport(), EffortSupport.decode("broken"))
        assertEquals(EffortSupport(), EffortSupport.decode(null))
    }
}
