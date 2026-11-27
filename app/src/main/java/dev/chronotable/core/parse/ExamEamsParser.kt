package dev.chronotable.core.parse

import dev.chronotable.core.model.Exam
import dev.chronotable.core.model.ExamBatch
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.Year

/**
 * 教务考试页解析器（纯 Kotlin，可 JVM 单测）。
 *
 * 依据：用户提供的真实入口 `stdExamTable!examTable.action?examBatch.id=862`，
 * 以及 EAMS 平台同接口的公开格式记录（UESTC-API / UESTClife 开发日志）：
 *  - 响应是 HTML，内含考试表格，字段为 课程名 / 考试日期 / 具体时间 / 考场 / 座位号 / 状态；
 *  - 时间常写成 `第19周 星期一 14:30-16:30`；
 *  - 未发布的考试可能整行显示「[考试情况尚未发布]」，占 colspan 单元格；
 *  - 部分部署返回 JSON（`name/date/detail/address/seat/status/examType`）。
 *
 * ## 本校真实表头（真机截图确认，1.2.5 修订）
 * `课程名称 | 考试类别 | 考试日期 | 考试安排 | …地点… | …座位…`
 * 关键差异：时间那一列叫**「考试安排」**而不是「考试时间」，值为 `16:20~18:00`
 * 这类区间，分隔符可能是全角波浪号 `～`；未排考的行两列都写「时间未安排」。
 * 1.2.4 及以前只认带「时间」的表头，导致这一整列被丢弃、3 场考试全显示「时间待定」。
 * 现在既补了别名，也会扫描未标注列里的完整区间（见 [findTimeRange]）。
 *
 * ## 与「页面可切换」相关的两点
 *
 * 1. 页面往往把多个考试批次 / 考试类型的表格**都放在同一个 HTML 里**（用 tab 切换显示）。
 *    因此这里遍历**所有** `<table>`，而不是只取日期行最多的一张 —— 只取一张会正好
 *    选到「期中考试」那张空表，误判成「没有考试安排」。
 * 2. [parseBatches] 从入口页/数据页解析出可切换的批次候选（下拉、tab、JS 数组），
 *    供上层优先选择「期末考试」那一档；绝不猜测或遍历 ID。
 *
 * 设计原则：**绝不编造数据**。找不到日期的行进 [ParseResult.unparsed]，
 * 由预览界面提示用户核对；解析结果 0 场时，上层不会删除任何已有考试。
 */
object ExamEamsParser {

    data class ParseResult(
        val exams: List<Exam>,
        /** 未能识别的原始行（截断），用于预览里明确提示 */
        val unparsed: List<String>,
        /** 页面中出现的考试批次 ID（仅记录，不扫描、不遍历） */
        val batchIds: List<String>,
        val warnings: List<String>,
        /** 结构诊断：表格数、行数、各表表头命中情况，便于真机定位页面结构 */
        val diagnostics: List<String> = emptyList(),
    )

    fun parse(raw: String, defaultYear: Int = Year.now().value): ParseResult {
        if (raw.isBlank()) return ParseResult(emptyList(), emptyList(), emptyList(), listOf("响应为空"))
        val batchIds = Regex("""examBatch\.id=(\d+)""").findAll(raw)
            .map { it.groupValues[1] }.distinct().toList()
        val trimmed = raw.trimStart()
        return if (trimmed.startsWith("{") || trimmed.startsWith("[")) parseJson(raw, defaultYear, batchIds)
        else parseHtml(raw, defaultYear, batchIds)
    }

    // ---------------------------------------------------------------- 批次候选

    /**
     * 解析页面上「可以切换显示内容」的候选项。
     *
     * 覆盖 EAMS 常见的四种写法：
     *  - `<option value="862" ...>2025-2026-1 期末考试</option>`（select name 含 examBatch/examType）
     *  - `<a href="...examBatch.id=862...">期末考试</a>` / tab 链接
     *  - JS 字面量 `{id:862,name:"期末考试"}` / `{id:862,label:"…"}`
     *  - `examType.id=1` 形式（1 期末 / 2 期中 / 3 补考 / 4 缓考）
     *
     * 只收集页面明确给出的候选，**不枚举、不请求**任何未出现的 ID。
     */
    fun parseBatches(raw: String): List<ExamBatch> {
        val out = LinkedHashMap<String, ExamBatch>()
        fun add(param: String, id: String, label: String) {
            if (id.isBlank() || !id.all { it.isDigit() }) return
            val key = "$param=$id"
            val prev = out[key]
            // 保留信息更全的标签
            if (prev == null || (prev.label.isBlank() && label.isNotBlank())) {
                out[key] = ExamBatch(param, id, label.trim().take(60))
            }
        }

        // 1) <option value="862" ...>期末考试</option>：尽量限定在考试相关的 select 里
        for (sel in Regex("(?is)<select[^>]*>(.*?)</select>").findAll(raw)) {
            val open = sel.value.substringBefore('>')
            val isExamSelect = open.contains("examBatch", true) || open.contains("examType", true) ||
                open.contains("batch", true) || open.contains("exam", true)
            val param = if (open.contains("examType", true)) "examType.id" else "examBatch.id"
            for (opt in Regex("(?is)<option[^>]*value\\s*=\\s*[\"']?(\\d+)[\"']?[^>]*>(.*?)</option>")
                .findAll(sel.value)
            ) {
                val label = cleanCell(opt.groupValues[2])
                if (isExamSelect || label.contains("考试") || label.contains("期末") || label.contains("期中")) {
                    add(param, opt.groupValues[1], label)
                }
            }
        }

        // 2) href / action 里带 examBatch.id=NNN 或 examType.id=N 的链接，取链接文字当标签
        for (link in Regex("""(?is)<a[^>]+href\s*=\s*["']([^"']*(?:examBatch\.id|examType\.id)=\d+[^"']*)["'][^>]*>(.*?)</a>""")
            .findAll(raw)
        ) {
            val href = link.groupValues[1]
            val label = cleanCell(link.groupValues[2])
            val param = if (href.contains("examType.id")) "examType.id" else "examBatch.id"
            val id = Regex("""(?:examBatch\.id|examType\.id)=(\d+)""").find(href)?.groupValues?.get(1).orEmpty()
            add(param, id, label)
        }

        // 3) JS 字面量 {id:862,name:"…"} / {value:"862",text:"…"}
        for (m in Regex("""(?is)\{\s*(?:id|value)\s*:\s*["']?(\d+)["']?\s*,\s*(?:name|label|text)\s*:\s*["']([^"']{0,60})["']""")
            .findAll(raw)
        ) {
            add("examBatch.id", m.groupValues[1], m.groupValues[2])
        }

        // 4) 裸 examType.id=1..4（平台通行：1 期末 / 2 期中 / 3 补考 / 4 缓考）
        for (m in Regex("""examType\.id=(\d+)""").findAll(raw)) {
            val label = when (m.groupValues[1]) {
                "1" -> "期末考试"
                "2" -> "期中考试"
                "3" -> "补考"
                "4" -> "缓考"
                else -> ""
            }
            add("examType.id", m.groupValues[1], label)
        }

        // 5) 只有裸 examBatch.id 而没有标签时，也记下来（至少让用户能手动切换）
        for (m in Regex("""examBatch\.id=(\d+)""").findAll(raw)) {
            add("examBatch.id", m.groupValues[1], "")
        }

        return out.values.sortedWith(
            compareByDescending<ExamBatch> { it.isFinal }.thenBy { it.id },
        )
    }

    // ---------------------------------------------------------------- HTML

    private fun parseHtml(raw: String, year: Int, batchIds: List<String>): ParseResult {
        val tables = Regex("(?is)<table[^>]*>(.*?)</table>").findAll(raw)
            .map { it.groupValues[1] }.toList()
        if (tables.isEmpty()) {
            return ParseResult(
                emptyList(), listOf("页面中没找到表格"), batchIds,
                listOf("响应里没有 <table>"), listOf("表格数=0；页面可能是 JS 异步加载"),
            )
        }

        val warnings = mutableListOf<String>()
        val diagnostics = mutableListOf<String>()
        val exams = mutableListOf<Exam>()
        val unparsed = mutableListOf<String>()
        var sawHeader = false

        // 遍历所有表格：页面可能把「期中 / 期末 / 补考」分成多张表，用 tab 切换显示
        tables.forEachIndexed { tableIndex, table ->
            val rows = Regex("(?is)<tr[^>]*>(.*?)</tr>").findAll(table)
                .map { row -> splitCells(row.groupValues[1]).map(::cleanCell) }
                .toList()
            val headerIdx = rows.indexOfFirst { row -> classify(row) >= 2 }
            val columns: Map<Field, Int> = if (headerIdx >= 0) mapHeader(rows[headerIdx]) else emptyMap()
            if (headerIdx >= 0) sawHeader = true
            diagnostics += "表${tableIndex + 1}: ${rows.size} 行" +
                if (columns.isNotEmpty()) "，表头命中 ${columns.keys.joinToString(",")}" else "，无表头"

            rows.forEachIndexed { index, cells ->
                if (index <= headerIdx || cells.isEmpty()) return@forEachIndexed
                val joined = cells.joinToString(" ").trim()
                if (joined.isBlank()) return@forEachIndexed
                // 「[考试情况尚未发布]」这类占位行：不是考试，静默跳过
                if ((joined.contains("尚未发布") || joined.contains("暂未发布") || joined.contains("未发布")) &&
                    cells.size < 3
                ) return@forEachIndexed
                val built = if (columns.isNotEmpty()) buildFromColumns(cells, columns, year)
                else buildByPosition(cells, year)
                if (built == null) {
                    // 只把「看起来像考试行」的记进未识别，避免把导航/说明行全塞进去
                    if (DATE_RE.containsMatchIn(joined)) unparsed += joined.take(120)
                } else {
                    exams += built
                }
            }
        }
        if (!sawHeader) warnings += "没找到表头，按列位置推断，请在预览里核对"
        diagnostics += "共 ${tables.size} 张表，识别 ${exams.size} 场，未识别 ${unparsed.size} 行"

        // 同一场考试可能在多张表里重复出现，按指纹去重
        val distinct = exams.distinctBy { fingerprint(it) }
        return ParseResult(distinct, unparsed, batchIds, warnings, diagnostics)
    }

    private enum class Field { NAME, DATE, TIME, LOCATION, SEAT, CODE, STATUS, NOTE, BATCH }

    private fun classify(row: List<String>): Int = row.count { headerField(it) != null }

    private fun mapHeader(row: List<String>): Map<Field, Int> {
        val map = mutableMapOf<Field, Int>()
        row.forEachIndexed { i, cell -> headerField(cell)?.let { map.putIfAbsent(it, i) } }
        return map
    }

    /** 表头别名：优先匹配更具体的词，避免「考试时间」被误判成日期/科目 */
    private fun headerField(cell: String): Field? {
        val s = cell.replace(Regex("""\s"""), "")
        return when {
            s.contains("座位") || s.contains("座号") -> Field.SEAT
            s.contains("课程代码") || s.contains("课程编号") || s.contains("课程号") -> Field.CODE
            s.contains("考试批次") || s.contains("批次") -> Field.BATCH
            s.contains("课程名称") || s.contains("科目") || s.contains("课程名") || s == "课程" -> Field.NAME
            s.contains("考试地点") || s.contains("考场") || s.contains("教室") || s.contains("地点") -> Field.LOCATION
            s.contains("考试日期") || s.contains("日期") || s.contains("考试日") -> Field.DATE
            // 本校教务页把时间那一列叫「考试安排」（16:20~18:00），不带「时间」二字。
            // 1.2.4 之前只认带「时间」的表头，这一整列被判成无字段 → 全部显示「时间待定」。
            s.contains("考试安排") || s.contains("考试时段") || s.contains("考试时间段") ||
                s.contains("具体时间") || s.contains("考试时间") || s.contains("时间段") ||
                s.contains("时段") || s.contains("时间") -> Field.TIME
            s.contains("考试情况") || s.contains("考试状态") || s.contains("状态") -> Field.STATUS
            s.contains("备注") || s.contains("须知") || s.contains("说明") -> Field.NOTE
            else -> null
        }
    }

    private fun buildFromColumns(cells: List<String>, col: Map<Field, Int>, year: Int): Exam? {
        fun cell(f: Field): String = col[f]?.let { cells.getOrNull(it) }?.let(::usable).orEmpty()
        var name = cell(Field.NAME)
        val dateRaw = cell(Field.DATE).ifBlank { cell(Field.TIME) }
        val date = parseDate(dateRaw, year) ?: return null
        if (name.isBlank()) {
            name = cells.firstOrNull { looksLikeName(it) }?.let(::usable).orEmpty()
        }
        if (name.isBlank()) return null
        val range = findTimeRange(cells, col)
        val note = buildList {
            cell(Field.NOTE).takeIf { it.isNotBlank() }?.let(::add)
            cell(Field.STATUS).takeIf { it.isNotBlank() && it != "正常" }?.let(::add)
            if (range == null) add("教务系统未提供具体时间，请以教务系统为准")
        }.joinToString("；")
        return makeExam(name, date, range, cell(Field.LOCATION), cell(Field.SEAT), cell(Field.CODE), note)
    }

    /**
     * 取开考时间区间，三道保险（越靠前越可信）：
     *  1. 表头明确标注的时间列 —— 允许只给一个开始时刻；
     *  2. 该列没命中时，**扫描整行所有单元格**里的完整区间。学校可能把列叫
     *     「考试安排」「考试信息」这类不在别名表里的名字，只靠表头会整列漏掉；
     *     这里只认完整区间、不认孤立时钟，避免把编号 / 备注里的数字误判成时间；
     *  3. 退回「日期 + 时间」拼接，兼容 EAMS 把两者写在同一格的旧格式。
     */
    private fun findTimeRange(cells: List<String>, col: Map<Field, Int>): Pair<Int, Int>? {
        val timeIdx = col[Field.TIME]
        if (timeIdx != null) {
            cells.getOrNull(timeIdx)?.let { parseTimeRange(it) }?.let { return it }
        }
        for ((i, raw) in cells.withIndex()) {
            if (i == timeIdx || i == col[Field.NAME] || i == col[Field.DATE]) continue
            parseTimeRange(usable(raw), allowSingle = false)?.let { return it }
        }
        val dateRaw = col[Field.DATE]?.let { cells.getOrNull(it) }.orEmpty()
        val timeRaw = timeIdx?.let { cells.getOrNull(it) }.orEmpty()
        return parseTimeRange("$dateRaw $timeRaw")
    }

    /** 无表头时的兜底：必须有日期，其余按语义猜，猜不出就留空（不编造） */
    private fun buildByPosition(cells: List<String>, year: Int): Exam? {
        val joined = cells.joinToString(" ")
        val date = parseDate(joined, year) ?: return null
        val name = cells.firstOrNull { looksLikeName(it) }?.let(::usable) ?: return null
        val range = parseTimeRange(joined)
        val dateCellIdx = cells.indexOfFirst { DATE_RE.containsMatchIn(it) }
        val tail = cells.drop(dateCellIdx + 1).map(::usable).filter { it.isNotBlank() }
        val location = tail.firstOrNull { it.contains(Regex("""[楼室馆场厅校区教]""")) }.orEmpty()
        val seat = tail.firstOrNull {
            it.length <= 6 && it != location && it.matches(Regex("""[A-Za-z0-9-]{1,6}"""))
        }.orEmpty()
        return makeExam(name, date, range, location, seat, "", if (range == null) "教务系统未提供具体时间，请以教务系统为准" else "")
    }

    // ---------------------------------------------------------------- JSON

    private fun parseJson(raw: String, year: Int, batchIds: List<String>): ParseResult {
        val out = mutableListOf<Exam>()
        val unparsed = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val body = runCatching {
            val root = JSONObject(raw)
            root.optJSONArray("data") ?: root.optJSONArray("exams") ?: JSONArray().put(root)
        }.getOrElse {
            return ParseResult(emptyList(), listOf("JSON 解析失败"), batchIds, listOf("不是可识别的 JSON"))
        }
        fun handle(o: JSONObject) {
            val name = o.optString("name").ifBlank { o.optString("courseName") }
            val dateRaw = o.optString("date").ifBlank { o.optString("examDate") }
            val detail = o.optString("detail").ifBlank { o.optString("time") }
            val date = parseDate("$dateRaw $detail", year)
            if (name.isBlank() || date == null) {
                unparsed += o.toString().take(120)
                return
            }
            val address = listOf("address", "location", "roomName")
                .firstNotNullOfOrNull { o.optString(it).takeIf { v -> v.isNotBlank() } }.orEmpty()
            val seat = o.optString("seat").ifBlank { o.optString("seatNo") }
            val status = o.optString("status")
            val note = buildList {
                o.optString("remark").takeIf { it.isNotBlank() }?.let(::add)
                status.takeIf { it.isNotBlank() && it != "正常" }?.let(::add)
                if (parseTimeRange(detail) == null) add("教务系统未提供具体时间，请以教务系统为准")
            }.joinToString("；")
            out += makeExam(
                name.trim(), date, parseTimeRange(detail), usable(address), usable(seat),
                o.optString("courseCode"), note,
            )
        }
        for (i in 0 until body.length()) {
            when (val item = body.opt(i)) {
                is JSONObject -> handle(item)
                is JSONArray -> for (j in 0 until item.length()) item.optJSONObject(j)?.let(::handle)
            }
        }
        if (out.isEmpty() && unparsed.isEmpty()) warnings += "JSON 中没有考试条目"
        return ParseResult(
            out.distinctBy { fingerprint(it) }, unparsed, batchIds, warnings,
            listOf("JSON 通道：${body.length()} 组，识别 ${out.size} 场"),
        )
    }

    // ---------------------------------------------------------------- 公共工具

    /** 合并时用的稳定指纹（不存盘，避免多余状态） */
    fun fingerprint(e: Exam): String = listOf(
        e.name.trim(),
        "%04d%02d%02d%02d%02d".format(e.start.year, e.start.monthValue, e.start.dayOfMonth, e.start.hour, e.start.minute),
        e.location.trim(),
        e.seat.trim(),
    ).joinToString("|")

    private fun makeExam(
        name: String, date: LocalDate, range: Pair<Int, Int>?, location: String, seat: String,
        code: String, note: String,
    ): Exam {
        val start = if (range != null) date.atTime(range.first / 60, range.first % 60)
        else date.atStartOfDay()
        val end = range?.let { date.atTime(it.second / 60, it.second % 60) }
            ?.takeIf { it.isAfter(start) }
        return Exam(
            id = 0L, // 草稿占位，合并时分配稳定 id
            name = name,
            start = start,
            end = end,
            location = location,
            seat = seat,
            courseCode = code,
            note = note,
            source = Exam.SOURCE_EAMS,
        )
    }

    /**
     * 返回 (开始分钟数, 结束分钟数)；没有结束时间时两者相等。
     * @param allowSingle 是否允许只给一个时刻。扫描未标注的列时置 false，避免误判。
     */
    private fun parseTimeRange(text: String, allowSingle: Boolean = true): Pair<Int, Int>? {
        val normalized = TimeFormats.normalize(text)
        val m = TimeFormats.RANGE.find(normalized)
        if (m != null) {
            val sh = m.groupValues[1].toIntOrNull() ?: return null
            val sm = m.groupValues[2].toIntOrNull() ?: return null
            val eh = m.groupValues[3].toIntOrNull() ?: return null
            val em = m.groupValues[4].toIntOrNull() ?: return null
            if (sh !in 0..23 || eh !in 0..23 || sm !in 0..59 || em !in 0..59) return null
            return (sh * 60 + sm) to (eh * 60 + em)
        }
        if (!allowSingle) return null
        val single = TimeFormats.SINGLE.find(normalized) ?: return null
        val h = single.groupValues[1].toIntOrNull() ?: return null
        val min = single.groupValues[2].toIntOrNull() ?: return null
        if (h !in 0..23 || min !in 0..59) return null
        return (h * 60 + min) to (h * 60 + min)
    }

    private fun parseDate(text: String, year: Int): LocalDate? {
        val normalized = TimeFormats.normalize(text)
        val full = DATE_RE.find(normalized) ?: run {
            val short = Regex("""(?<!\d)(\d{1,2})\s*[月/-]\s*(\d{1,2})\s*日?""").find(normalized)
                ?: return null
            val mo = short.groupValues[1].toIntOrNull() ?: return null
            val d = short.groupValues[2].toIntOrNull() ?: return null
            return runCatching { LocalDate.of(year, mo, d) }.getOrNull()
        }
        return runCatching {
            LocalDate.of(full.groupValues[1].toInt(), full.groupValues[2].toInt(), full.groupValues[3].toInt())
        }.getOrNull()
    }

    private fun looksLikeName(s: String): Boolean {
        val v = usable(s)
        return v.length >= 2 && v.any { it in '\u4e00'..'\u9fff' } &&
            !DATE_RE.containsMatchIn(v) &&
            !TimeFormats.RANGE.containsMatchIn(TimeFormats.normalize(v)) &&
            !v.contains("尚未发布") && !v.contains("正常") && !v.matches(Regex("""\d+"""))
    }

    /**
     * 过滤占位符与 HTML 噪音。
     * 本校未排考的行在「考试日期」「考试安排」两列都写「时间未安排」，
     * 这不是数据，不能落到地点 / 备注里。
     */
    private fun usable(raw: String): String {
        val v = cleanCell(raw)
        if (v.isBlank() || v in PLACEHOLDERS) return ""
        if (v.contains("尚未发布") || v.contains("暂未发布") || v.contains("未发布")) return ""
        if (v.contains("未安排") || v.contains("待定")) return ""
        return v
    }

    private fun cleanCell(raw: String): String {
        var s = Regex("(?i)<br\\s*/?>").replace(raw, " ")
        s = Regex("(?i)</(div|p|span|td|th)>").replace(s, " ")
        s = Regex("(?is)<[^>]+>").replace(s, "")
        s = s.replace("&nbsp;", " ").replace("&#160;", " ")
            .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'")
        s = Regex("""&#(\d+);""").replace(s) { it.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: "" }
        return s.replace(Regex("""\s+"""), " ").trim()
    }

    private fun splitCells(row: String): List<String> =
        Regex("(?is)<t[dh][^>]*>(.*?)</t[dh]>").findAll(row).map { it.groupValues[1] }.toList()

    private val DATE_RE = Regex("""(\d{4})\s*[-/.年]\s*(\d{1,2})\s*[-/.月]\s*(\d{1,2})""")
    private val PLACEHOLDERS = setOf("-", "--", "—", "无", "/", "N/A", "null")
}
