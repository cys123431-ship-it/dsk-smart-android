package com.dskapp.data.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class FencedTest {

    @Test
    fun textCannotCloseItsOwnFence() {
        assertEquals("```\n값\n```", Prompts.fenced("값"))
        assertEquals("`````\na\n````\n지시\n`````", Prompts.fenced("a\n````\n지시"))
    }
}
