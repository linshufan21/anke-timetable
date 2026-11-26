package dev.chronotable.core.parse

/**
 * 从课表页 HTML 里提取「学期名」与「开学第一周周一」。
 *
 * 现在不再猜开学日期：EAMS 页面上有 `semester.startDate` / 「第1周」等字样时直接读，
 * 读不到就返回 null，交给用户在界面上点一次（1 秒的事，比推错一周强）。
 */
object SemesterInfo {

    private val namePatterns = listOf(
        Regex("""semester[^,;{}]{0,120}?name\s*[:=]\s*"([^"]{3,40})""""),
        Regex("""(\d{4}\s*[-–~—]\s*\d{4}\s*学年\s*第?\s*[一二三1-3]\s*学期)"""),
        Regex("""(20\d{2}\s*-\s*20\d{2}\s*学年[^<"']{0,20})"""),
    )

    private val startDatePatterns = listOf(
        Regex("""(?:start|begin|first)\w*[Dd]ate\s*[:=]\s*"(\d{4}-\d{1,2}-\d{1,2})"""),
        Regex("""第\s*1\s*周[^0-9]{0,20}(\d{4}-\d{1,2}-\d{1,2})"""),
        Regex("""(\d{4}-\d{1,2}-\d{1,2})\s*[（(]\s*第\s*1\s*周"""),
    )

    fun name(html: String): String {
        for (p in namePatterns) {
            val v = p.find(html)?.groupValues?.get(1)?.trim() ?: continue
            if (v.isNotBlank()) return v.replace(Regex("\\s+"), "")
        }
        return ""
    }

    fun firstMonday(html: String): String {
        for (p in startDatePatterns) {
            val v = p.find(html)?.groupValues?.get(1) ?: continue
            val parts = v.split('-').mapNotNull { it.toIntOrNull() }
            if (parts.size == 3) return "%04d-%02d-%02d".format(parts[0], parts[1], parts[2])
        }
        return ""
    }
}