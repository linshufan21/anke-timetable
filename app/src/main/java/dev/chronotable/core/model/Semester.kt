package dev.chronotable.core.model

import java.time.LocalDate

/** 一个学期 */
data class Semester(
    val name: String = "",
    /** 第 1 周的周一，ISO yyyy-MM-dd；空串表示未知 */
    val firstMonday: String = "",
    val id: String = "",
) {
    val startDate: LocalDate? get() = runCatching { LocalDate.parse(firstMonday) }.getOrNull()
    val known: Boolean get() = startDate != null
}

/**
 * 一整张课表。
 *
 * ## 为什么这里要自带索引
 *
 * 以前"按周分组"的索引放在领域层的一个全局单槽缓存里（`ScheduleDomain.cached`）：
 * 换个入口（预览、详情、测试）就会重建，而且 `courses.filter { it.activeOn(week) }`
 * 这种写法在 `ScheduleView` 之外的地方又各写了一遍。现在索引跟着**课表实例**走：
 *
 *  - 课表是不可变值，`by lazy` 一构建就不再失效，**全局只有一份**；
 *  - 索引的构建落在第一次访问它的线程上 —— 冷启动预热时已经在 IO 线程算好，
 *    首帧点周次胶囊只需一次哈希查表；
 *  - 按星期也建好索引，课程详情、网格都能直接取，不再重复过滤。
 */
data class Timetable(
    val semester: Semester = Semester(),
    val courses: List<Course> = emptyList(),
    /** 每天各节的作息 */
    val slots: List<BellSlot> = BellSlot.forCampus(Campus.FENGYANG),
    val importedAt: Long = 0L,
    val source: String = "",
) {
    val isEmpty: Boolean get() = courses.isEmpty()

    /** 课表覆盖到的最大周次（没有课程时给一个保守的上界，供周次选择条使用） */
    val lastWeek: Int get() = courses.flatMap { it.weeks }.maxOrNull() ?: DEFAULT_MAX_WEEK

    /** 按周 / 按星期的分组索引，首次访问时构建一次 */
    val index: TimetableIndex by lazy(LazyThreadSafetyMode.PUBLICATION) { TimetableIndex(courses) }

    /** 某一周的全部排课，已按 (星期, 起始节) 排序 */
    fun coursesIn(week: Int): List<Course> = index.onWeek(week)

    /** 某一周某一天的排课，已按起始节排序 */
    fun coursesOn(weekday: Weekday, week: Int): List<Course> = index.onDay(weekday).filter { it.activeOn(week) }

    companion object {
        /** 课表里没有任何课程时，周次选择条默认显示到第几周 */
        const val DEFAULT_MAX_WEEK = 20
    }
}

/**
 * 课表的预计算索引。构造是 O(课程数 × 周数)，之后每次查询是 O(1) 或 O(当周课程数)。
 */
class TimetableIndex(courses: List<Course>) {

    private val byWeekday: List<List<Course>> =
        List(7) { day -> courses.filter { it.weekday == day }.sortedBy { it.startSlot } }

    private val byWeek: Map<Int, List<Course>> = run {
        val buckets = LinkedHashMap<Int, MutableList<Course>>()
        for (c in courses) {
            for (w in c.weeks) buckets.getOrPut(w) { ArrayList() }.add(c)
        }
        buckets.mapValues { (_, list) -> list.sortedWith(ORDER) }
    }

    private val everyWeek: List<Course> = courses.filter { it.weeks.isEmpty() }.sortedWith(ORDER)

    /** 有课的全部周次（不含"每周都有"的课） */
    val weeksWithCourses: Set<Int> = byWeek.keys

    fun onDay(day: Weekday): List<Course> = byWeekday.getOrElse(day) { emptyList() }

    fun onWeek(week: Int): List<Course> {
        val special = byWeek[week]
        return when {
            everyWeek.isEmpty() -> special.orEmpty()
            special == null -> everyWeek
            else -> (special + everyWeek).sortedWith(ORDER)
        }
    }

    /** 每天（0…dayCount-1）有几门课 */
    fun perDayCount(week: Int, dayCount: Int): List<Int> =
        List(dayCount) { day -> onWeek(week).count { it.weekday == day } }

    private companion object {
        val ORDER = compareBy<Course>({ it.weekday }, { it.startSlot })
    }
}

/**
 * 学校作息表。
 *
 * 数据来源：安徽科技工程大学教务处《2026-2027 学年度校历》官方附件中的作息时间表。
 * 注意学校有**两套**作息，取决于校区：
 *  - 龙湖/凤阳校区：第 1 节 08:00
 *  - 滁州校区：第 1 节 08:20
 */
enum class Campus(
    /** 完整名称，用于设置页副标题与切换提示 */
    val label: String,
    val firstStartMinute: Int,
    /** 分段按钮上的短名称（完整名称太长放不下） */
    val shortLabel: String,
) {
    /** 龙湖校区 / 凤阳校区（默认）。枚举名与存储值保持 FENGYANG，兼容旧设置 */
    FENGYANG("龙湖/凤阳校区", 8 * 60, "龙湖/凤阳"),

    /** 滁州校区：整体后移 20 分钟 */
    CHUZHOU("滁州校区", 8 * 60 + 20, "滁州"),
    ;

    companion object {
        fun of(name: String?): Campus = entries.firstOrNull { it.name == name } ?: FENGYANG
    }
}

/** 一节课的作息：从第 [start] 分钟开始，到第 [end] 分钟结束 */
data class BellSlot(val start: Int, val end: Int) {

    val startText: String get() = "%02d:%02d".format(start / 60, start % 60)
    val endText: String get() = "%02d:%02d".format(end / 60, end % 60)
    val label: String get() = "$startText–$endText"

    /** 此刻是否正在上这一节 */
    fun contains(minuteOfDay: Int): Boolean = minuteOfDay in start until end

    companion object {

        /**
         * 官方《2026-2027 学年度校历》作息时间表：
         * ```
         * 节次   凤阳 / 龙湖校区        滁州校区
         *  1     08:00-08:45          08:20-09:05
         *  2     08:55-09:40          09:15-10:00
         *  3     10:00-10:45          10:20-11:05
         *  4     10:55-11:40          11:15-12:00
         *  5     14:00-14:45          13:30-14:15
         *  6     14:55-15:40          14:25-15:10
         *  7     16:00-16:45          15:30-16:15
         *  8     16:55-17:40          16:25-17:10
         *  9     19:00-19:45          18:30-19:15
         * 10     19:55-20:40          19:25-20:10
         * 11     20:50-21:35          20:20-21:05
         * 12     21:45-22:30          21:15-22:00
         * ```
         * 两个校区**不能整体平移**：滁州午休只有 90 分钟，下午第五节早半小时。
         */
        private val FENGYANG_TABLE = listOf(
            8 * 60 to 8 * 60 + 45,
            8 * 60 + 55 to 9 * 60 + 40,
            10 * 60 to 10 * 60 + 45,
            10 * 60 + 55 to 11 * 60 + 40,
            14 * 60 to 14 * 60 + 45,
            14 * 60 + 55 to 15 * 60 + 40,
            16 * 60 to 16 * 60 + 45,
            16 * 60 + 55 to 17 * 60 + 40,
            19 * 60 to 19 * 60 + 45,
            19 * 60 + 55 to 20 * 60 + 40,
            20 * 60 + 50 to 21 * 60 + 35,
            21 * 60 + 45 to 22 * 60 + 30,
        )

        private val CHUZHOU_TABLE = listOf(
            8 * 60 + 20 to 9 * 60 + 5,
            9 * 60 + 15 to 10 * 60,
            10 * 60 + 20 to 11 * 60 + 5,
            11 * 60 + 15 to 12 * 60,
            13 * 60 + 30 to 14 * 60 + 15,
            14 * 60 + 25 to 15 * 60 + 10,
            15 * 60 + 30 to 16 * 60 + 15,
            16 * 60 + 25 to 17 * 60 + 10,
            18 * 60 + 30 to 19 * 60 + 15,
            19 * 60 + 25 to 20 * 60 + 10,
            20 * 60 + 20 to 21 * 60 + 5,
            21 * 60 + 15 to 22 * 60,
        )

        fun forCampus(campus: Campus): List<BellSlot> {
            val table = if (campus == Campus.CHUZHOU) CHUZHOU_TABLE else FENGYANG_TABLE
            return table.map { (s, e) -> BellSlot(s, e) }
        }

        /** 兼容旧代码：龙湖/凤阳校区默认表 */
        val DEFAULT_12: List<BellSlot> get() = forCampus(Campus.FENGYANG)
    }
}