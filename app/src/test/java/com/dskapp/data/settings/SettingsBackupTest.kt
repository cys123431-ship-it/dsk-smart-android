package com.dskapp.data.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsBackupTest {

    @Test
    fun mayLeaveRefusesKeysSecretsAndUnreviewedNames() {
        val refused = listOf(
            "provider_api_key_enc",
            "srv_x_key_enc",
            "remote_goose_secret_enc",
            "remote_goose_url",
            "agent_level",
            "app_lock",
            "setting_added_later"
        )

        refused.forEach { name ->
            assertFalse(name, SettingsBackup.mayLeave(name))
        }
    }

    @Test
    fun mayLeaveAllowsRoutingAndHarmlessServerAddress() {
        assertTrue(SettingsBackup.mayLeave("routing"))
        assertTrue(SettingsBackup.mayLeave("srv_my-abc_url"))
    }

    @Test
    fun keyForMapsOnlyProviderAndServerUrlsToStoredKeys() {
        assertEquals("provider_api_key_enc", SettingsBackup.keyFor("provider_base_url"))
        assertEquals("srv_my-abc_key_enc", SettingsBackup.keyFor("srv_my-abc_url"))
        assertNull(SettingsBackup.keyFor("srv_my-abc_type"))
        assertNull(SettingsBackup.keyFor("provider_model"))
        assertNull(SettingsBackup.keyFor("unknown"))
    }

    @Test
    fun encodeAndDecodeRoundTripEverySupportedType() {
        assertRoundTrip("한글: 값")
        assertRoundTrip(true)
        assertRoundTrip(false)
        assertRoundTrip(42)
        assertRoundTrip(4_000_000_000L)
        assertRoundTrip(1.25f)
    }

    @Test
    fun damagedEncodedTextDecodesToNull() {
        val damaged = listOf(
            "",
            "x:value",
            "b:true-ish",
            "i:not-a-number",
            "l:1.2",
            "f:bad"
        )

        damaged.forEach { text ->
            assertNull(text, SettingsBackup.decode(text))
        }
    }

    private fun assertRoundTrip(value: Any) {
        val encoded = SettingsBackup.encode(value)
        assertNotNull(encoded)
        assertEquals(value, SettingsBackup.decode(encoded!!))
    }

    @Test
    fun valuesHoldingALoginOrKeyAreNotHarmless() {
        listOf(
            "https://user:pass@example.com/v1",
            """[{"url":"https://me@example.com"}]""",
            """{"headers":{"Authorization":"Bearer abc"}}""",
            """{"x-api-key":"abc"}""",
            """{"client_secret":"abc"}"""
        ).forEach { assertFalse(it, SettingsBackup.isHarmless(it)) }
        listOf<Any>(
            "https://example.com/v1/models@latest",
            """{"max_tokens":4000,"top_p":0.9}""",
            """{"fallbacks":["srv|model-a"]}""",
            true,
            3
        ).forEach { assertTrue("$it", SettingsBackup.isHarmless(it)) }
    }
}
