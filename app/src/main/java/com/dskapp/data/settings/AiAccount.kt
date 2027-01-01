package com.dskapp.data.settings

import com.dskapp.data.ai.TokenUsage
import kotlinx.coroutines.flow.StateFlow

/** What a job needs of the settings: how to ask, and where to note what it cost. */
interface AiAccount {
    val state: StateFlow<SettingsRepository.AppSettings>
    fun recordUsage(usage: TokenUsage)
    fun costOf(modelKey: String, promptTokens: Long, completionTokens: Long): Double?
}
