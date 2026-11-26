package dev.chronotable.core.domain

import dev.chronotable.core.model.Course
import dev.chronotable.core.model.Semester
import dev.chronotable.core.model.Timetable
import dev.chronotable.core.store.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

/**
 * 领域层回归测试：界面显示什么，全部由 [ScheduleDomain] 决定，所以这里必须卡死。
 * 一旦有人再去 UI 里"顺手算一下第几周"，这里的用例就会先红。
 */
class ScheduleDomainTest {

    // 2026-08-31 是第 1 周的周一；2026-11-25 周三 = 第 13 周
    private val firstMonday = LocalDate.of(2026, 8, 31)

    private val timetable = Timetable(
        semester = Semester(name = "2026-2027 学年 第 1 学期", firstMonday = firstMonday.toString()),
        courses = listOf(
            Course(1, "软件工程", weekday = 1, startSlot = 3, endSlot = 4, weeks = (1..10).toList()),
            Course(2, "操作系统", weekday = 1, startSlot = 5, endSlot = 6, weeks = (11..13).toList()),
            Course(3, "大学体育", weekday = 5, startSlot = 5, endSlot = 6, weeks = listOf(3)),
        ),
    )

    private val settings = Settings(firstMondayOverride = firstMonday.toString())

    @Test
    fun weekFollowsToday() {
        val v = ScheduleDomain.resolve(timetable, settings, LocalDate.of(2026, 11, 25), LocalTime.of(21, 0), null)
        assertEquals(13, v.currentWeek)
        assertEquals(13, v.week)
        assertTrue(v.isCurrentWeek)
        assertFalse(v.weekPinned)
    }

    @Test
    fun pinnedWeekWins() {
        val v = ScheduleDomain.resolve(timetable, settings, LocalDate.of(2026, 11, 25), LocalTime.of(21, 0), 3)
        assertEquals(3, v.week)
        assertTrue(v.weekPinned)
        // 第 3 周：周二（周一是 0 基的 1）只有软件工程；大学体育排在 weekday=5（周六）
        assertEquals(listOf(0, 1, 0, 0, 0, 1, 0), v.perDayCount)
    }

    @Test
    fun pinnedWeekIsClamped() {
        val v = ScheduleDomain.resolve(timetable, settings, LocalDate.of(2026, 11, 25), LocalTime.of(9, 0), 999)
        assertEquals(v.maxWeek, v.week)
        // 开学日期未知时也不会崩，只是第几周算不出来
        val noDate = timetable.copy(semester = Semester(name = ""))
        val v2 = ScheduleDomain.resolve(noDate, Settings(), LocalDate.of(2026, 11, 25), LocalTime.of(9, 0), null)
        assertNull(v2.currentWeek)
        assertEquals(1, v2.week)
        assertTrue(v2.needStartDate)
    }

    @Test
    fun hiddenWeekendShrinksColumns() {
        val v = ScheduleDomain.resolve(
            timetable,
            settings.copy(showWeekend = false),
            LocalDate.of(2026, 11, 25),
            LocalTime.of(9, 0),
            null,
        )
        assertEquals(5, v.dayCount)
        assertEquals(5, v.perDayCount.size)
    }

    @Test
    fun currentSlotIndexFollowsClock() {
        // 凤阳/龙湖作息第 1 节 08:00–08:45，第 2 节 08:55–09:40
        val v = ScheduleDomain.resolve(timetable, settings, LocalDate.of(2026, 11, 25), LocalTime.of(8, 20), null)
        assertEquals(0, v.currentSlotIndex)
        val noon = ScheduleDomain.resolve(timetable, settings, LocalDate.of(2026, 11, 25), LocalTime.of(12, 30), null)
        assertEquals(-1, noon.currentSlotIndex)
    }

    @Test
    fun weeksWithCoursesCoverUnion() {
        val v = ScheduleDomain.resolve(timetable, settings, LocalDate.of(2026, 11, 25), LocalTime.of(9, 0), null)
        assertEquals((1..13).toSet(), v.weeksWithCourses)
    }
}