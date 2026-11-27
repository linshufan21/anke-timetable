package dev.chronotable.core.domain

import dev.chronotable.core.model.Exam
import dev.chronotable.core.parse.ExamEamsParser

/**
 * 教务考试合并策略（纯函数，可单测）。
 *
 * 用户确认的语义：**简单、可覆盖**。
 *  - 手工 / 粘贴导入的记录（`source=manual`）永远保留，刷新不会动它们；
 *  - 教务记录（`source=EAMS`）按本次抓取结果整批替换；
 *  - 用户删掉某条教务考试后，重新导入或刷新会正常把它带回来 ——
 *    不引入「永久忽略集合」这类额外状态（用户明确认为没必要这么复杂）。
 *
 * 指纹相同的记录沿用原 id，保证列表稳定；其余分配新 id。
 * `fetched` 为空时**原样返回**，避免解析失败误删数据。
 */
object ExamMerge {

    /** 不含具体时刻的次级指纹：科目 + 日期 + 地点 + 座位 */
    private fun looseKey(e: Exam): String = listOf(
        e.name.trim(),
        e.start.toLocalDate().toString(),
        e.location.trim(),
        e.seat.trim(),
    ).joinToString("|")

    data class Result(
        val exams: List<Exam>,
        val added: Int,
        val updated: Int,
        val removed: Int,
        val keptManual: Int,
    )

    fun merge(existing: List<Exam>, fetched: List<Exam>, nowMillis: Long = System.currentTimeMillis()): Result {
        if (fetched.isEmpty()) {
            return Result(existing, 0, 0, 0, existing.count { !it.fromEams })
        }
        val manual = existing.filter { !it.fromEams }
        val oldEams = existing.filter { it.fromEams }
        val byKey = oldEams.associateBy { ExamEamsParser.fingerprint(it) }
        // 教务后来补上了具体时刻（或改了时间）时仍要认作同一场考试。
        // 精确指纹含时刻，00:00 → 16:20 会被误算成「新增」并换 id。
        val byLooseKey = oldEams.associateBy(::looseKey)
        val usedIds = mutableSetOf<Long>()

        var added = 0
        var updated = 0
        val mergedEams = fetched.mapIndexed { index, draft ->
            val key = ExamEamsParser.fingerprint(draft)
            val exact = byKey[key]
            val loose = if (exact == null) byLooseKey[looseKey(draft)]?.takeIf { it.id !in usedIds } else null
            val old = exact ?: loose
            if (old == null) added++ else updated++
            old?.let { usedIds += it.id }
            draft.copy(
                id = old?.id ?: (nowMillis + index),
                source = Exam.SOURCE_EAMS,
            )
        }
        // 被替换掉的教务记录数：旧教务里没被本次结果命中的那些
        val removed = oldEams.size - updated
        return Result(
            exams = (manual + mergedEams).sortedBy { it.start },
            added = added,
            updated = updated,
            removed = removed.coerceAtLeast(0),
            keptManual = manual.size,
        )
    }
}
