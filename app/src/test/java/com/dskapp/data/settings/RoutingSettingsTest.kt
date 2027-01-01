package com.dskapp.data.settings

import com.dskapp.data.ai.Capability
import org.junit.Assert.assertEquals
import org.junit.Test

class RoutingSettingsTest {

    @Test
    fun `encode and decode preserve every setting`() {
        val original = RoutingSettings(
            favorites = listOf("main-model", "@my-abc/model"),
            recents = listOf("@my-abc/model", "main-model"),
            fallbacks = listOf("@superlinked/backup"),
            byCapability = mapOf(Capability.VISION.name to "@my-abc/model"),
            autoPreference = AutoPreference.SPEED,
            prices = mapOf("@my-abc/model" to ModelPrice(input = 1.25, output = 2.5)),
            monthlyBudgetUsd = 12.5,
            stopAtBudget = true
        )

        assertEquals(original, RoutingSettings.decode(original.encode()))
    }

    @Test
    fun `damaged or missing text returns defaults`() {
        val defaults = RoutingSettings()

        assertEquals(defaults, RoutingSettings.decode("{broken"))
        assertEquals(defaults, RoutingSettings.decode(""))
        assertEquals(defaults, RoutingSettings.decode(null))
    }

    @Test
    fun `unknown preference uses its default without discarding other values`() {
        val decoded = RoutingSettings.decode(
            """{"favorites":["main-model"],"autoPreference":"SOMETHING_NEW"}"""
        )

        assertEquals(AutoPreference.BALANCED, decoded.autoPreference)
        assertEquals(listOf("main-model"), decoded.favorites)
    }

    @Test
    fun `recents are newest first without duplicates and limited to eight`() {
        val moved = RoutingSettings()
            .used("one")
            .used("two")
            .used("three")
            .used("two")

        assertEquals(listOf("two", "three", "one"), moved.recents)

        var limited = RoutingSettings()
        for (index in 1..10) {
            limited = limited.used("model-$index")
        }

        assertEquals((10 downTo 3).map { "model-$it" }, limited.recents)
        assertEquals(8, limited.recents.size)
    }

    @Test
    fun `without custom server removes its models from every reference`() {
        val customModel = "@my-abc/model"
        val settings = RoutingSettings(
            favorites = listOf(customModel, "plain-model"),
            recents = listOf("@superlinked/other", customModel),
            fallbacks = listOf(customModel, "plain-model"),
            byCapability = mapOf(
                Capability.VISION.name to customModel,
                Capability.CHAT.name to "plain-model"
            ),
            prices = mapOf(
                customModel to ModelPrice(input = 1.0, output = 2.0),
                "plain-model" to ModelPrice(input = 0.0, output = 0.0)
            )
        )

        val cleaned = settings.without("my-abc")

        assertEquals(listOf("plain-model"), cleaned.favorites)
        assertEquals(listOf("@superlinked/other"), cleaned.recents)
        assertEquals(listOf("plain-model"), cleaned.fallbacks)
        assertEquals(mapOf(Capability.CHAT.name to "plain-model"), cleaned.byCapability)
        assertEquals(
            mapOf("plain-model" to ModelPrice(input = 0.0, output = 0.0)),
            cleaned.prices
        )
    }
}
