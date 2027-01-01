package com.dskapp.data.settings

import com.dskapp.data.ai.ApiType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerPresetsTest {

    @Test
    fun mainModelsKeepTheirLegacyIds() {
        val model = "deepseek-ai/DeepSeek-V4.1-Flash"
        assertEquals(model, ServerPresets.qualify(ServerPresets.MAIN_ID, model))
        assertEquals(ServerPresets.MAIN_ID to model, ServerPresets.split(model))
        assertEquals(model, ServerPresets.display(model))
    }

    @Test
    fun otherModelsAreQualifiedAndSplitWithoutLosingSlashes() {
        val model = "provider/family/model"
        val qualified = ServerPresets.qualify("freegg", model)

        assertEquals("@freegg/provider/family/model", qualified)
        assertEquals("freegg" to model, ServerPresets.split(qualified))
        assertEquals("[freegg] provider/family/model", ServerPresets.display(qualified))
    }

    @Test
    fun displayUsesTheRegisteredServerName() {
        assertEquals("[freegg] gpt-6.1-sol", ServerPresets.display("@freegg/gpt-6.1-sol"))
        assertEquals("[Omni] gpt-x", ServerPresets.display("@omni/gpt-x"))
        assertEquals(
            "[Superlinked] google/gemma",
            ServerPresets.display("@superlinked/google/gemma")
        )
    }

    @Test
    fun unknownOrMalformedPrefixesRemainMainModelIds() {
        val values = listOf(
            "@unknown/provider/model",
            "@freegg",
            "@/model",
            "provider/model",
            ""
        )
        for (value in values) {
            assertEquals(ServerPresets.MAIN_ID to value, ServerPresets.split(value))
            assertEquals(value, ServerPresets.display(value))
        }
    }

    @Test
    fun registeredPrefixesPreserveAnEmptyModelForConfigurationValidation() {
        assertEquals("freegg" to "", ServerPresets.split("@freegg/"))
        assertEquals(ServerPresets.MAIN_ID to "model", ServerPresets.split("@main/model"))
    }

    @Test
    fun everyPresetRoundTripsItsQualifiedModels() {
        for (preset in ServerPresets.ALL) {
            val model = "provider/model"
            assertEquals(
                preset.id to model,
                ServerPresets.split(ServerPresets.qualify(preset.id, model))
            )
        }
        assertTrue(ServerPresets.ALL.map { it.id }.distinct().size == ServerPresets.ALL.size)
        assertEquals(ApiType.RESPONSES, ServerPresets.preset("freegg")?.apiType)
        assertEquals(ApiType.RESPONSES, ServerPresets.preset("omni")?.apiType)
        assertEquals(ApiType.CHAT, ServerPresets.preset("superlinked")?.apiType)
        assertNull(ServerPresets.preset("unknown"))
    }

    @Test
    fun addedServersAreKnownAndRemovedOnesNeverFallBackToTheMainServer() {
        try {
            ServerPresets.custom = listOf(ServerPreset("my-1", "집 컴퓨터", "http://localhost:11434/v1", ApiType.CHAT, "", needsKey = false))
            assertEquals("my-1" to "qwen/8b", ServerPresets.split("@my-1/qwen/8b"))
            assertEquals("[집 컴퓨터] qwen/8b", ServerPresets.display("@my-1/qwen/8b"))
        } finally {
            ServerPresets.custom = emptyList()
        }
        assertEquals("my-1" to "qwen/8b", ServerPresets.split("@my-1/qwen/8b"))
        assertEquals("[지운 서버] qwen/8b", ServerPresets.display("@my-1/qwen/8b"))
    }

    @Test
    fun aServerWithoutKeyIsReadyOnlyWhenItNeedsNone() {
        val local = ServerState("my-1", "집", "http://localhost:11434/v1", ApiType.CHAT, hasKey = false, models = emptyList(), needsKey = false)
        assertTrue(local.isReady)
        assertEquals(false, local.copy(needsKey = true).isReady)
        assertEquals(false, local.copy(baseUrl = "").isReady)
    }
}
