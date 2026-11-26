package dev.chronotable.core.parse

import dev.chronotable.core.model.BellSlot
import dev.chronotable.core.model.Campus
import dev.chronotable.core.model.Course
import dev.chronotable.core.model.Semester
import dev.chronotable.core.model.Timetable
import java.time.LocalDate

/**
 * 从**课表网页的 HTML 表格**里解析课表 —— 与教务页面显示完全一致。
 *
 * ## 为什么需要这个
 *
 * 金智 EAMS 的课表页有两种数据来源：
 *  1. `div#ExportA > script` 里的 JavaScript（`TaskActivity` + 周次位串）；
 *  2. 页面上渲染出来的 `<table>` 单元格文字。
 *
 * 实测这两者会**不一致**（2026-11-25 抓包：脚本说周一 9-10 有"操作系统"、周二 3-4 第13周无课，
 * 而网页表格显示周二 1-8 节都有课）。用户以肉眼看到的网页为准，
 * 因此这里提供"以表格为准"的解析通道，优先级高于脚本通道。
 *
 * ## 单元格文字格式（页面上方有说明）
 *
 * ```
 * 教师姓名 课程名称(序号) (第n周-第m周,教室)
 * ```
 * 例如：
 * ```
 * 数据库原理与应用(ZH28104（2021）.04) (段汉根)
 * (13,软件实验室(4)-B（龙湖图书馆1楼）,软件实验室(4)-A（龙湖图书馆1楼） 组1)
 * ```
 * 星期与节次由单元格所在的**列/行**决定，而不是靠文字里的周次——这一点比脚本可靠。
 */
object HtmlTableParser {

    data class Result(
        val timetable: Timetable?,
        val warnings: List<String> = emptyList(),
        val debug: Map<String, String> = emptyMap(),
    )

    /** 星期列名 -> 索引（0 = 周一） */
    private val dayNames = listOf("星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日")

    fun parse(
        html: String,
        semesterName: String = "",
        firstMonday: String = "",
        campus: Campus = Campus.FENGYANG,
        today: LocalDate = LocalDate.now(),
    ): Result {
        val warned = mutableListOf<String>()
        val debug = linkedMapOf<String, String>()

        val table = findScheduleTable(html) ?: return Result(null, listOf("页面上没有找到课表表格"), debug)

        val rows = splitRows(table)
        debug["rows"] = rows.size.toString()
        if (rows.isEmpty()) return Result(null, listOf("课表表格没有行"), debug)

        // 找到表头行，确定每个列属于星期几
        var dayColumnMap: Map<Int, Int> = emptyMap()
        var headerRowIndex = -1
        for ((idx, row) in rows.withIndex()) {
            val cells = splitCells(row)
            val mapping = mutableMapOf<Int, Int>()
            cells.forEachIndexed { ci, cell ->
                val text = stripTags(cell)
                val day = dayNames.indexOfFirst { text.contains(it) }
                if (day >= 0) mapping[ci] = day
            }
            if (mapping.size >= 5) {
                dayColumnMap = mapping
                headerRowIndex = idx
                break
            }
        }
        if (dayColumnMap.isEmpty()) return Result(null, listOf("表头里没有找到「星期一…星期日」"), debug)
        debug["dayColumns"] = dayColumnMap.entries.joinToString { "${it.key}->${it.value}" }

        val courses = mutableListOf<Course>()
        var seq = 0L
        // 表头之后每一行 = 一节课（第 1 节、第 2 节…）
        var slotIndex = 0
        for (r in (headerRowIndex + 1) until rows.size) {
            val cells = splitCells(rows[r])
            if (cells.isEmpty()) continue

            // 第一列通常是「第 N 节」
            val firstText = stripTags(cells.firstOrNull().orEmpty())
            val periodNo = Regex("""第\s*(\d+)\s*节""").find(firstText)?.groupValues?.get(1)?.toIntOrNull()
            if (periodNo != null) slotIndex = periodNo - 1
            else slotIndex += 1

            for ((ci, day) in dayColumnMap) {
                val raw = cells.getOrNull(ci) ?: continue
                val text = normalize(stripTags(raw))
                if (text.isBlank()) continue
                parseCell(text)?.let { cell ->
                    seq += 1
                    courses += Course(
                        id = seq,
                        name = cell.name,
                        teacher = cell.teacher,
                        location = cell.location,
                        weekday = day,
                        startSlot = slotIndex + 1,
                        endSlot = slotIndex + 1,
                        weeks = cell.weeks,
                    )
                }
            }
        }

        if (courses.isEmpty()) return Result(null, warned + "表格里没有解析出课程", debug)

        // 同一门课连续占多个小节 -> 合并成一条（与脚本通道行为一致）
        val merged = mergeAdjacent(courses)
        debug["cells"] = courses.size.toString()
        debug["merged"] = merged.size.toString()

        return Result(
            timetable = Timetable(
                semester = Semester(
                    name = semesterName.ifBlank { "本学期" },
                    firstMonday = firstMonday,
                ),
                courses = merged,
                slots = BellSlot.forCampus(campus),
                importedAt = System.currentTimeMillis(),
                source = "教务网页表格",
            ),
            warnings = warned,
            debug = debug,
        )
    }

    // ---------------------------------------------------------------- 内部

    private data class Cell(
        val name: String,
        val teacher: String,
        val location: String,
        val weeks: List<Int>,
    )

    /**
     * 解析单个单元格：
     * ```
     * 数据库原理与应用(ZH28104（2021）.04) (段汉根)
     * (13,软件实验室(4)-B（龙湖图书馆1楼） 组1)
     * ```
     */
    private fun parseCell(text: String): Cell? {
        val lines = text.split('\n', '、').map { it.trim() }.filter { it.isNotEmpty() }
        val joined = lines.joinToString(" ")

        val nameRaw = extractName(joined)
        if (nameRaw.isBlank()) return null

        // 教师：最后一个括号里的中文姓名（2~4 个汉字，不含数字）
        val teacher = Regex("""[（(]([\u4e00-\u9fa5]{2,4})[)）]\s*$""")
            .find(joined)?.groupValues?.get(1).orEmpty()

        // 周次：形如 "第1周-第16周" 或 "1-16周"，也可能只写 "(13,...)" 这种单周标注
        val weeks = parseWeeks(joined)

        // 教室：括号里逗号分隔的地点，取第一个
        val location = Regex("""[（(]\s*(\d+(?:-\d+)?周)?[,，]?\s*([^()（）]*?(?:楼|室|馆|场|厅|中心|校区)[^,，()（）]*)""")
            .find(joined)?.groupValues?.get(2)?.trim().orEmpty()

        return Cell(nameRaw, teacher, location, weeks)
    }

    private fun parseWeeks(text: String): List<Int> {
        // 第1周-第16周
        Regex("""第\s*(\d+)\s*周\s*[-–~至]\s*第?\s*(\d+)\s*周""").find(text)?.let { m ->
            val a = m.groupValues[1].toIntOrNull() ?: return@let
            val b = m.groupValues[2].toIntOrNull() ?: return@let
            return (a..b).toList()
        }
        // 1-8周 / 1-16 周 / 第9-第16周：EAMS 单元格里最常用的简写。
        // 旧实现**完全不认这种写法**，于是整格退回 emptyList()（=「每周」）：
        // "第 1–8 周"与"第 9–16 周"两格因此被当成同一门课合并，前 8 周信息丢失（H-02）。
        Regex("""(?<![\d第])(\d{1,2})\s*[-–~至]\s*(\d{1,2})\s*周""").find(text)?.let { m ->
            val a = m.groupValues[1].toIntOrNull() ?: return@let
            val b = m.groupValues[2].toIntOrNull() ?: return@let
            if (a in 1..40 && b in a..40) return (a..b).toList()
        }
        // (13,...  -> 单周
        Regex("""[（(]\s*(\d{1,2})\s*,[^)]""").find(text)?.let { m ->
            m.groupValues[1].toIntOrNull()?.let { return listOf(it) }
        }
        // 1,3,5,7 这种
        Regex("""(\d{1,2}(?:\s*[,，]\s*\d{1,2}){2,})\s*周""").find(text)?.let { m ->
            val list = m.groupValues[1].split(',', '，').mapNotNull { it.trim().toIntOrNull() }
            if (list.isNotEmpty()) return list.sorted()
        }
        return emptyList()
    }

    /**
     * 从单元格文本里取课程名（H-01）。
     *
     * 旧实现是 `substringBefore('(')`：只要课程名里本身带括号就会截断 ——
     * `C++(1)` 变成 `C++`，`（实验）课程导论` 直接被截成空串，
     * 而空名字会让整条课程**被丢弃**（单元格解析返回 null）。
     * 表格通道优先级最高，一旦丢课就是"课表少课"，用户很难察觉。
     *
     * 新规则按可靠性分三级：
     *  1. 匹配 EAMS 的标准形态 `课程名(编号) (教师)` —— 编号以字母/数字开头，
     *     这样 `C++(1)`、`体育（篮球）` 里的括号不会被误当作编号分隔；
     *  2. 否则取**第一个**左右括号之前的片段（与原行为一致，作为兜底）；
     *  3. 若仍是空串，用原始文本前 40 字符，**绝不返回空**。
     */
    private fun extractName(joined: String): String {
        val text = joined.trim()
        if (text.isEmpty()) return ""

        // ① 标准形态：名称(代码)（代码含字母或数字）
        CODE_PAREN.find(text)?.let { m ->
            val candidate = m.groupValues[1].trim()
            if (candidate.isNotBlank()) return candidate
        }

        // ② 第一个括号之前
        val head = text.substringBefore('(').substringBefore('（').trim()
        if (head.isNotBlank()) return head

        // ③ 兜底：整段截断（课程名以括号开头时才会走到）
        return text.take(40).trim()
    }

    /**
     * 合并同一天里**相邻小节的同一门课**（H-02）。
     *
     * 旧实现只比较 `location`，不比较 `weeks` 与 `teacher`：
     * 同一门课"第 1–8 周在 A 教室、第 9–16 周在 B 教室且节次相邻"会被错误合并成一条，
     * 合并后 `weeks` 取的是后一条 → 前 8 周的信息直接丢失。
     *
     * 现在只要**周次或教师或地点**任一不同就不合并；合并时周次取首条（区间并集交给上层展示）。
     */
    private fun mergeAdjacent(courses: List<Course>): List<Course> {
        val out = mutableListOf<Course>()
        courses.groupBy { Triple(it.weekday, it.name, it.teacher) }.forEach { (_, list) ->
            val sorted = list.sortedBy { it.startSlot }
            var cur: Course? = null
            for (c in sorted) {
                val cc = cur
                val mergeable = cc != null &&
                    c.startSlot == cc.endSlot + 1 &&
                    c.location == cc.location &&
                    c.weeks == cc.weeks
                if (mergeable && cc != null) {
                    cur = cc.copy(endSlot = c.endSlot)
                } else {
                    cc?.let { out += it }
                    cur = c
                }
            }
            cur?.let { out += it }
        }
        return out.sortedWith(compareBy({ it.weekday }, { it.startSlot }))
    }

    /** `课程名(ZH28104（2021）.04)` 这种"名称 + 课程代码"的形态 */
    private val CODE_PAREN = Regex("""^([^()（）]{1,60}?)\s*[（(]\s*[A-Za-z0-9][^()（）]{0,40}[)）]""")

    // ---------------------------------------------------------------- HTML 基础

    /** 找到包含「星期一…星期日」表头的那个 <table> */
    private fun findScheduleTable(html: String): String? {
        val tables = Regex("(?is)<table[^>]*>(.*?)</table>").findAll(html).map { it.value }.toList()
        return tables.firstOrNull { t -> dayNames.count { t.contains(it) } >= 5 }
            ?: tables.maxByOrNull { it.length }
    }

    private fun splitRows(table: String): List<String> =
        Regex("(?is)<tr[^>]*>(.*?)</tr>").findAll(table).map { it.groupValues[1] }.toList()

    private fun splitCells(row: String): List<String> =
        Regex("(?is)<t[dh][^>]*>(.*?)</t[dh]>").findAll(row).map { it.groupValues[1] }.toList()

    /** 去掉标签、还原常见实体、把 <br> 变成换行 */
    private fun stripTags(html: String): String {
        var s = html
        s = Regex("(?i)<br\\s*/?>").replace(s, "\n")
        s = Regex("(?i)</(div|p|span)>").replace(s, "\n")
        s = Regex("(?is)<[^>]+>").replace(s, "")
        s = s.replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
        return s
    }

    private fun normalize(s: String): String =
        s.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
}