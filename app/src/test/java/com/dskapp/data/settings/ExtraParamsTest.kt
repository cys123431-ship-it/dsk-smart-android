package com.dskapp.data.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtraParamsTest {

    @Test
    fun blankMeansNone() {
        assertNull(SettingsRepository.parseExtraParams("  ").getOrThrow())
    }

    @Test
    fun readsAnObject() {
        assertEquals("0.9", SettingsRepository.parseExtraParams("""{"top_p": 0.9}""").getOrThrow()!!["top_p"].toString())
    }

    @Test
    fun anythingElseIsRejected() {
        listOf("top_p=0.9", "[1]", "3", "{\"a\":").forEach {
            assertTrue(it, SettingsRepository.parseExtraParams(it).isFailure)
        }
    }
}
