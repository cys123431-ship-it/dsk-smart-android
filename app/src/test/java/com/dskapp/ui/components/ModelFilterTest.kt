package com.dskapp.ui.components

import com.dskapp.data.ai.Capability
import com.dskapp.data.ai.InfoSource
import com.dskapp.data.ai.ModelInfo
import com.dskapp.data.settings.ServerPresets
import org.junit.Assert.assertEquals
import org.junit.Test

class ModelFilterTest {
    private val models = listOf(
        "gpt-chat",
        ServerPresets.qualify("superlinked", "vision-pro"),
        ServerPresets.qualify("freegg", "free-chat:free"),
        ServerPresets.qualify("omni", "reasoning-pro")
    )

    private val infos = mapOf(
        "gpt-chat" to ModelInfo(
            id = "gpt-chat",
            caps = setOf(Capability.CHAT),
            source = InfoSource.SERVER,
            priceIn = 0.3,
            priceOut = 1.2
        ),
        ServerPresets.qualify("superlinked", "vision-pro") to ModelInfo(
            id = "vision-pro",
            caps = setOf(Capability.CHAT, Capability.VISION),
            source = InfoSource.SERVER,
            priceIn = 1.0,
            priceOut = 2.0
        ),
        ServerPresets.qualify("freegg", "free-chat:free") to ModelInfo(
            id = "free-chat:free",
            caps = setOf(Capability.CHAT),
            source = InfoSource.SERVER,
            priceIn = 1.0,
            priceOut = 1.0
        ),
        ServerPresets.qualify("omni", "reasoning-pro") to ModelInfo(
            id = "reasoning-pro",
            caps = setOf(Capability.CHAT, Capability.REASONING),
            source = InfoSource.SERVER,
            priceIn = 0.0,
            priceOut = 0.0
        )
    )

    @Test
    fun queryRequiresEveryWordAndIgnoresCase() {
        val vision = ServerPresets.qualify("superlinked", "vision-pro")

        assertEquals(
            listOf(vision),
            filterModels(models, infos::get, emptyList(), ModelFilter(query = "VISION superlinked"))
        )
        assertEquals(
            emptyList<String>(),
            filterModels(models, infos::get, emptyList(), ModelFilter(query = "vision missing"))
        )
    }

    @Test
    fun blankQueryDoesNotFilterModels() {
        assertEquals(
            models,
            filterModels(models, infos::get, emptyList(), ModelFilter(query = "   "))
        )
    }

    @Test
    fun capabilityUsesModelInformation() {
        assertEquals(
            listOf(ServerPresets.qualify("superlinked", "vision-pro")),
            filterModels(
                models,
                infos::get,
                emptyList(),
                ModelFilter(capability = Capability.VISION)
            )
        )
    }

    @Test
    fun freeFilterAcceptsFreeSuffixAndZeroPrices() {
        assertEquals(
            listOf(
                ServerPresets.qualify("freegg", "free-chat:free"),
                ServerPresets.qualify("omni", "reasoning-pro")
            ),
            filterModels(models, infos::get, emptyList(), ModelFilter(freeOnly = true))
        )
    }

    @Test
    fun serverFilterMatchesQualifiedServer() {
        assertEquals(
            listOf(ServerPresets.qualify("superlinked", "vision-pro")),
            filterModels(models, infos::get, emptyList(), ModelFilter(serverId = "superlinked"))
        )
    }

    @Test
    fun favouritesComeFirstInSavedOrderWithoutDuplicates() {
        val free = ServerPresets.qualify("freegg", "free-chat:free")
        val vision = ServerPresets.qualify("superlinked", "vision-pro")

        assertEquals(
            listOf(free, vision, "gpt-chat", ServerPresets.qualify("omni", "reasoning-pro")),
            filterModels(models, infos::get, listOf("absent", free, vision), ModelFilter())
        )
    }

    @Test
    fun testedFalseOverridesDeclaredCapability() {
        val key = "tested-model"
        val info = ModelInfo(
            id = key,
            caps = setOf(Capability.CHAT, Capability.VISION),
            source = InfoSource.SERVER,
            tested = mapOf(Capability.VISION to false)
        )

        assertEquals(
            emptyList<String>(),
            filterModels(
                listOf(key),
                { info },
                emptyList(),
                ModelFilter(capability = Capability.VISION)
            )
        )
        assertEquals(
            listOf(key),
            filterModels(
                listOf(key),
                { info },
                emptyList(),
                ModelFilter(capability = Capability.CHAT)
            )
        )
    }
}
