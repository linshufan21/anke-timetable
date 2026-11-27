package dev.chronotable.core.model

import java.time.LocalDateTime

/**
 * 一场考试。
 *
 * 与 [Course] 刻意分开：课程是"周次 + 节次"的周期排课，考试是"确定日期时刻"的一次性事件，
 * 两者的语义和存储都不同，不复用同一个模型。
 */
data class Exam(
    /** 稳定 id（新增时取时间戳或随机 long，用于删除） */
    val id: Long,
    /** 科目名称 */
    val name: String,
    /** 开始时间（含日期与时刻） */
    val start: LocalDateTime,
    /** 结束时间（可选） */
    val end: LocalDateTime? = null,
    /** 考试地点 */
    val location: String = "",
    /** 座位号（字符串：可能是 "15" / "A-12"） */
    val seat: String = "",
    /** 课程代码（可选，便于与课表关联） */
    val courseCode: String = "",
    /** 备注（如"开卷""带计算器"） */
    val note: String = "",
    /**
     * 数据来源：`manual` = 手工/粘贴导入，`EAMS` = 教务系统抓取。
     *
     * 刷新时只替换 `EAMS` 记录，手工记录永远保留 —— 用户删除某条教务考试后
     * 重新导入或刷新，该条会正常回来（不引入忽略集合这类额外状态）。
     */
    val source: String = SOURCE_MANUAL,
) {
    val fromEams: Boolean get() = source.equals(SOURCE_EAMS, ignoreCase = true)

    companion object {
        const val SOURCE_MANUAL = "manual"
        const val SOURCE_EAMS = "EAMS"
    }

    /**
     * 教务系统有时只给考试日期、不给具体时刻，解析器会落成当天 00:00。
     * 这个标志用来区分「真的是 00:00 开考」与「时间未提供」，避免把占位值显示成真实开考时间。
     */
    val hasExactTime: Boolean get() = !(start.hour == 0 && start.minute == 0 && end == null)

    /** 是否已结束。没给具体时刻时按当天结束算，避免考试当天凌晨 2 点就被归进「已结束」 */
    fun isPast(now: LocalDateTime): Boolean {
        val finish = end ?: if (hasExactTime) start.plusHours(2) else start.toLocalDate().atTime(23, 59)
        return finish.isBefore(now)
    }

    /** 距考试还有几天（向上取整，今天算 0） */
    fun daysUntil(now: LocalDateTime): Long {
        val seconds = java.time.Duration.between(now, start).seconds
        return if (seconds <= 0) 0 else (seconds + 3599) / 3600 / 24
    }

    /** 完整日期文本："12月30日 周一" */
    fun dateText(): String {
        val wd = listOf("日", "一", "二", "三", "四", "五", "六")[start.dayOfWeek.value % 7]
        return "${start.monthValue}月${start.dayOfMonth}日 周$wd"
    }

    /** 单行时间文本："12-30 周一 09:00"；没有具体时刻时如实写「时间待定」 */
    fun shortTime(): String {
        val wd = listOf("日", "一", "二", "三", "四", "五", "六")[start.dayOfWeek.value % 7]
        val clock = if (hasExactTime) "%02d:%02d".format(start.hour, start.minute) else "时间待定"
        return "${start.monthValue}-${start.dayOfMonth} 周$wd $clock"
    }

    /** 时间区间文本："09:00–11:00"；教务没给时间时给出明确提示而不是 00:00 */
    fun timeLabel(): String = if (hasExactTime) timeRange() else "时间待定"

    /** 时间区间文本："09:00–11:00"，无结束时间时只给开始 */
    fun timeRange(): String = buildString {
        append("%02d:%02d".format(start.hour, start.minute))
        end?.let { append("–%02d:%02d".format(it.hour, it.minute)) }
    }
}
