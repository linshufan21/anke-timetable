package dev.chronotable.core

import dev.chronotable.core.model.Course
import dev.chronotable.core.model.Timetable
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit

/** 周次 / 日期计算。纯函数，全部可单测。 */
object WeekMath {

    fun mondayOf(date: LocalDate): LocalDate = date.with(DayOfWeek.MONDAY)

    fun parseDate(text: String?): LocalDate? =
        text?.trim()?.takeIf { it.length >= 8 }?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }

    /** 今天属于第几周；开学日期未知时返回 null */
    fun currentWeek(today: LocalDate, firstMonday: LocalDate?): Int? {
        firstMonday ?: return null
        val diff = ChronoUnit.DAYS.between(mondayOf(firstMonday), mondayOf(today))
        return (diff / 7).toInt() + 1
    }

    fun dateOf(firstMonday: LocalDate?, week: Int, weekday: Int): LocalDate? =
        firstMonday?.let { mondayOf(it).plusWeeks((week - 1).toLong()).plusDays(weekday.toLong()) }

    /** 0 = 周一 … 6 = 周日 */
    fun weekdayIndex(date: LocalDate): Int = date.dayOfWeek.value - 1
}

/** 由当前时间推算「正在上第几节 / 是否在上课」，供网格上的时间线使用。 */
object NowLine {

    /**
     * @return 以「小节序号（0 基）」为单位的浮点位置；不在任何课内时返回 null。
     *         例如第 1 节过了一半 -> 0.5
     */
    fun position(t: Timetable, now: LocalTime): Float? {
        val minutes = now.hour * 60 + now.minute
        val slots = t.slots
        for ((i, s) in slots.withIndex()) {
            if (minutes in s.start until s.end) {
                val span = (s.end - s.start).coerceAtLeast(1)
                return i + (minutes - s.start).toFloat() / span
            }
        }
        return null
    }

    /** 当前时间落在第几节（0 基）；不在任何课上时返回 -1 */
    fun slotIndex(t: Timetable, now: LocalTime): Int {
        val minutes = now.hour * 60 + now.minute
        return t.slots.indexOfFirst { minutes in it.start until it.end }
    }

    /**
     * 网格上「现在」的连续坐标，以小节为单位（行高 × 该值 = 线的 Y 位置）。
     *
     * 只在**上课时间之外**（课间 / 午休 / 晚休）才值得画这条线：
     *  - 正在上课（含 22:30 之后这一天早已结束）时返回 null ——
     *    此时线会压在课程块上，既不准确也不好看；
     *  - 早于第 1 节开始、或晚于最后一节结束时也返回 null。
     *
     * 这样只会在「刚下课、还没上下一节」这种真实空档里出现一条细线。
     */
    fun continuousPosition(t: Timetable, now: LocalTime): Float? {
        val minutes = now.hour * 60 + now.minute
        val slots = t.slots
        if (slots.isEmpty()) return null
        if (minutes < slots.first().start || minutes > slots.last().end) return null
        // 正在上课：不画
        if (slots.any { minutes in it.start until it.end }) return null
        // 课间：从上一节结束插值到下一节开始
        for ((i, s) in slots.withIndex()) {
            val next = slots.getOrNull(i + 1) ?: continue
            if (minutes in s.end until next.start) {
                val span = (next.start - s.end).coerceAtLeast(1)
                return i + 1 + (minutes - s.end).toFloat() / span
            }
        }
        return null
    }
}

/** 课程展示用的辅助函数（保持纯逻辑，便于测试） */
object CourseText {

    val WEEKDAYS = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
    val WEEKDAYS_SHORT = listOf("一", "二", "三", "四", "五", "六", "日")

    fun weekday(index: Int): String = WEEKDAYS.getOrElse(index) { "" }

    fun weekdayShort(index: Int): String = WEEKDAYS_SHORT.getOrElse(index) { "" }

    fun compressWeeks(w: List<Int>): String {
        if (w.isEmpty()) return "每周"
        val sb = StringBuilder()
        var i = 0
        while (i < w.size) {
            var j = i
            while (j + 1 < w.size && w[j + 1] == w[j] + 1) j++
            if (sb.isNotEmpty()) sb.append(',')
            sb.append(w[i])
            if (j > i) sb.append('-').append(w[j])
            i = j + 1
        }
        return sb.toString()
    }
}
