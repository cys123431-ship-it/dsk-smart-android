package com.dskapp.data.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextFitTest {

    @Test
    fun readsBothCommonWordings() {
        val openAi = "This model's maximum context length is 32768 tokens. However, you requested 40000 tokens " +
            "(7232 in the messages, 32768 in the completion)."
        assertEquals(32768 - 7232 - 64, ModelCatalog.contextFitFrom(openAi, 32768))

        val vllm = "'max_tokens' or 'max_completion_tokens' is too large: 32768. This model's maximum context length " +
            "is 40960 tokens and your request has 9000 input tokens (32768 > 40960 - 9000)."
        assertEquals(40960 - 9000 - 64, ModelCatalog.contextFitFrom(vllm, 32768))
        assertNull(ModelCatalog.outputLimitFrom(vllm, 32768))
    }

    @Test
    fun guessesHalfWithoutNumbersAndGivesUpWhenInputIsTooLong() {
        assertEquals(16384, ModelCatalog.contextFitFrom("context window exceeded", 32768))
        assertNull(ModelCatalog.contextFitFrom("context window exceeded", 2048))
        assertNull(
            ModelCatalog.contextFitFrom("maximum context length is 8192 tokens (9000 in the messages, 100 in the completion)", 4096)
        )
        assertNull(ModelCatalog.contextFitFrom("bad request", 32768))
    }

    @Test
    fun readsTheRealOutputCapMessage() {
        val message = "max_completion_tokens (60000) exceeds model max_output_tokens (32768)"
        assertEquals(32768, ModelCatalog.outputLimitFrom(message, 60000))
        assertFalse(ModelCatalog.isContextError(message))
    }

    @Test
    fun contextErrorHasItsOwnText() {
        val text = AiError.Provider(400, "maximum context length is 8192 tokens").userMessage
        assertTrue("was $text", "입력 한도" in text)
    }
}
