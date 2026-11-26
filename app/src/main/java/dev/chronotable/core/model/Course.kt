package dev.chronotable.core.model

import dev.chronotable.core.CourseText

/** 星期：0 = 周一 … 6 = 周日 */
typealias Weekday = Int

/**
 * 课表里的一节课（一次排课）。
 *
 * 同一门课若被排在多个时间段，教务系统会给出多条记录 —— 因此这里以「排课」为单位，
 * 而不是以「课程」为单位；按名称聚合的视图由上层自行 groupBy。
 */
data class Course(
    /** 稳定 id（同一门课同一时间段在同一学期内保持不变） */
    val id: Long,
    val name: String,
    val teacher: String = "",
    val location: String = "",
    /** 0 = 周一 */
    val weekday: Weekday,
    /** 从 1 开始的第一节 */
    val startSlot: Int,
    /** 从 1 开始的最后一节（含） */
    val endSlot: Int,
    /** 上课周次，升序去重 */
    val weeks: List<Int> = emptyList(),
    val credit: Double? = null,
    val courseCode: String = "",
    /** 课程性质，如「必修」「选修」；参与配色 */
    val category: String = "",
) {
    val slotCount: Int get() = (endSlot - startSlot + 1).coerceAtLeast(1)

    fun activeOn(week: Int): Boolean = weeks.isEmpty() || week in weeks

    val isContiguousWeeks: Boolean get() = weeks.zipWithNext().all { (a, b) -> b == a + 1 }

    /**
     * 人类可读的周次。
     *
     * ## 为什么"单周 / 双周"要带起止（H-05）
     *
     * 旧实现只要"奇数周 ≥ 3 个且最大值 ≥ 5"就输出 `"单周"`：
     *  - `[3,5,7,9]` → "单周"，用户以为第 1 周也上；
     *  - `[9,11,13,15]` → "单周"，用户以为从第 1 周开始；
     *  - `[1,3,5,7,9]` 与 `[3,5,7,9]` 输出**完全一样**，详情页无法核对真实周次。
     *
     * 现在只有"从第 1 周（或第 2 周）开始、严格等步长 2"才用简称，
     * 并且**必须带起止**：`单周 1-15`、`双周 2-16`。其余情况给区间串：`3-9周(单)`。
     *
     * 压缩逻辑统一委托 [CourseText.compressWeeks]，不再有第二份实现。
     */
    fun weeksLabel(): String {
        if (weeks.isEmpty()) return "每周"
        val w = weeks.distinct().sorted()
        val dense = CourseText.compressWeeks(w)
        val oddStride = w.size >= 3 && w.all { it % 2 == 1 } && w.zipWithNext().all { (a, b) -> b == a + 2 }
        val evenStride = w.size >= 3 && w.all { it % 2 == 0 } && w.zipWithNext().all { (a, b) -> b == a + 2 }
        return when {
            // 从第 1 / 第 2 周开始的纯单/双周：简称 + 起止
            oddStride && w.first() == 1 -> "单周 ${w.first()}-${w.last()}"
            evenStride && w.first() == 2 -> "双周 ${w.first()}-${w.last()}"
            // 起点不是第 1/2 周，但仍然是等步长 2：保留区间 + 单双标注
            oddStride -> "${dense}周(单)"
            evenStride -> "${dense}周(双)"
            else -> "${dense}周"
        }
    }

    /** 网格上的时间段文本："1-2节" */
    fun slotLabel(): String = if (startSlot == endSlot) "第${startSlot}节" else "$startSlot-${endSlot}节"
}