package dev.chronotable.core.domain

import dev.chronotable.core.NowLine
import dev.chronotable.core.WeekMath
import dev.chronotable.core.model.Campus
import dev.chronotable.core.model.Course
import dev.chronotable.core.model.Timetable
import dev.chronotable.core.store.Settings
import java.time.LocalDate
import java.time.LocalTime

/**
 * 领域层：**唯一**负责"从原始状态推导出界面需要的量"的地方。
 *
 * 以前这些计算散落在 `UiState`（firstMonday / currentWeek / maxWeek）和各个 Composable 里，
 * 于是同一件事有两份实现、日期一算错就要改好几处。现在统一收敛到这里：
 *
 *  - 纯 Kotlin、不依赖 Android、无副作用 —— 可以直接单测；
 *  - 只吃一份数据快照，吐 [ScheduleView]（一份纯展示模型）；
 *  - 按周分组的结果来自课表自带的 [Timetable.index]，这里不再自己建缓存。
 */
object ScheduleDomain {

    /**
     * 推导「现在应该显示成什么样」。
     *
     * @param timetable 已导入的课表，未导入时为 null
     * @param settings  用户设置（开学日期覆盖、校区、是否显示周末…）
     * @param today     今天
     * @param now       此刻（用于"当前第几节"）
     * @param selectedWeek 用户手动锁定的周次；null 表示跟随今天

     */
    fun resolve(
        timetable: Timetable?,
        settings: Settings,
        today: LocalDate,
        now: LocalTime,
        selectedWeek: Int?,
    ): ScheduleView {
        val firstMonday = resolveFirstMonday(timetable, settings)
        val currentWeek = firstMonday?.let { WeekMath.currentWeek(today, it) }

        // 上界直接读课表（O(课程数)，且只在课表变化时重算一次），
        // 不再走"访问 scheduleView 拿 maxWeek"那条会重排整张表的路径。
        val maxWeek = (timetable?.lastWeek ?: Timetable.DEFAULT_MAX_WEEK).coerceAtLeast(1)
        val week = (selectedWeek ?: currentWeek ?: 1).coerceIn(1, maxWeek)
        val dayCount = if (settings.showWeekend) 7 else 5

        val index = timetable?.index
        val courses = index?.onWeek(week).orEmpty()

        return ScheduleView(
            firstMonday = firstMonday,
            firstMondaySource = firstMondaySource(timetable, settings),
            currentWeek = currentWeek,
            maxWeek = maxWeek,
            week = week,

            weekPinned = selectedWeek != null,
            today = today,
            weekdayToday = WeekMath.weekdayIndex(today),
            dayCount = dayCount,
            coursesOfWeek = courses,
            perDayCount = index?.perDayCount(week, dayCount) ?: List(dayCount) { 0 },
            weeksWithCourses = index?.weeksWithCourses.orEmpty(),
            currentSlotIndex = timetable?.let { NowLine.slotIndex(it, now) } ?: -1,
            campus = Campus.of(settings.campus),
            semesterName = timetable?.semester?.name.orEmpty(),
            needStartDate = timetable != null && firstMonday == null,
            cards = nest(courses),
        )
    }

    /**
     * 同一格子里时间**完全重叠**的排课（例如同一门课的「理论」与「上机」被排在同一时段），
     * 合并成一张卡并排显示，否则后画的那门会把前一门完全盖住 —— 用户就"看不见"它了。
     *
     * 只合并"起止节次相同且星期相同"的，绝不合并相邻或部分重叠的课
     * （部分重叠在教务里不存在，真出现了也应该并排显示而不是叠起来）。
     */
    private fun nest(courses: List<Course>): List<CourseCard> {
        val out = LinkedHashMap<Triple<Int, Int, Int>, MutableList<Course>>()
        for (c in courses) {
            out.getOrPut(Triple(c.weekday, c.startSlot, c.endSlot)) { ArrayList() }.add(c)
        }
        return out.map { (k, list) ->
            CourseCard(
                key = "${k.first}-${k.second}-${k.third}",
                weekday = k.first,
                startSlot = k.second,
                endSlot = k.third,
                entries = list,
            )
        }
    }

    /**
     * 开学第一周周一（B-04）。
     *
     * ## 单一来源 + 自动失效
     *
     * 旧实现的缺陷是**双写源且永不失效**：
     *  - `AppViewModel.setFirstMonday` 同时写 `settings.firstMondayOverride`
     *    和 `timetable.semester.firstMonday` 两处；
     *  - 这里**无条件优先** override，而全工程没有任何清除逻辑。
     *
     * 于是：用户在 2026 秋季学期手动改过一次日期，到 2027 春季学期重新导入课表后，
     * "第几周"仍然按去年的日期算 —— **整学期错位**，而界面上完全看不出来。
     *
     * 现在的规则：
     *  1. `settings.firstMondayOverride` 是唯一权威值，`timetable.semester.firstMonday`
     *     降级为"教务系统给出的只读快照"（`setFirstMonday` 不再写它）；
     *  2. override 只在**写它时的学期**仍然有效时才生效（[firstMondayTermId] 对得上）；
     *  3. 学期变了（或 override 属于旧版本、且课表已带学期 id）就自动忽略 override，
     *     回退到教务快照 —— 不需要用户手动去设置页清理。
     *
     * @return 生效的周一，以及它来自哪里（供设置页展示，让错位可被肉眼发现）
     */
    fun resolveFirstMonday(timetable: Timetable?, settings: Settings): LocalDate? =
        resolveFirstMondaySource(timetable, settings).date

    /** 生效来源，用于设置页显示「来自教务 / 你手动设置」 */
    fun firstMondaySource(timetable: Timetable?, settings: Settings): FirstMondaySource =
        resolveFirstMondaySource(timetable, settings).source

    private fun resolveFirstMondaySource(timetable: Timetable?, settings: Settings): Resolved {
        val manual = WeekMath.parseDate(settings.firstMondayOverride)
        if (manual != null && overrideStillApplies(timetable, settings)) {
            return Resolved(manual, FirstMondaySource.MANUAL)
        }
        val fromSemester = timetable?.semester?.startDate
        return Resolved(fromSemester, if (fromSemester != null) FirstMondaySource.SEMESTER else FirstMondaySource.NONE)
    }

    /**
     * override 是否仍然适用于当前学期。
     *
     *  - 没有 override → 不适用（调用方已先判空）；
     *  - 课表还没导进来 → 保留（用户可能先设日期再导入）；
     *  - 两边都有学期 id 且不同 → **过期**，忽略；
     *  - 课表有 id、override 没记录 id（旧版本数据）→ 无法证明属于本学期，按过期处理，
     *    因为"错整学期"的代价远高于"让用户重设一次"；
     *  - 其余情况（同 id / 都没 id）→ 适用。
     */
    private fun overrideStillApplies(timetable: Timetable?, settings: Settings): Boolean {
        if (timetable == null) return true
        val currentTerm = timetable.semester.id
        if (currentTerm.isBlank()) return true
        return settings.firstMondayTermId == currentTerm
    }

    private data class Resolved(val date: LocalDate?, val source: FirstMondaySource)

    /** 开学日期的来源 */
    enum class FirstMondaySource {
        /** 教务系统 / 校历推断出来的 */
        SEMESTER,

        /** 用户在设置页手动校准的，且属于当前学期 */
        MANUAL,

        /** 还不知道 */
        NONE,
    }
}

/**
 * 一张卡片 = 网格上的一个格子。绝大多数情况 [entries] 只有一条；
 * 只有"同格多课"时才会大于 1。
 */
data class CourseCard(
    /** 稳定的卡片 key（跨周切换时复用同一份 composition） */
    val key: String,
    val weekday: Int,
    val startSlot: Int,
    val endSlot: Int,
    val entries: List<Course>,
) {
    val first: Course get() = entries.first()
    val slotCount: Int get() = (endSlot - startSlot + 1).coerceAtLeast(1)
    val name: String get() = first.name

    /** 不画 [day] 列时应当隐藏（例如关掉周末后周六周日的课） */
    fun visibleIn(dayCount: Int): Boolean = weekday in 0 until dayCount
}

/**
 * 界面层的**纯展示模型**：不含任何计算，Composable 直接读字段就能画。
 *
 * 想让界面里不再出现 `firstMonday?.let { ... }` 这类推导 —— 只要改这一个地方。
 */
data class ScheduleView(
    val firstMonday: LocalDate?,
    /** 开学日期从哪来：教务快照 / 用户手动校准 / 未知 */
    val firstMondaySource: ScheduleDomain.FirstMondaySource,
    val currentWeek: Int?,
    val maxWeek: Int,
    /** 当前显示（内容）的周次 */
    val week: Int,

    val weekPinned: Boolean,
    val today: LocalDate,
    /** 0 = 周一 */
    val weekdayToday: Int,
    /** 5 或 7 */
    val dayCount: Int,
    val coursesOfWeek: List<Course>,
    val perDayCount: List<Int>,
    val weeksWithCourses: Set<Int>,
    /** 当前第几节（0 基）；不在任何一节内为 -1 */
    val currentSlotIndex: Int,
    val campus: Campus,
    val semesterName: String,
    /** 开学日期未知，需要用户校准一次 */
    val needStartDate: Boolean,
    /** 本周要画的卡片（已排序、已合并同格） */
    val cards: List<CourseCard>,
) {
    val isEmptyWeek: Boolean get() = cards.isEmpty()
    val isCurrentWeek: Boolean get() = currentWeek != null && week == currentWeek

    /** 某一天（0 = 周一）的卡片，按起始节排序 */
    fun cardsOn(day: Int): List<CourseCard> =
        if (day in 0 until dayCount) cards.filter { it.weekday == day } else emptyList()

    /** 本周第 [day] 天的日期；开学日期未知时为 null */
    fun dateOf(day: Int): LocalDate? = WeekMath.dateOf(firstMonday, week, day)
}