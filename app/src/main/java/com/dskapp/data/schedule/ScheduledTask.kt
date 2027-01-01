package com.dskapp.data.schedule

import kotlinx.serialization.Serializable

/**
 * A user-defined task that runs once per matching day at a fixed Korea-local time.
 *
 * Persisted as JSON, so every field has a default where it is safe to do so: older
 * payloads keep deserializing after the schema grows.
 */
@Serializable
data class ScheduledTask(
    val id: String,
    val name: String,
    val prompt: String,
    val hour: Int,                 // 0..23, Korea time
    val minute: Int,               // 0..59
    val days: Set<Int> = ALL_DAYS, // ISO day numbers 1 = Monday .. 7 = Sunday
    val model: String? = null,     // null = default model
    val enabled: Boolean = true,
    val conversationId: Long? = null,
    val lastRunAt: Long? = null,
    val lastError: String? = null, // null after a successful run
    /** Run through the phone agent (open apps, scroll, read only) instead of a plain AI request. */
    val usePhoneAgent: Boolean = false,
    /** EffortChoice id; null follows the app setting. */
    val effort: String? = null,
    /** 1 = every week, 2 = every other week counted from [startDay]. */
    val everyWeeks: Int = 1,
    /** Runs again every so many hours until midnight; null runs once a day. */
    val everyHours: Int? = null,
    /** First and last day as epoch days in Korea; null has no limit. */
    val startDay: Long? = null,
    val endDay: Long? = null,
    /** The task switches itself off after this many runs; 1 is "only once". */
    val maxRuns: Int? = null,
    val runCount: Int = 0,
    val onlyOnWifi: Boolean = false,
    val onlyWhenCharging: Boolean = false,
    /** Checked by the model; when it is not met nothing is stored and no notification is shown. */
    val condition: String = "",
    /** Further attempts after a failure, some minutes apart. */
    val retries: Int = 2
) {
    companion object {
        val ALL_DAYS: Set<Int> = (1..7).toSet()
    }
}
