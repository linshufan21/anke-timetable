package dev.chronotable.core.domain

import dev.chronotable.core.model.Course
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
 * 领域层的回归测试，重点覆盖本轮改动引入的行为：
 *  - 同格多课必须合并成一张卡（否则后画的会把前面的盖住，用户"看不见"那门课）；
 *  - 选择条高亮（pinnedWeek）与网格内容（week）可以短暂不同，用于切换动效；
 *  - 按周索引跟着课表实例走，不再有全局单槽缓存。
 */
class ScheduleDomainResolveTest {

    private val today = LocalDate.of(2026, 11, 25) // 周三，第 13 周

    private fun timetable(vararg courses: Course) = Timetable(
        courses = courses.toList(),
        semester = dev.chronotable.core.model.Semester(name = "2026-2027 学年 第 1 学期", firstMonday = "2026-08-31"),
    )

    private fun course(
        id: Long,
        name: String,
        weekday: Int,
        from: Int,
        to: Int,
        weeks: List<Int> = (1..16).toList(),
    ) = Course(id, name, weekday = weekday, startSlot = from, endSlot = to, weeks = weeks)

    @Test
    fun currentWeekIsThirteen() {
        val view = ScheduleDomain.resolve(timetable(), Settings(), today, LocalTime.NOON, selectedWeek = null)
        assertEquals(13, view.currentWeek)
        assertEquals(13, view.week)
        assertFalse(view.weekPinned)
        assertTrue(view.isCurrentWeek)
    }

    @Test
    fun sameSlotCoursesAreNestedIntoOneCard() {
        val t = timetable(
            course(1, "数据库原理", 0, 3, 4),
            course(2, "数据库原理（上机）", 0, 3, 4),
            course(3, "编译原理", 0, 3, 4, weeks = listOf(1, 2)), // 第 13 周没有这门课
        )
        val view = ScheduleDomain.resolve(t, Settings(), today, LocalTime.NOON, null)
        val cards = view.cardsOn(0)
        assertEquals(1, cards.size)
        assertEquals(2, cards.first().entries.size)
        assertEquals("数据库原理", cards.first().name)
    }

    @Test
    fun adjacentSlotsAreNotNested() {
        val t = timetable(
            course(1, "操作系统", 1, 1, 2),
            course(2, "软件工程", 1, 3, 4),
        )
        val view = ScheduleDomain.resolve(t, Settings(), today, LocalTime.NOON, null)
        assertEquals(2, view.cardsOn(1).size)
    }

    /**
     * 没有手动选周（selectedWeek = null）时，周次必须完全由「今天」决定。
     * 这是"本周跟随时间线"的契约：同一天换任何时刻，结果都一样；
     * 日期往后一周，周次就自动 +1。
     */
    @Test
    fun weekFollowsTodayWhenNotPicked() {
        val t = timetable(course(1, "操作系统", 1, 1, 2))

        // 周三 13 周
        val wed = ScheduleDomain.resolve(t, Settings(), today, LocalTime.of(10, 0), selectedWeek = null)
        assertEquals(13, wed.currentWeek)
        assertEquals(13, wed.week)

        // 同一周的周日，仍然是 13
        val sun = ScheduleDomain.resolve(t, Settings(), today.plusDays(4), LocalTime.of(22, 0), selectedWeek = null)
        assertEquals(13, sun.week)

        // 下周一，自动变成 14（不需要任何用户操作）
        val nextMon = ScheduleDomain.resolve(t, Settings(), today.plusDays(5), LocalTime.of(8, 0), selectedWeek = null)
        assertEquals(14, nextMon.week)
        assertEquals(14, nextMon.currentWeek)
        assertTrue(nextMon.isCurrentWeek)
    }

    /** 手动选了周就停在那一周，不受今天影响 */
    @Test
    fun manualPickOverridesToday() {
        val t = timetable(course(1, "操作系统", 1, 1, 2))
        val view = ScheduleDomain.resolve(t, Settings(), today, LocalTime.NOON, selectedWeek = 15)
        assertEquals(15, view.week)
        assertEquals(13, view.currentWeek)
        assertFalse(view.isCurrentWeek)
    }

    @Test
    fun selectedWeekIsClampedToTimetableRange() {
        val t = timetable(course(1, "A", 0, 1, 2, weeks = listOf(1, 2, 3)))
        val view = ScheduleDomain.resolve(t, Settings(), today, LocalTime.NOON, selectedWeek = 99)
        assertEquals(3, view.week)
        assertEquals(3, view.maxWeek)
    }

    @Test
    fun weekendToggleChangesDayCount() {
        val t = timetable(course(1, "体育", 5, 5, 6))
        val week7 = ScheduleDomain.resolve(t, Settings(showWeekend = true), today, LocalTime.NOON, null)
        val week5 = ScheduleDomain.resolve(t, Settings(showWeekend = false), today, LocalTime.NOON, null)
        assertEquals(7, week7.dayCount)
        assertEquals(5, week5.dayCount)
        assertEquals(1, week7.cardsOn(5).size)
        assertEquals(0, week5.cardsOn(5).size)
    }

    @Test
    fun indexIsSharedAcrossResolves() {
        val t = timetable(course(1, "A", 0, 1, 2))
        val a = t.index
        val b = t.index
        assertTrue("同一课表实例的索引必须是同一个对象（否则每次切周都重排整张表）", a === b)
    }

    @Test
    fun emptyTimetableStillResolves() {
        val view = ScheduleDomain.resolve(null, Settings(), today, LocalTime.NOON, null)
        assertNull(view.firstMonday)
        assertTrue(view.cards.isEmpty())
        assertFalse(view.needStartDate)
        assertEquals(Timetable.DEFAULT_MAX_WEEK, view.maxWeek)
    }

    @Test
    fun firstMondayOverrideWinsOverSemester() {
        val view = ScheduleDomain.resolve(
            timetable = timetable(),
            settings = Settings(firstMondayOverride = "2026-08-24"),
            today = today,
            now = LocalTime.NOON,
            selectedWeek = null,
        )
        assertEquals(LocalDate.of(2026, 8, 24), view.firstMonday)
        assertEquals(14, view.currentWeek)
    }

    @Test
    fun dateOfDayUsesResolvedWeek() {
        val view = ScheduleDomain.resolve(timetable(), Settings(), today, LocalTime.NOON, selectedWeek = 13)
        assertEquals(LocalDate.of(2026, 11, 23), view.dateOf(0))
        assertEquals(LocalDate.of(2026, 11, 25), view.dateOf(2))
    }
}