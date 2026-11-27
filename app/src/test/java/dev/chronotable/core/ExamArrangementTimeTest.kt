package dev.chronotable.core

import dev.chronotable.core.domain.ExamMerge
import dev.chronotable.core.model.Exam
import dev.chronotable.core.parse.ExamEamsParser
import dev.chronotable.core.parse.ExamTextParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/**
 * 1.2.5 回归：真机截图确认本校考试页的时间列叫**「考试安排」**（`16:20~18:00`），
 * 而不是「考试时间」。1.2.4 及以前的表头别名表只认带「时间」二字的列名，
 * 这一整列被当作无字段 → 3 场考试全部落成 00:00，界面显示「时间待定」。
 *
 * 同时覆盖：全角标点、未标注列兜底扫描、粘贴导入、刷新合并且时间被补全的场景。
 */
class ExamArrangementTimeTest {

    /** 按用户截图逐行复刻（含第二张「课程类别」表，验证遍历多表不误收） */
    private val realPage = """
        <html><body>
        <div>学期: 2026-2027学年1学期</div>
        <table>
          <tr><th>课程名称</th><th>考试类别</th><th>考试日期</th><th>考试安排</th><th>考试地点</th><th>座位号</th></tr>
          <tr><td>JAVA设计模式</td><td>期末考试</td><td>时间未安排</td><td>时间未安排</td><td>时间未安排</td><td>时间未安排</td></tr>
          <tr><td>JAVA WEB 系统开发</td><td>期末考试</td><td>时间未安排</td><td>时间未安排</td><td>时间未安排</td><td>时间未安排</td></tr>
          <tr><td>操作系统</td><td>期末考试</td><td>时间未安排</td><td>时间未安排</td><td>时间未安排</td><td>时间未安排</td></tr>
          <tr><td>数据库原理与应用</td><td>期末考试</td><td>2026-12-11</td><td>16:20~18:00</td><td>致知楼B108</td><td>10</td></tr>
          <tr><td>编译原理</td><td>期末考试</td><td>时间未安排</td><td>时间未安排</td><td>时间未安排</td><td>时间未安排</td></tr>
          <tr><td>软件工程</td><td>期末考试</td><td>2026-12-16</td><td>08:00~09:40</td><td>致知楼B205</td><td>23</td></tr>
          <tr><td>算法设计与分析</td><td>期末考试</td><td>2026-12-18</td><td>19:00~20:40</td><td>致知楼B108</td><td>7</td></tr>
        </table>
        <table>
          <tr><th>课程名称</th><th>课程类别</th><th>开课学院</th></tr>
          <tr><td>形势与政策V</td><td>通识教育课程</td><td>信息与网络工程学院</td></tr>
          <tr><td>算法设计与分析</td><td>专业基础课程</td><td>信息与网络工程学院</td></tr>
        </table>
        </body></html>
    """.trimIndent()

    private fun table(header: List<String>, rows: List<List<String>>): String = buildString {
        append("<html><body><table><tr>")
        header.forEach { append("<th>").append(it).append("</th>") }
        append("</tr>")
        rows.forEach { row ->
            append("<tr>")
            row.forEach { append("<td>").append(it).append("</td>") }
            append("</tr>")
        }
        append("</table></body></html>")
    }

    @Test
    fun parsesRealAhstuArrangementColumn() {
        val r = ExamEamsParser.parse(realPage, 2026)
        assertEquals(3, r.exams.size)
        assertTrue("未排考的行不该被记成未识别", r.unparsed.isEmpty())

        val db = r.exams.first { it.name == "数据库原理与应用" }
        assertEquals(LocalDateTime.of(2026, 12, 11, 16, 20), db.start)
        assertEquals(LocalDateTime.of(2026, 12, 11, 18, 0), db.end)
        assertEquals("16:20–18:00", db.timeLabel())
        assertEquals("致知楼B108", db.location)
        assertEquals("10", db.seat)
        assertTrue(db.hasExactTime)
        assertFalse("时间已抓到，不该再写未提供的备注", db.note.contains("未提供具体时间"))

        val soft = r.exams.first { it.name == "软件工程" }
        assertEquals(LocalDateTime.of(2026, 12, 16, 8, 0), soft.start)
        assertEquals(LocalDateTime.of(2026, 12, 16, 9, 40), soft.end)
        val algo = r.exams.first { it.name == "算法设计与分析" }
        assertEquals(LocalDateTime.of(2026, 12, 18, 19, 0), algo.start)
        assertEquals(LocalDateTime.of(2026, 12, 18, 20, 40), algo.end)
        assertTrue(r.exams.all { it.hasExactTime })
    }

    @Test
    fun rowsWithoutScheduleAreSkippedNotImportedAsMidnight() {
        val r = ExamEamsParser.parse(realPage, 2026)
        for (name in listOf("JAVA设计模式", "JAVA WEB 系统开发", "操作系统", "编译原理")) {
            assertFalse(r.exams.any { it.name == name })
        }
        assertTrue(r.exams.none { it.start.hour == 0 && it.start.minute == 0 })
    }

    @Test
    fun fullwidthSeparatorsAndColonsAreParsed() {
        val html = table(
            listOf("课程名称", "考试日期", "考试安排", "考试地点", "座位号"),
            listOf(
                listOf("甲", "2026-12-11", "16：20～18：00", "致知楼B108", "10"),
                listOf("乙", "2026-12-12", "08:00—09:40", "致知楼B108", "11"),
                listOf("丙", "2026-12-13", "19:00 到 20:40", "致知楼B108", "12"),
                listOf("丁", "2026-12-14", "08:00 至 09:40", "致知楼B108", "13"),
                listOf("戊", "2026-12-15", "16:20〜18:00", "致知楼B108", "14"),
            ),
        )
        val r = ExamEamsParser.parse(html, 2026)
        assertEquals(5, r.exams.size)
        assertTrue(r.exams.all { it.hasExactTime })
        assertEquals("16:20–18:00", r.exams[0].timeLabel())
        assertEquals("08:00–09:40", r.exams[1].timeLabel())
        assertEquals("19:00–20:40", r.exams[2].timeLabel())
        assertEquals("08:00–09:40", r.exams[3].timeLabel())
        assertEquals("16:20–18:00", r.exams[4].timeLabel())
    }

    @Test
    fun timeInAnUnlabelledColumnIsStillFound() {
        // 表头映射完全不认识这一列，也必须靠整行区间扫描拿到时间
        val html = table(
            listOf("课程名称", "考试日期", "考试信息", "考试地点", "座位号"),
            listOf(listOf("数据库原理与应用", "2026-12-11", "16:20~18:00", "致知楼B108", "10")),
        )
        val r = ExamEamsParser.parse(html, 2026)
        assertEquals(1, r.exams.size)
        assertEquals(LocalDateTime.of(2026, 12, 11, 16, 20), r.exams[0].start)
        assertEquals(LocalDateTime.of(2026, 12, 11, 18, 0), r.exams[0].end)
    }

    @Test
    fun noFalseTimeFromNumbersInOtherColumns() {
        // 未标注列只认完整区间，孤立数字 / 编号不能被当成开考时刻
        val html = table(
            listOf("课程名称", "考试日期", "考试信息", "考试地点", "座位号"),
            listOf(listOf("数据库原理与应用", "2026-12-11", "课程编号 2026:12", "致知楼B108", "10")),
        )
        val r = ExamEamsParser.parse(html, 2026)
        assertEquals(1, r.exams.size)
        assertFalse(r.exams[0].hasExactTime)
    }

    @Test
    fun pasteImportHandlesFullwidthRangeAndKeepsCourseName() {
        val full = ExamTextParser.parse(
            "2026-12-11 16：20～18：00 数据库原理与应用@致知楼B108 座位10", 2026,
        )
        assertEquals(1, full.exams.size)
        assertEquals("数据库原理与应用", full.exams[0].name)
        assertEquals(LocalDateTime.of(2026, 12, 11, 16, 20), full.exams[0].start)
        assertEquals(LocalDateTime.of(2026, 12, 11, 18, 0), full.exams[0].end)
        assertEquals("10", full.exams[0].seat)

        // 日期时间在前时，区间后半段不能残留成科目名
        val half = ExamTextParser.parse("2026-12-11 16:20~18:00 高等数学 教1-201", 2026)
        assertEquals(1, half.exams.size)
        assertEquals("高等数学", half.exams[0].name)
    }

    @Test
    fun mergeKeepsIdWhenOnlyTheTimeIsFilledIn() {
        val old = Exam(
            id = 42, name = "数据库原理与应用",
            start = LocalDateTime.of(2026, 12, 11, 0, 0),
            location = "致知楼B108", seat = "10",
            source = Exam.SOURCE_EAMS,
        )
        val fresh = Exam(
            id = 0, name = "数据库原理与应用",
            start = LocalDateTime.of(2026, 12, 11, 16, 20),
            end = LocalDateTime.of(2026, 12, 11, 18, 0),
            location = "致知楼B108", seat = "10",
            source = Exam.SOURCE_EAMS,
        )
        val r = ExamMerge.merge(listOf(old), listOf(fresh), 10_000L)
        assertEquals(1, r.exams.size)
        assertEquals(42L, r.exams[0].id)
        assertEquals("16:20–18:00", r.exams[0].timeLabel())
        assertEquals(1, r.updated)
        assertEquals(0, r.added)
    }

    @Test
    fun parserSourceKeepsTheRealHeaderAliasAndNormalization() {
        val parser = readSource("app/src/main/java/dev/chronotable/core/parse/ExamEamsParser.kt")
        assertTrue(parser.contains("考试安排"))
        assertTrue(parser.contains("allowSingle"))
        assertTrue(parser.contains("findTimeRange"))
        val formats = readSource("app/src/main/java/dev/chronotable/core/parse/TimeFormats.kt")
        for (c in listOf("～", "：", "－", "〜")) assertTrue("必须归一化 $c", formats.contains(c))
        val paste = readSource("app/src/main/java/dev/chronotable/core/parse/ExamTextParser.kt")
        assertTrue(paste.contains("TimeFormats.normalize"))
    }

    private fun readSource(path: String): String {
        for (candidate in listOf(path, path.removePrefix("app/"))) {
            val f = java.io.File(candidate)
            if (f.exists()) return f.readText()
        }
        throw AssertionError("找不到源码文件：$path（请在模块根目录运行测试）")
    }
}
