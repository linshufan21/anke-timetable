package dev.chronotable.core.parse

import dev.chronotable.core.model.Exam
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * 从用户粘贴的文本中解析考试安排。
 *
 * 设计原则：**宽松匹配 + 预览确认**。学校通知的文本格式多变，解析器只做尽力提取，
 * 解析不出来的行原样保留为备注，让用户能在预览里手工修正，绝不静默塞入错误数据。
 *
 * 支持的常见形态（每行一场）：
 *  2026-12-30 09:00 高等数学 教1-201 座位15
 *  高等数学 12月30日 09:00-11:00 教1-201 15号
 *  12/30 9:00 高等数学@教1-201
 */
object ExamTextParser {

    private val DATE_TIME_REGEX = Regex(
        """(?<y>\d{4})[-/.](?<mo>\d{1,2})[-/.](?<d>\d{1,2})\s+(?<h>\d{1,2}):(?<mi>\d{2})""",
    )
    private val SHORT_DATE_TIME_REGEX = Regex(
        """(?<mo>\d{1,2})[-/月](?<d>\d{1,2})[日]?\s+(?<h>\d{1,2}):(?<mi>\d{2})""",
    )
    // 分隔符兼容全角变体：文本先经 TimeFormats.normalize 折叠成 ASCII 再匹配
    private val TIME_RANGE_REGEX = Regex("""(?<h>\d{1,2}):(?<mi>\d{2})\s*[-~至到]\s*(?<h2>\d{1,2}):(?<mi2>\d{2})""")
    private val SEAT_REGEX = Regex("""(?:座位|座位号|seat)\s*[:：]?\s*([0-9A-Za-z\-]+)""", RegexOption.IGNORE_CASE)

    /**
     * @param defaultYear 简写日期（无年份）时补的年份，一般是当前年
     * @return 解析出的考试列表 + 无法解析的行（供预览提示）
     */
    fun parse(text: String, defaultYear: Int): Result {
        val exams = mutableListOf<Exam>()
        val unparsed = mutableListOf<String>()
        var seq = 0L
        text.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.forEach { line ->
            val parsed = parseLine(line, defaultYear, seq)
            if (parsed != null) {
                exams += parsed
                seq++
            } else {
                unparsed += line
            }
        }
        return Result(exams.sortedBy { it.start }, unparsed)
    }

    data class Result(val exams: List<Exam>, val unparsed: List<String>)

    private fun parseLine(rawLine: String, defaultYear: Int, seq: Long): Exam? {
        // 网页复制过来的文本常带全角冒号 / 波浪号，先折叠标点，否则整段时间都识别不到
        val line = TimeFormats.normalize(rawLine)
        val dtMatch = DATE_TIME_REGEX.find(line) ?: SHORT_DATE_TIME_REGEX.find(line) ?: return null
        val year = runCatching { dtMatch.groups["y"]?.value?.toIntOrNull() }.getOrNull() ?: defaultYear
        val month = dtMatch.groups["mo"]!!.value.toIntOrNull() ?: return null
        val day = dtMatch.groups["d"]!!.value.toIntOrNull() ?: return null
        val hour = dtMatch.groups["h"]!!.value.toIntOrNull() ?: return null
        val minute = dtMatch.groups["mi"]!!.value.toIntOrNull() ?: return null
        val start = runCatching { LocalDateTime.of(year, month, day, hour, minute) }.getOrNull() ?: return null

        val rangeMatch = TIME_RANGE_REGEX.find(line)
        var end: LocalDateTime? = null
        rangeMatch?.let { r ->
            val h2 = r.groups["h2"]!!.value.toIntOrNull()
            val mi2 = r.groups["mi2"]!!.value.toIntOrNull()
            if (h2 != null && mi2 != null) {
                runCatching { LocalDateTime.of(year, month, day, h2, mi2) }.getOrNull()?.let { end = it }
            }
        }

        // 去掉日期/时间片段，剩下按空白或 @ 切成「科目 … 地点 …」。
        // 用区间掩码而不是字符串 replace：只删 dtMatch.value 会留下 "~18:00" 这类残片，
        // 在「日期时间在前」的写法里会把科目名带偏。
        val masked = StringBuilder(line)
        fun erase(range: IntRange) {
            for (i in range) masked.setCharAt(i, ' ')
        }
        erase(dtMatch.range)
        rangeMatch?.let { erase(it.range) }
        var rest = masked.toString()
        val seat = SEAT_REGEX.find(rest)?.groupValues?.get(1).orEmpty()
        if (seat.isNotBlank()) rest = rest.replace(SEAT_REGEX, " ")
        val parts = rest.split(Regex("""[\s@：:]+""")).filter { it.isNotBlank() }
        val name = parts.firstOrNull().takeUnless { it.isNullOrBlank() } ?: return null
        val location = parts.drop(1).joinToString(" ")

        return Exam(
            id = System.currentTimeMillis() + seq,
            name = name,
            start = start,
            end = end,
            location = location,
            seat = seat,
        )
    }
}
