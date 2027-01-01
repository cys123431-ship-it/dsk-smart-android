package com.dskapp.data.ai

import java.util.concurrent.ConcurrentHashMap

/** What was learned about a model from its server's rejections, kept across app restarts. */
interface CapabilityMemory {
    fun outputCap(modelKey: String): Int?
    fun saveOutputCap(modelKey: String, cap: Int)
    fun effort(modelKey: String): EffortSupport
    fun saveEffort(modelKey: String, support: EffortSupport)

    class InMemory : CapabilityMemory {
        private val caps = ConcurrentHashMap<String, Int>()
        private val efforts = ConcurrentHashMap<String, EffortSupport>()

        override fun outputCap(modelKey: String): Int? = caps[modelKey]
        override fun saveOutputCap(modelKey: String, cap: Int) {
            caps[modelKey] = cap
        }
        override fun effort(modelKey: String): EffortSupport = efforts[modelKey] ?: EffortSupport()
        override fun saveEffort(modelKey: String, support: EffortSupport) {
            efforts[modelKey] = support
        }
    }
}
