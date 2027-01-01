package com.dskapp.data.schedule

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/**
 * Pure scheduling math. Kept free of Android types so it can be unit tested on the JVM.
 */
object ScheduleCalc {

    val ZONE: ZoneId = ZoneId.of("Asia/Seoul")

    private val DAY_NAMES = charArrayOf('월', '화', '수', '목', '금', '토', '일')

    /** Weekday numbers 1..5 (Mon..Fri), used for the "평일" description. */
    private val WEEKDAYS: Set<Int> = setOf(1, 2, 3, 4, 5)

    /** Weekend numbers 6 and 7, used for the "주말" description. */
    private val WEEKEND: Set<Int> = setOf(6, 7)

    /**
     * Returns the first trigger strictly after [now], or null when the task cannot run.
     *
     * Strict inequality matters: a trigger exactly equal to "now" has already fired.
     */
    fun nextRun(task: ScheduledTask, now: ZonedDateTime): ZonedDateTime? {
        if (!task.enabled || task.days.isEmpty()) return null
        if (task.maxRuns != null && task.runCount >= task.maxRuns) return null

        val local = now.withZoneSameInstant(ZONE)
        val today = local.toLocalDate().toEpochDay()
        val first = maxOf(today, task.startDay ?: today)
        // The first matching week begins within everyWeeks weeks; one more day covers "later today is over".
        for (day in first..first + 7L * task.everyWeeks.coerceIn(1, MAX_WEEKS) + 7) {
            if (task.endDay != null && day > task.endDay) return null
            if (!runsOn(task, day)) continue
            timesOf(task).map { LocalDate.ofEpochDay(day).atStartOfDay().plusMinutes(it.toLong()).atZone(ZONE) }
                .firstOrNull { it.isAfter(local) }?.let { return it }
        }
        return null
    }

    private fun runsOn(task: ScheduledTask, day: Long): Boolean {
        val date = LocalDate.ofEpochDay(day)
        if (date.dayOfWeek.value !in task.days) return false
        val every = task.everyWeeks.coerceIn(1, MAX_WEEKS)
        // Weeks are counted from Monday, so that several days of one week belong together.
        fun week(of: LocalDate) = Math.floorDiv(of.toEpochDay() - (of.dayOfWeek.value - 1), 7L)
        return Math.floorMod(week(date) - week(LocalDate.ofEpochDay(task.startDay ?: 4L)), every.toLong()) == 0L
    }

    /** Minutes of the day at which the task runs. */
    private fun timesOf(task: ScheduledTask): List<Int> {
        val first = task.hour * 60 + task.minute
        val step = task.everyHours?.coerceIn(1, 23) ?: return listOf(first)
        return (first until 24 * 60 step step * 60).toList()
    }

    private const val MAX_WEEKS = 8

    /** Human readable schedule, e.g. "매일 08:00", "평일 07:30" or "월·수·금 18:30". */
    fun describe(task: ScheduledTask): String {
        val time = String.format(Locale.KOREA, "%02d:%02d", task.hour, task.minute)
        val days = task.days
        val prefix = when {
            days.isEmpty() -> return "없음 $time"
            days == ScheduledTask.ALL_DAYS -> "매일"
            days == WEEKDAYS -> "평일"
            days == WEEKEND -> "주말"
            else -> days.sorted().joinToString("·") { DayOfWeek.of(it).let { d -> DAY_NAMES[d.value - 1].toString() } }
        }
        val rhythm = if (task.everyWeeks > 1) "${task.everyWeeks}주마다 " else ""
        val hours = task.everyHours?.let { "부터 ${it}시간마다" }.orEmpty()
        val end = when {
            task.maxRuns == 1 -> " · 한 번만"
            task.maxRuns != null -> " · ${task.runCount}/${task.maxRuns}번 실행"
            task.endDay != null -> LocalDate.ofEpochDay(task.endDay).let { " · ${it.monthValue}월 ${it.dayOfMonth}일까지" }
            else -> ""
        }
        return "$rhythm$prefix $time$hours$end"
    }

    /** Display form such as "11월 3일 (월) 08:00". */
    fun formatWhen(time: ZonedDateTime): String {
        val local = time.withZoneSameInstant(ZONE)
        val day = DAY_NAMES[local.dayOfWeek.value - 1]
        return String.format(
            Locale.KOREA,
            "%d월 %d일 (%s) %02d:%02d",
            local.monthValue,
            local.dayOfMonth,
            day.toString(),
            local.hour,
            local.minute
        )
    }
}
