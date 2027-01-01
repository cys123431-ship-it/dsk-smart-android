package com.dskapp.data.schedule

import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScheduleCalcTest {

    private val mondayMorning = ZonedDateTime.of(2026, 11, 2, 7, 0, 0, 0, ScheduleCalc.ZONE)

    private fun task(
        hour: Int,
        minute: Int,
        days: Set<Int> = ScheduledTask.ALL_DAYS,
        enabled: Boolean = true
    ) = ScheduledTask(
        id = "t1",
        name = "테스트",
        prompt = "안녕",
        hour = hour,
        minute = minute,
        days = days,
        enabled = enabled
    )

    @Test
    fun dailyLaterToday() {
        val next = ScheduleCalc.nextRun(task(8, 0), mondayMorning)
        assertEquals(ZonedDateTime.of(2026, 11, 2, 8, 0, 0, 0, ScheduleCalc.ZONE), next)
    }

    @Test
    fun dailyEarlierGoesToTomorrow() {
        val next = ScheduleCalc.nextRun(task(6, 0), mondayMorning)
        assertEquals(ZonedDateTime.of(2026, 11, 3, 6, 0, 0, 0, ScheduleCalc.ZONE), next)
    }

    @Test
    fun exactlyNowIsStrictlyAfter() {
        val next = ScheduleCalc.nextRun(task(7, 0), mondayMorning)
        assertEquals(ZonedDateTime.of(2026, 11, 3, 7, 0, 0, 0, ScheduleCalc.ZONE), next)
    }

    @Test
    fun weekdaysSkipWeekend() {
        val friday = ZonedDateTime.of(2026, 11, 6, 7, 30, 0, 0, ScheduleCalc.ZONE)
        val next = ScheduleCalc.nextRun(task(7, 0, days = setOf(1, 2, 3, 4, 5)), friday)
        assertEquals(ZonedDateTime.of(2026, 11, 9, 7, 0, 0, 0, ScheduleCalc.ZONE), next)
    }

    @Test
    fun sundayOnly() {
        val next = ScheduleCalc.nextRun(task(8, 0, days = setOf(7)), mondayMorning)
        assertEquals(ZonedDateTime.of(2026, 11, 8, 8, 0, 0, 0, ScheduleCalc.ZONE), next)
    }

    @Test
    fun disabledReturnsNull() {
        assertNull(ScheduleCalc.nextRun(task(8, 0, enabled = false), mondayMorning))
    }

    @Test
    fun emptyDaysReturnsNull() {
        assertNull(ScheduleCalc.nextRun(task(8, 0, days = emptySet()), mondayMorning))
    }

    @Test
    fun describeAllDays() {
        assertEquals("매일 08:00", ScheduleCalc.describe(task(8, 0)))
    }

    @Test
    fun describeWeekdays() {
        assertEquals("평일 07:30", ScheduleCalc.describe(task(7, 30, days = setOf(1, 2, 3, 4, 5))))
    }

    @Test
    fun describeWeekend() {
        assertEquals("주말 10:00", ScheduleCalc.describe(task(10, 0, days = setOf(6, 7))))
    }

    @Test
    fun describeCustomDays() {
        assertEquals("월·수·금 18:30", ScheduleCalc.describe(task(18, 30, days = setOf(1, 3, 5))))
    }

    @Test
    fun formatWhenMonday() {
        val whenTime = ZonedDateTime.of(2026, 11, 2, 8, 0, 0, 0, ScheduleCalc.ZONE)
        assertEquals("11월 2일 (월) 08:00", ScheduleCalc.formatWhen(whenTime))
    }

    @Test
    fun utcNowConvertedToKorea() {
        val utc = ZonedDateTime.of(2026, 11, 1, 23, 0, 0, 0, ZoneOffset.UTC)
        val next = ScheduleCalc.nextRun(task(8, 0), utc)
        // 2026-11-01T23:00Z is exactly 2026-11-02 08:00 KST, so the next run is tomorrow.
        assertEquals(ZonedDateTime.of(2026, 11, 3, 8, 0, 0, 0, ScheduleCalc.ZONE), next)
    }

    private fun day(month: Int, day: Int) = LocalDate.of(2026, month, day).toEpochDay()

    private fun at(month: Int, day: Int, hour: Int, minute: Int = 0) = ZonedDateTime.of(2026, month, day, hour, minute, 0, 0, ScheduleCalc.ZONE)

    @Test
    fun everyOtherWeekCountsFromTheStartDay() {
        val biweekly = task(8, 0, days = setOf(1, 3)).copy(everyWeeks = 2, startDay = day(11, 2))
        assertEquals(at(11, 2, 8), ScheduleCalc.nextRun(biweekly, mondayMorning))
        // Wednesday of the same week still belongs to it; the week after is skipped.
        assertEquals(at(11, 4, 8), ScheduleCalc.nextRun(biweekly, at(11, 2, 9)))
        assertEquals(at(11, 16, 8), ScheduleCalc.nextRun(biweekly, at(11, 4, 9)))
    }

    @Test
    fun everyFourWeeksIsFoundFromTheWeekAfter() {
        val task = task(8, 0, days = setOf(1)).copy(everyWeeks = 4, startDay = day(11, 2))
        assertEquals(at(11, 30, 8), ScheduleCalc.nextRun(task, at(11, 2, 8)))
    }

    @Test
    fun severalTimesADay() {
        val task = task(9, 30).copy(everyHours = 6)
        assertEquals(at(11, 2, 9, 30), ScheduleCalc.nextRun(task, mondayMorning))
        assertEquals(at(11, 2, 15, 30), ScheduleCalc.nextRun(task, at(11, 2, 9, 30)))
        assertEquals(at(11, 2, 21, 30), ScheduleCalc.nextRun(task, at(11, 2, 16)))
        assertEquals(at(11, 3, 9, 30), ScheduleCalc.nextRun(task, at(11, 2, 22)))
    }

    @Test
    fun startsAndEndsOnTheChosenDays() {
        assertEquals(at(11, 10, 8), ScheduleCalc.nextRun(task(8, 0).copy(startDay = day(11, 10)), mondayMorning))
        val ending = task(8, 0).copy(endDay = day(11, 2))
        assertEquals(at(11, 2, 8), ScheduleCalc.nextRun(ending, mondayMorning))
        assertNull(ScheduleCalc.nextRun(ending, at(11, 2, 8)))
    }

    @Test
    fun stopsAfterTheLastRun() {
        assertNull(ScheduleCalc.nextRun(task(8, 0).copy(maxRuns = 1, runCount = 1), mondayMorning))
        assertEquals(at(11, 2, 8), ScheduleCalc.nextRun(task(8, 0).copy(maxRuns = 1), mondayMorning))
    }

    @Test
    fun tasksSavedByOlderVersionsKeepRunningAsBefore() {
        val saved = """{"id":"a","name":"n","prompt":"p","hour":8,"minute":0}"""
        val task = Json { ignoreUnknownKeys = true }.decodeFromString(ScheduledTask.serializer(), saved)
        assertEquals(at(11, 2, 8), ScheduleCalc.nextRun(task, mondayMorning))
    }
}
