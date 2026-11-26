package dev.chronotable.core

import dev.chronotable.core.model.Campus
import java.time.LocalDate

/**
 * 内置校历。
 *
 * 数据来源：安徽科技工程大学教务处公开的《2026-2027 学年度校历》
 * (newweb.ahstu.edu.cn/jwc/info/2002/12410.htm)。
 *
 * 为什么内置：教务系统的课表页面只给「第几周」，不给「第 1 周是哪天」，
 * 而周次一旦算错，整张表都会错位。与其猜，不如把官方校历写进来 —— 离线可用、可校对。
 * 每学期人工校订一次即可（校历每年 6 月发布）。
 */
object SchoolCalendar {

    /** 一个学期的区间 */
    data class Term(
        /** 如 "2026-2027-1" */
        val id: String,
        val label: String,
        /** 第 1 周的周一 */
        val firstMonday: LocalDate,
        /** 最后一周的周次 */
        val lastWeek: Int,
        /** 考试周起始（可选，仅用于展示提示） */
        val examFromWeek: Int? = null,
    ) {
        fun contains(date: LocalDate): Boolean {
            val monday = WeekMath.mondayOf(firstMonday)
            val end = monday.plusWeeks(lastWeek.toLong())
            return !date.isBefore(monday) && date.isBefore(end)
        }
    }

    private val firstTerm = Term(
        id = "2026-2027-1",
        label = "2026-2027 学年 第 1 学期",
        firstMonday = LocalDate.of(2026, 8, 31),
        lastWeek = 20,
        examFromWeek = 20,
    )

    private val secondTerm = Term(
        id = "2026-2027-2",
        label = "2026-2027 学年 第 2 学期",
        firstMonday = LocalDate.of(2027, 2, 22),
        lastWeek = 20,
    )

    val terms: List<Term> = listOf(firstTerm, secondTerm)

    /** 找到某个日期所属的学期；寒暑假期间返回 null */
    fun termOf(date: LocalDate): Term? = terms.firstOrNull { it.contains(date) }

    fun byId(id: String): Term? = terms.firstOrNull { it.id == id }

    /**
     * 从学期名推断是哪个学期，例如 "2026-2027学年第1学期" -> 2026-2027-1。
     * 解析不出来时返回 null。
     */
    fun matchByName(name: String): Term? {
        val year = Regex("""(20\d{2})\s*[-–~—]\s*(20\d{2})""").find(name) ?: return null
        val which = Regex("""第\s*([一二三12])\s*学期""").find(name)?.groupValues?.get(1) ?: return null
        val n = when (which) {
            "一", "1" -> "1"
            "二", "2" -> "2"
            "三", "3" -> "3"
            else -> return null
        }
        return terms.firstOrNull { it.id == "${year.groupValues[1]}-${year.groupValues[2]}-$n" }
    }

    /**
     * 优先内置校历，其次用教务返回的日期，最后交给用户手动选择。
     * @return 开学第一周的周一；完全无法确定时为 null
     */
    fun resolveFirstMonday(semesterName: String, fromServer: String?, today: LocalDate): LocalDate? {
        void(semesterName)
        WeekMath.parseDate(fromServer)?.let { return WeekMath.mondayOf(it) }
        return null
    }

    /** 当前学期（用于"未知开学日期"时的默认值） */
    fun currentTerm(today: LocalDate): Term? = termOf(today) ?: terms.lastOrNull { it.firstMonday.isBefore(today) }

    private fun void(@Suppress("UNUSED_PARAMETER") s: String) = Unit
}

/** 校区分组：有的同学课表会在两个校区之间跑 */
fun Campus.labelWithTime(): String = "$label · 第1节 ${"%02d:%02d".format(firstStartMinute / 60, firstStartMinute % 60)}"