package com.dskapp.data.usage

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

class UsageStatsTest {
    private val zone = TimeZone.getTimeZone("Asia/Seoul")

    @Test
    fun `byDay fills empty days across month end in Seoul time`() {
        val result = UsageStats.byDay(
            entries = listOf(
                entry(at = at(2024, 2, 27, 9), costUsd = 0.1),
                entry(at = at(2024, 2, 29, 23, 59), costUsd = 0.2),
                entry(at = at(2024, 3, 2, 0), costUsd = 0.4)
            ),
            days = 5,
            now = at(2024, 3, 2, 12),
            zone = zone
        )

        assertEquals(listOf("02-27", "02-28", "02-29", "03-01", "03-02"), result.map { it.key })
        assertEquals(listOf(1, 0, 1, 0, 1), result.map { it.requests })
        assertEquals(0.0, result[1].costUsd, 0.0)
        assertEquals(0.0, result[3].costUsd, 0.0)
    }

    @Test
    fun `monthStart returns first midnight of the current month`() {
        val result = UsageStats.monthStart(at(2027, 12, 31, 23, 59), zone)

        assertEquals(at(2027, 12, 1, 0), result)
    }

    @Test
    fun `median uses successful answers and upper middle value`() {
        val result = UsageStats.summarize(
            key = "model",
            entries = listOf(
                entry(firstTokenMs = 400L),
                entry(firstTokenMs = 100L),
                entry(firstTokenMs = 300L),
                entry(firstTokenMs = 200L),
                entry(firstTokenMs = 1L, ok = false),
                entry(firstTokenMs = null)
            )
        )

        assertEquals(300L, result.medianFirstTokenMs!!)
    }

    @Test
    fun `tokensPerSecond ignores unanswered and untimed requests`() {
        val result = UsageStats.summarize(
            key = "model",
            entries = listOf(
                entry(completionTokens = 100, durationMs = 2_000L),
                entry(completionTokens = 50, durationMs = 500L),
                entry(completionTokens = 900, durationMs = 0L),
                entry(completionTokens = 900, durationMs = 100L, ok = false)
            )
        )

        assertEquals(60.0, result.tokensPerSecond!!, 0.000001)
    }

    @Test
    fun `unpriced counts only successful requests without a known price`() {
        val result = UsageStats.summarize(
            key = "model",
            entries = listOf(
                entry(costUsd = null),
                entry(costUsd = null),
                entry(costUsd = null, ok = false),
                entry(costUsd = 0.0),
                entry(costUsd = 0.25)
            )
        )

        assertEquals(2, result.unpriced)
        assertEquals(0.25, result.costUsd, 0.0)
    }

    @Test
    fun `byModel orders by total cost then total tokens`() {
        val result = UsageStats.byModel(
            listOf(
                entry(model = "cheap", costUsd = 0.1, completionTokens = 10_000),
                entry(model = "tie-small", costUsd = 0.5, completionTokens = 10),
                entry(model = "expensive", costUsd = 0.75, completionTokens = 1),
                entry(model = "tie-large", costUsd = 0.5, completionTokens = 20),
                entry(model = "expensive", costUsd = 0.75, completionTokens = 1)
            )
        )

        assertEquals(listOf("expensive", "tie-large", "tie-small", "cheap"), result.map { it.key })
    }

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int = 0): Long =
        Calendar.getInstance(zone).apply {
            clear()
            set(year, month - 1, day, hour, minute, 0)
        }.timeInMillis

    private fun entry(
        at: Long = 0L,
        model: String = "model",
        costUsd: Double? = 0.0,
        completionTokens: Int = 0,
        durationMs: Long = 0L,
        firstTokenMs: Long? = null,
        ok: Boolean = true
    ) = UsageEntry(
        at = at,
        model = model,
        feature = "chat",
        completionTokens = completionTokens,
        costUsd = costUsd,
        durationMs = durationMs,
        firstTokenMs = firstTokenMs,
        ok = ok
    )
}
