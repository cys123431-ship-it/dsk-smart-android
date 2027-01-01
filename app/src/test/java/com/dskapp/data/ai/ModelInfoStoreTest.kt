package com.dskapp.data.ai

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModelInfoStoreTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `Saved models are reloaded from the same folder`() {
        val directory = temporaryFolder.newFolder("reload")
        val expected = ModelInfo(
            id = "chat-model",
            caps = setOf(Capability.CHAT, Capability.TOOLS),
            source = InfoSource.SERVER,
            contextTokens = 8192,
            maxOutputTokens = 2048,
            priceIn = 0.25,
            priceOut = 1.0,
            tested = mapOf(Capability.TOOLS to true),
            quality = 42
        )

        ModelInfoStore(directory).save("server", listOf(expected), now = 1234L)
        val reloaded = ModelInfoStore(directory)

        assertEquals(listOf(expected), reloaded.of("server"))
        assertEquals(expected, reloaded.find("server", "chat-model"))
        assertEquals(mapOf("server" to listOf(expected)), reloaded.models.value)
    }

    @Test
    fun `Test results survive a new model listing and another reload`() {
        val directory = temporaryFolder.newFolder("listing")
        val store = ModelInfoStore(directory)
        store.save(
            "server",
            listOf(ModelInfo("model", caps = setOf(Capability.CHAT)))
        )
        store.saveTest("server", "model", Capability.VISION, false)

        store.save(
            "server",
            listOf(
                ModelInfo(
                    id = "model",
                    caps = setOf(Capability.CHAT, Capability.VISION),
                    source = InfoSource.SERVER,
                    contextTokens = 4096
                )
            )
        )

        val updated = assertNotNullModel(ModelInfoStore(directory).find("server", "model"))
        assertEquals(false, updated.tested[Capability.VISION])
        assertFalse(updated.can(Capability.VISION))
        assertEquals(4_096, requireNotNull(updated.contextTokens))
    }

    @Test
    fun `Damaged file is ignored without losing valid servers`() {
        val directory = temporaryFolder.newFolder("damaged")
        val expected = ModelInfo("working-model", caps = setOf(Capability.CHAT))
        ModelInfoStore(directory).save("working", listOf(expected))
        File(directory, "broken.json").writeText("{this is not valid json")

        val reloaded = ModelInfoStore(directory)

        assertEquals(setOf("working"), reloaded.models.value.keys)
        assertEquals(listOf(expected), reloaded.of("working"))
        assertTrue(reloaded.of("broken").isEmpty())
    }

    @Test
    fun `Remove deletes the server file and its in memory models`() {
        val directory = temporaryFolder.newFolder("remove")
        val store = ModelInfoStore(directory)
        store.save("server", listOf(ModelInfo("model", caps = setOf(Capability.CHAT))))
        val savedFile = File(directory, "server.json")
        assertTrue(savedFile.isFile)

        store.remove("server")

        assertFalse(savedFile.exists())
        assertTrue(store.of("server").isEmpty())
        assertTrue(ModelInfoStore(directory).of("server").isEmpty())
    }

    private fun assertNotNullModel(info: ModelInfo?): ModelInfo {
        assertNotNull(info)
        return requireNotNull(info)
    }
}
