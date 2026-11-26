package dev.chronotable.core.parse

import dev.chronotable.core.model.BellSlot
import dev.chronotable.core.model.Course
import dev.chronotable.core.model.Semester
import dev.chronotable.core.model.Timetable
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * 安徽科技学院金智 EAMS 课表脚本解析器（主通道）。
 *
 * 输入是课表页 `div#ExportA > script` 里的 JavaScript 片段，形如：
 * ```
 * var unitCount = 12;
 * var teachers = [{id:123,name:"张明",lab:false}];
 * index =3*unitCount+0;
 * var activity = new TaskActivity(null,actTeacherName.join(','),"高等数学(1)","教1-201",2556.0,"01111111110…","",null,null,…);
 * ```
 * 规则：
 *  - `index = 星期*unitCount + 节次`，星期 0 = 周一，节次 0 基
 *  - 周次位串下标 0 为填充位，下标 1 = 第 1 周
 *  - 连堂表现为同一课程块中多条 index
 *
 * 全部纯函数，不依赖 Android，便于单测。
 */
object AhstuParser {

    data class Result(
        val timetable: Timetable?,
        val warnings: List<String> = emptyList(),
        val debug: Map<String, String> = emptyMap(),
    )

    private val teachersBlock = Regex("""var\s+teachers\s*=\s*\[(.*?)\]\s*;""", RegexOption.DOT_MATCHES_ALL)
    private val teacherName = Regex("""name\s*:\s*"([^"]*)"""")
    private val unitCountDecl = Regex("""(?:var\s+)?unitCounts?\s*=\s*(\d+)""")
    private val indexAssign = Regex("""index\s*=\s*(\d+)\s*\*\s*unitCounts?\s*\+\s*(\d+)\s*;""")
    private val activityCall = Regex("""new\s+TaskActivity\s*\((.*?)\)\s*;""", RegexOption.DOT_MATCHES_ALL)
    private val infoAfterTeachers = Regex(
        """join\s*\(\s*','\s*\)\s*,\s*"([^"]*)"\s*,\s*"([^"]*)"\s*,\s*[^,]*,\s*"([01]{6,})"\s*,\s*"([^"]*)""""
    )
    private val semesterInScript = Regex("""semester\s*[:=]\s*\{[^}]*?name\s*:\s*"([^"]+)"""")
    private val semesterText = Regex("""(\d{4}\s*[-~—]\s*\d{4}\s*学年第?\s*[一二三12]\s*学期)""")
    private val startDateRe = Regex("""(?:start|begin)\w*Date\s*[=:]\s*"(\d{4}-\d{1,2}-\d{1,2})""", RegexOption.IGNORE_CASE)

    fun looksLike(script: String): Boolean =
        script.contains("TaskActivity") && (script.contains("unitCount") || script.contains("var teachers"))

    fun parse(script: String, semesterNameHint: String = "", today: LocalDate = LocalDate.now()): Result {
        if (script.isBlank()) return Result(null, listOf("课表脚本为空"))
        val code = unescapeJs(script)
        val warned = mutableListOf<String>()
        val debug = linkedMapOf<String, String>()

        val unitCount = (
            unitCountDecl.find(code)?.groupValues?.get(1)?.toIntOrNull()
                ?: indexAssign.findAll(code).maxOfOrNull { it.groupValues[2].toInt() + 1 }
                ?: 12
            ).coerceIn(4, 20)

        val blocks = splitBlocks(code)
        if (blocks.isEmpty()) return Result(null, listOf("脚本里没有课程块"), debug)

        val courses = mutableListOf<Course>()
        var seq = 0L
        for (block in blocks) {
            val info = parseInfo(block.body) ?: run {
                warned += "有一门课程信息无法解析，已跳过"
                null
            } ?: continue
            val teachers = teacherName.findAll(block.head).map { it.groupValues[1] }.distinct().joinToString("/")
            val weeks = weeksFromBits(info.weekBits)
            val slots = indexAssign.findAll(block.body)
                .map { it.groupValues[1].toInt() to it.groupValues[2].toInt() }
                .toList()
            if (slots.isEmpty()) continue
            for ((day, start, end) in mergeSlots(slots)) {
                val name = stripCodeSuffix(cleanName(info.name))
                if (name.isBlank()) continue
                courses += Course(
                    id = ++seq,
                    name = name,
                    teacher = teachers,
                    location = cleanLocation(info.room),
                    weekday = day.coerceIn(0, 6),
                    startSlot = start + 1,
                    endSlot = end + 1,
                    weeks = weeks,
                    category = normalizeRemark(info.remark),
                )
            }
        }
        if (courses.isEmpty()) return Result(null, warned + "没有解析出课程", debug)

        // 教务页面会把同一门课在同一天的排课重复输出（同样的位串 + 同样的节次），
        // 直接展示会出现两个一模一样的色块，这里按「课名+星期+节次+周次」去重。
        val before = courses.size
        val deduped = courses
            .distinctBy { "${it.name}|${it.weekday}|${it.startSlot}|${it.endSlot}|${it.weeks}" }
            .mapIndexed { i, c -> c.copy(id = (i + 1).toLong()) }
        if (deduped.size < before) {
            warned += "已合并 ${before - deduped.size} 条重复排课"
        }
        courses.clear()
        courses.addAll(deduped)

        debug["unitCount"] = unitCount.toString()
        debug["blocks"] = blocks.size.toString()
        debug["courses"] = courses.size.toString()

        val firstMonday = SemesterInfo.firstMonday(code).ifBlank { resolveFirstMonday(code, today)?.toString().orEmpty() }
            .let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val name = semesterInScript.find(code)?.groupValues?.get(1)
            ?: semesterText.find(code)?.groupValues?.get(1)?.replace(Regex("\\s+"), "")
            ?: semesterNameHint
        return Result(
            timetable = Timetable(
                semester = Semester(name = name, firstMonday = firstMonday?.toString().orEmpty()),
                courses = courses,
                slots = BellSlot.DEFAULT_12,
                importedAt = System.currentTimeMillis(),
                source = "教务系统",
            ),
            warnings = warned,
            debug = debug,
        )
    }

    // ------------------------------------------------------------------ 内部

    private data class Block(val head: String, val body: String)
    private data class Info(val name: String, val room: String, val weekBits: String, val remark: String)

    private fun splitBlocks(code: String): List<Block> {
        val marks = teachersBlock.findAll(code).toList()
        if (marks.isEmpty()) {
            return if (activityCall.containsMatchIn(code)) listOf(Block("", code)) else emptyList()
        }
        return marks.mapIndexed { i, m ->
            val end = marks.getOrNull(i + 1)?.range?.first ?: code.length
            Block(m.value, code.substring(m.range.last + 1, end))
        }
    }

    /**
     * 从一条 `new TaskActivity(...)` 里取出课程名 / 教室 / 周次位串 / 备注。
     *
     * 安徽科技学院（金智 EAMS）的**真实参数顺序**（抓包确认）：
     * ```
     * TaskActivity(
     *   actTeacherId.join(','),          // 0 教师 id 列表
     *   actTeacherName.join(','),        // 1 教师名列表
     *   "16633(SJ28108（2021）.04)",      // 2 课程编号（含学期后缀）
     *   "数据库原理及应用实训(SJ28108（2021）.04)", // 3 课程全名   ← 要的是这个
     *   "2523,2543",                     // 4 课程 id 列表
     *   "智能网络安全创新实验室308-A,308-B", // 5 教室（可能多个）
     *   "0000000000000000010000…",       // 6 周次位串
     *   null,null,assistantName,"",""
     * )
     * ```
     *
     * 早期版本按"教室前一个字符串"取名字，会拿到 `"2523,2543"` 这种课程 id，
     * 于是界面显示成一串数字。现在改为**从位串往前按固定语义回溯**：
     *   位串 ← 前 1 = 教室，前 2 = 课程 id 列表，前 3 = 课程名，前 4 = 课程编号。
     * 同时保留语义兜底：万一顺序变了，仍能靠"是否像教室/像名字"认出来。
     */
    private fun parseInfo(body: String): Info? {
        val call = activityCall.find(body) ?: return null
        val args = splitTopLevel(call.groupValues[1])

        val bitIdx = args.indexOfFirst { isWeekBits(it) }
        if (bitIdx < 0) return null

        // —— 主路径：按真实顺序回溯
        if (bitIdx >= 3) {
            val room = unquote(args[bitIdx - 1])
            val fullName = unquote(args[bitIdx - 2])
            if (looksLikeCourseId(args[bitIdx - 3]) && isNameCandidate(fullName)) {
                val remark = unquote(args.getOrElse(bitIdx + 1) { "" })
                return Info(fullName, room, args[bitIdx], remark)
            }
        }

        // —— 兜底：靠语义找教室与名字
        val before = args.subList(0, bitIdx)
        val roomIdx = before.indexOfLast { isRoomCandidate(it) }
        val room = if (roomIdx >= 0) unquote(before[roomIdx]) else ""
        var name = ""
        for (i in (if (roomIdx > 0) roomIdx - 1 else before.lastIndex) downTo 0) {
            val s = unquote(before[i])
            if (isNameCandidate(s) && !looksLikeCourseId(s)) { name = s; break }
        }
        if (name.isBlank()) return null
        val remark = unquote(args.getOrElse(bitIdx + 1) { "" })
        return Info(name, room, args[bitIdx], remark)
    }

    /** 形如 `2523` 或 `2523,2543` —— 纯数字/逗号，这是课程 id 而不是课程名 */
    private fun looksLikeCourseId(raw: String): Boolean {
        val v = unquote(raw)
        return v.isNotEmpty() && v.all { it.isDigit() || it == ',' || it == ' ' }
    }

    /**
     * 课程名清洗：真实数据里名字后面挂着课程编号，如
     * `数据库原理及应用实训(SJ28108（2021）.04)` → `数据库原理及应用实训`。
     * 只在括号里含字母+数字编号时才剥离，避免误伤 `大学英语(2)`。
     */
    private fun stripCodeSuffix(raw: String): String {
        val s = raw.trim()
        val m = Regex("""^(.+?)\s*[（(]([^（()）]{4,})[)）]\s*$""").find(s) ?: return s
        val inner = m.groupValues[2]
        // 含字母（课程编号）才认为是编号后缀
        return if (inner.any { it.isLetter() } && inner.any { it.isDigit() }) m.groupValues[1].trim() else s
    }

    /**
     * 教室可能是多个（同一门课同一时段在多个教室轮流上，或实验分 A/B 组），
     * 教务脚本里用逗号拼接。这里保留第一个，去掉“（尚B-3楼）”这类冗余括注留给详情页。
     */
    private fun cleanLocation(raw: String): String {
        val first = unquote(raw).split(',', '，').firstOrNull()?.trim().orEmpty()
        return first.ifBlank { unquote(raw) }
    }

    /** 备注可能是 "null" 字符串，也可能是空；统一成空串 */
    private fun normalizeRemark(raw: String): String {
        val v = unquote(raw)
        return if (v.equals("null", true) || v == "-") "" else v
    }

    private fun isWeekBits(s: String): Boolean {
        val v = unquote(s)
        return v.length >= 6 && v.all { it == '0' || it == '1' }
    }

    private fun isRoomCandidate(s: String): Boolean {
        val v = unquote(s)
        if (v.length < 2) return false
        if (v.equals("null", true)) return false
        // 纯数字或 id 列表不是教室
        if (v.all { it.isDigit() || it == ',' || it == '.' || it == ' ' }) return false
        val marks = listOf("楼", "室", "馆", "场", "厅", "中心", "实验室", "教室", "校区", "-", "＃", "#")
        return marks.any { v.contains(it) }
    }

    private fun isNameCandidate(s: String): Boolean {
        val v = unquote(s)
        if (v.length < 2) return false
        if (v.equals("null", true)) return false
        if (v.contains("join")) return false
        // 纯数字 / id 列表 / 小数（如 2556.0）都不是课程名
        if (v.all { it.isDigit() || it == ',' || it == '.' || it == ' ' }) return false
        return v.any { it.code > 127 } || v.any { it.isLetter() }
    }

    private fun unquote(s: String): String =
        s.trim().trim('"', '\'').trim()

    private fun splitTopLevel(s: String): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var quote: Char? = null
        var depth = 0
        for (c in s) {
            when {
                quote != null -> { if (c == quote) quote = null else sb.append(c) }
                c == '"' -> quote = c
                c == '(' || c == '[' || c == '{' -> { depth++; sb.append(c) }
                c == ')' || c == ']' || c == '}' -> { depth--; sb.append(c) }
                c == ',' && depth == 0 -> { out += sb.toString().trim(); sb.clear() }
                else -> sb.append(c)
            }
        }
        out += sb.toString().trim()
        return out
    }

    private fun mergeSlots(slots: List<Pair<Int, Int>>): List<Triple<Int, Int, Int>> =
        slots.groupBy({ it.first }, { it.second })
            .flatMap { (day, periods) ->
                val sorted = periods.distinct().sorted()
                val runs = mutableListOf<Triple<Int, Int, Int>>()
                var start = sorted.first()
                var prev = start
                for (p in sorted.drop(1)) {
                    if (p == prev + 1) { prev = p; continue }
                    runs += Triple(day, start, prev)
                    start = p; prev = p
                }
                runs += Triple(day, start, prev)
                runs
            }
            .sortedWith(compareBy({ it.first }, { it.second }))

    /** 位串下标 1 = 第 1 周 */
    fun weeksFromBits(bits: String): List<Int> {
        if (bits.length < 2) return emptyList()
        return (1 until bits.length).filter { bits[it] == '1' }
    }

    /** "高等数学(1)" -> "高等数学"；只剥最外层括号后缀 */
    fun cleanName(raw: String): String {
        val s = raw.trim()
        if (!s.endsWith(")") && !s.endsWith("）")) return s
        var depth = 0
        for (i in s.indices.reversed()) {
            when (s[i]) {
                ')', '）' -> depth++
                '(', '（' -> {
                    depth--
                    if (depth == 0) {
                        val stripped = s.substring(0, i).trim()
                        return stripped.ifEmpty { s }
                    }
                }
            }
        }
        return s
    }

    /** 把 JS 字符串里的转义还原，便于用普通正则处理中文 */
    fun unescapeJs(s: String): String {
        if (!s.contains('\\')) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    '"', '\'', '/', '\\' -> { sb.append(n); i += 2 }
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'u' -> {
                        val hex = s.substring(i + 2, (i + 6).coerceAtMost(s.length))
                        val cp = hex.toIntOrNull(16)
                        if (cp != null && hex.length == 4) { sb.append(cp.toChar()); i += 6 } else { sb.append(c); i++ }
                    }
                    else -> { sb.append(n); i += 2 }
                }
            } else { sb.append(c); i++ }
        }
        return sb.toString()
    }

    /**
     * 开学日期：脚本里通常没有，EAMS 页面有教学周历但解析成本高。
     * 这里采用「不可见即未知」——返回 null 时由上层让用户挑一次，
     * 绝不瞎猜，否则第几周会整体错位。
     */
    private fun resolveFirstMonday(code: String, today: LocalDate): LocalDate? {
        startDateRe.find(code)?.groupValues?.get(1)?.let { raw ->
            runCatching { LocalDate.parse(raw) }.getOrNull()?.let { return mondayOf(it) }
        }
        return null
    }

    private fun mondayOf(d: LocalDate): LocalDate =
        d.minusDays((d.dayOfWeek.value - 1).toLong())

    /** 从完整 HTML 里提取课表脚本 */
    fun extractScript(html: String): String? {
        val marker = html.indexOf("ExportA")
        if (marker >= 0) {
            val seg = html.substring(marker, (marker + 4000).coerceAtMost(html.length))
            val open = seg.indexOf("<script")
            if (open in 0..400) {
                val openEnd = seg.indexOf('>', open)
                val close = seg.indexOf("</script>", openEnd)
                if (openEnd > 0 && close > openEnd) return seg.substring(openEnd + 1, close)
            }
        }
        val scripts = Regex("(?is)<script[^>]*>(.*?)</script>").findAll(html).map { it.groupValues[1] }.toList()
        return scripts.lastOrNull { it.contains("TaskActivity") }
            ?: scripts.maxByOrNull { it.length }?.takeIf { it.contains("unitCount") }
    }

    /** 页面上可能存在的学期名，用于给课表命名 */
    fun extractSemesterName(html: String): String {
        semesterText.find(html)?.groupValues?.get(1)?.replace(Regex("\\s+"), "")?.let { return it }
        Regex("""semester\.id\s*=\s*(\d+)""").find(html)
        return ""
    }

    /** 相对周次辅助：把今天的日期与开学日期拉平到周一对齐，避免跨年误差 */
    fun weeksBetween(mondayFrom: LocalDate, mondayTo: LocalDate): Long =
        ChronoUnit.WEEKS.between(mondayOf(mondayFrom), mondayOf(mondayTo))
}