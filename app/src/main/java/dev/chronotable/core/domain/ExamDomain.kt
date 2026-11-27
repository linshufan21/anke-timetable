package dev.chronotable.core.domain

import dev.chronotable.core.model.Exam
import java.time.LocalDateTime

/** 考试页的展示模型 */
data class ExamView(
    val upcoming: List<Exam>,
    val past: List<Exam>,
    val next: Exam?,
    val total: Int,
)

/**
 * 考试派生逻辑：纯函数，便于单测。
 *
 * 分组边界用「考试开始时刻」与 now 比较；已结束用 [Exam.isPast]（结束时刻或估算）。
 */
object ExamDomain {
    fun derive(exams: List<Exam>, now: LocalDateTime): ExamView {
        val sorted = exams.sortedBy { it.start }
        val upcoming = sorted.filter { !it.isPast(now) }
        val past = sorted.filter { it.isPast(now) }.sortedByDescending { it.start }
        return ExamView(
            upcoming = upcoming,
            past = past,
            next = upcoming.firstOrNull(),
            total = exams.size,
        )
    }
}
