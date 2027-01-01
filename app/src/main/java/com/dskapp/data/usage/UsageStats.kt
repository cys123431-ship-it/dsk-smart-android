package com.dskapp.data.usage

import com.dskapp.data.settings.ServerPresets
import java.util.Calendar
import java.util.TimeZone

/** Totals of a group of requests, for the statistics screen and for choosing a model. */
data class UsageSummary(
    val key: String,
    val requests: Int,
    val failures: Int,
    val promptTokens: Long,
    val completionTokens: Long,
    val costUsd: Double,
    /** Requests whose price is not known and that [costUsd] therefore leaves out. */
    val unpriced: Int,
    val medianFirstTokenMs: Long?,
    val tokensPerSecond: Double?
) {
    val successRate: Double get() = if (requests == 0) 1.0 else 1.0 - failures.toDouble() / requests
    val totalTokens: Long get() = promptTokens + completionTokens
}

object UsageStats {

    fun summarize(key: String, entries: List<UsageEntry>): UsageSummary {
        val answered = entries.filter { it.ok }
        val timed = answered.filter { it.completionTokens > 0 && it.durationMs > 0 }
        val seconds = timed.sumOf { it.durationMs } / 1000.0
        return UsageSummary(
            key = key,
            requests = entries.size,
            failures = entries.count { !it.ok },
            promptTokens = entries.sumOf { it.promptTokens.toLong() },
            completionTokens = entries.sumOf { it.completionTokens.toLong() },
            costUsd = entries.sumOf { it.costUsd ?: 0.0 },
            unpriced = answered.count { it.costUsd == null },
            medianFirstTokenMs = median(answered.mapNotNull { it.firstTokenMs }),
            tokensPerSecond = if (seconds > 0) timed.sumOf { it.completionTokens.toLong() } / seconds else null
        )
    }

    fun byModel(entries: List<UsageEntry>): List<UsageSummary> = grouped(entries) { it.model }

    /** Keys are server ids. */
    fun byServer(entries: List<UsageEntry>): List<UsageSummary> = grouped(entries) { ServerPresets.split(it.model).first }

    fun byFeature(entries: List<UsageEntry>): List<UsageSummary> = grouped(entries) { it.feature }

    /** One entry per day, oldest first, with empty days filled in. Keys look like "01-31". */
    fun byDay(entries: List<UsageEntry>, days: Int, now: Long, zone: TimeZone = TimeZone.getDefault()): List<UsageSummary> {
        val groups = entries.groupBy { dayKey(it.at, zone) }
        val day = Calendar.getInstance(zone).apply {
            timeInMillis = now
            add(Calendar.DAY_OF_YEAR, -(days - 1))
        }
        return List(days) {
            val key = dayKey(day.timeInMillis, zone)
            day.add(Calendar.DAY_OF_YEAR, 1)
            summarize(key.substring(5), groups[key].orEmpty())
        }
    }

    /** One entry per month that has requests, oldest first. Keys look like "2027-01". */
    fun byMonth(entries: List<UsageEntry>, zone: TimeZone = TimeZone.getDefault()): List<UsageSummary> =
        entries.groupBy { dayKey(it.at, zone).substring(0, 7) }.toSortedMap().map { (key, group) -> summarize(key, group) }

    fun monthStart(now: Long, zone: TimeZone = TimeZone.getDefault()): Long = Calendar.getInstance(zone).apply {
        timeInMillis = now
        set(Calendar.DAY_OF_MONTH, 1)
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun grouped(entries: List<UsageEntry>, key: (UsageEntry) -> String): List<UsageSummary> =
        entries.groupBy(key).map { (name, group) -> summarize(name, group) }
            .sortedWith(compareByDescending<UsageSummary> { it.costUsd }.thenByDescending { it.totalTokens })

    private fun dayKey(at: Long, zone: TimeZone): String {
        val day = Calendar.getInstance(zone).apply { timeInMillis = at }
        return "%04d-%02d-%02d".format(
            java.util.Locale.US, day.get(Calendar.YEAR), day.get(Calendar.MONTH) + 1, day.get(Calendar.DAY_OF_MONTH)
        )
    }

    private fun median(values: List<Long>): Long? = values.sorted().getOrNull(values.size / 2)
}
