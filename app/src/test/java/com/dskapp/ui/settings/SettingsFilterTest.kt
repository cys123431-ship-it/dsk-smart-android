package com.dskapp.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsFilterTest {

    private fun found(query: String, group: SettingsGroup? = null) = SettingsPart.entries.filter { it.matches(query, group) }

    @Test
    fun withoutAQueryTheGroupDecides() {
        assertEquals(SettingsPart.entries.toList(), found(""))
        assertEquals(listOf(SettingsPart.USAGE, SettingsPart.BACKUP, SettingsPart.LOG), found(" ", SettingsGroup.DATA))
    }

    @Test
    fun aQuerySearchesAllGroupsAndIgnoresSpaces() {
        assertEquals(listOf(SettingsPart.SCREEN), found("글자크기", SettingsGroup.DATA))
        assertEquals(listOf(SettingsPart.LOCK), found("앱 잠금"))
        assertEquals(listOf(SettingsPart.PC), found("QR"))
        assertEquals(emptyList<SettingsPart>(), found("없는설정"))
    }
}
