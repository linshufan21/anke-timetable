package dev.chronotable.core

import dev.chronotable.core.domain.ExamMerge
import dev.chronotable.core.model.Exam
import dev.chronotable.core.net.AhstuEndpoints
import dev.chronotable.core.parse.ExamEamsParser
import dev.chronotable.core.store.ExamCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/**
 * 教务导入链路的回归测试。
 *
 * HTML 样本按 EAMS 公开格式构造（课程名/日期/具体时间/考场/座位/考试情况），
 * 覆盖「未发布占位行」「第N周星期X 时间区间」「JSON 通道」「合并覆盖」「v1 兼容」。
 */
class ExamEamsImportTest {

    private val tableHtml = """
        <html><body><table>
        <tr><th>序号</th><th>课程名称</th><th>考试日期</th><th>考试时间</th><th>考试地点</th><th>座位号</th><th>考试情况</th></tr>
        <tr><td>1</td><td>高等数学</td><td>2026-12-30</td><td>第19周 星期三 09:00-11:00</td><td>教1-201</td><td>15</td><td>正常</td></tr>
        <tr><td>2</td><td>大学英语</td><td>2027-01-05</td><td>14:30-16:30</td><td>品学楼A110</td><td>28</td><td>正常</td></tr>
        <tr><td colspan="7">[考试情况尚未发布]</td></tr>
        </table></body></html>
    """.trimIndent()

    @Test
    fun parsesRealEamsTable() {
        val r = ExamEamsParser.parse(tableHtml, 2026)
        assertEquals(2, r.exams.size)
        val first = r.exams[0]
        assertEquals("高等数学", first.name)
        assertEquals(LocalDateTime.of(2026, 12, 30, 9, 0), first.start)
        assertEquals(LocalDateTime.of(2026, 12, 30, 11, 0), first.end)
        assertEquals("教1-201", first.location)
        assertEquals("15", first.seat)
        assertEquals(Exam.SOURCE_EAMS, first.source)
        assertTrue(r.unparsed.isEmpty())
        assertTrue(r.exams.all { it.fromEams })
    }

    @Test
    fun skipsUnpublishedPlaceholderRows() {
        val r = ExamEamsParser.parse(tableHtml, 2026)
        assertFalse(r.exams.any { it.name.contains("尚未发布") })
        assertEquals(2, r.exams.size)
    }

    @Test
    fun parsesJsonChannel() {
        val json = """
            {"code":201,"data":[[
              {"name":"通信原理","date":"2018-01-15","detail":"第20周 星期一 14:30-16:30",
               "address":"品学楼B405","seat":"28","status":"正常","examType":1}
            ]]}
        """.trimIndent()
        val r = ExamEamsParser.parse(json, 2018)
        assertEquals(1, r.exams.size)
        assertEquals("通信原理", r.exams[0].name)
        assertEquals(LocalDateTime.of(2018, 1, 15, 14, 30), r.exams[0].start)
        assertEquals("品学楼B405", r.exams[0].location)
        assertEquals("28", r.exams[0].seat)
    }

    @Test
    fun loginPageYieldsNoExamsAndDoesNotThrow() {
        val r = ExamEamsParser.parse("<html><body>统一身份认证 登录</body></html>", 2026)
        assertTrue(r.exams.isEmpty())
        assertTrue(r.warnings.isNotEmpty())
    }

    @Test
    fun parsesBatchIdsWithoutScanning() {
        val withBatch = tableHtml.replace("</table>", "<a href='stdExamTable!examTable.action?examBatch.id=863'>下批次</a></table>")
        val r = ExamEamsParser.parse(withBatch, 2026)
        assertTrue(r.batchIds.contains("862") || r.batchIds.contains("863"))
    }

    // ------------------------------------------------------------ 合并

    private fun eams(id: Long, name: String, loc: String = "教1-201") = Exam(
        id = id,
        name = name,
        start = LocalDateTime.of(2026, 12, 30, 9, 0),
        location = loc,
        seat = "15",
        source = Exam.SOURCE_EAMS,
    )

    @Test
    fun mergeKeepsManualAndReplacesEams() {
        val manual = Exam(
            id = 7, name = "手工课", start = LocalDateTime.of(2026, 12, 29, 9, 0),
            source = Exam.SOURCE_MANUAL,
        )
        val existing = listOf(manual, eams(42, "高等数学"), eams(43, "已被撤销的考试"))
        val fetched = listOf(eams(0, "高等数学"), eams(0, "大学英语"))
        val r = ExamMerge.merge(existing, fetched, nowMillis = 10_000L)

        assertEquals(3, r.exams.size)
        assertTrue(r.exams.any { it.id == 7L && !it.fromEams })   // 手工记录保留
        assertTrue(r.exams.any { it.id == 42L && it.name == "高等数学" }) // 指纹相同沿用 id
        assertTrue(r.exams.any { it.name == "大学英语" })            // 新增
        assertFalse(r.exams.any { it.name == "已被撤销的考试" })       // 教务旧记录被替换
        assertEquals(1, r.keptManual)
        assertEquals(1, r.added)
        assertEquals(1, r.updated)
        assertEquals(1, r.removed)
    }

    @Test
    fun mergeWithEmptyFetchedChangesNothing() {
        val existing = listOf(eams(42, "高等数学"))
        val r = ExamMerge.merge(existing, emptyList(), 10_000L)
        assertEquals(existing, r.exams)
        assertEquals(0, r.added)
    }

    // ------------------------------------------------------------ 编解码

    @Test
    fun codecV2KeepsSource() {
        val list = listOf(eams(1, "高等数学"))
        val decoded = ExamCodec.decode(ExamCodec.encode(list))
        assertEquals(list, decoded)
        assertEquals(Exam.SOURCE_EAMS, decoded!!.first().source)
    }

    @Test
    fun codecReadsV1AsManual() {
        val v1 = """{"exams":[{"id":1,"name":"旧考试","start":"2026-12-30T09:00","loc":"教1-201","seat":"15"}]}"""
        val decoded = ExamCodec.decode(v1)!!
        assertEquals(1, decoded.size)
        assertEquals(Exam.SOURCE_MANUAL, decoded.first().source)
        assertFalse(decoded.first().fromEams)
    }

    // ------------------------------------------------------------ 端点 / UI 契约

    // ------------------------------------------------ 两步法 / 批次切换

    private val entryHtml = """
        <html><body>
        <select name="examBatch.id">
          <option value="862">2025-2026-1 期中考试</option>
          <option value="863">2025-2026-1 期末考试</option>
          <option value="864">2025-2026-1 补考</option>
        </select>
        <script>var semesterId = 203; bg.form.addInput(form,"semester.id","203");</script>
        </body></html>
    """.trimIndent()

    @Test
    fun parsesSwitchableBatchesFromEntryPage() {
        val batches = ExamEamsParser.parseBatches(entryHtml)
        assertEquals(3, batches.size)
        assertTrue(batches.any { it.id == "863" && it.label.contains("期末") })
        assertTrue(batches.any { it.id == "862" && it.label.contains("期中") })
    }

    @Test
    fun prefersFinalExamBatch() {
        val batches = ExamEamsParser.parseBatches(entryHtml)
        // parseBatches 已把「期末」排在最前，入口页自动挑选时直接用 firstOrNull { isFinal }
        val chosen = batches.firstOrNull { it.isFinal } ?: batches.firstOrNull()
        assertEquals("863", chosen?.id)
    }

    @Test
    fun parsesExamTypeSwitch() {
        val html = """<a href="stdExamTable!examTable.action?examType.id=1">期末考试</a>
                      <a href="stdExamTable!examTable.action?examType.id=2">期中考试</a>"""
        val batches = ExamEamsParser.parseBatches(html)
        assertTrue(batches.any { it.param == "examType.id" && it.id == "1" && it.label.contains("期末") })
        assertTrue(batches.first().isFinal)
    }

    @Test
    fun scansAllTablesSoEmptyMidtermDoesNotHideFinalExam() {
        // 页面把期中（无数据）与期末（有数据）分成两张表，用 tab 切换显示
        val midterm = """<table><tr><th>课程名称</th><th>考试日期</th><th>考试时间</th></tr>
                         <tr><td colspan="3">[考试情况尚未发布]</td></tr></table>"""
        val final = """<table>
                        <tr><th>课程名称</th><th>考试日期</th><th>考试时间</th><th>考试地点</th><th>座位号</th></tr>
                        <tr><td>高等数学</td><td>2026-12-30</td><td>09:00-11:00</td><td>教1-201</td><td>15</td></tr>
                       </table>"""
        val r = ExamEamsParser.parse("<html>$midterm$final</html>", 2026)
        assertEquals(1, r.exams.size)
        assertEquals("高等数学", r.exams[0].name)
        assertTrue(r.diagnostics.any { it.contains("共 2 张表") })
    }

    @Test
    fun buildsUrlForSelectedBatchWithSemester() {
        val batch = dev.chronotable.core.model.ExamBatch("examBatch.id", "863", "期末考试")
        val url = AhstuEndpoints.examTableUrl(batch, "203")
        assertEquals(
            "https://jwxt.ahstu.edu.cn/eams/stdExamTable!examTable.action?examBatch.id=863&semester.id=203",
            url,
        )
    }

    @Test
    fun examEndpointIsTheUserProvidedUrl() {
        val url = AhstuEndpoints.examTableUrl()
        assertEquals(
            "https://jwxt.ahstu.edu.cn/eams/stdExamTable!examTable.action?examBatch.id=862",
            url,
        )
        assertFalse(url.contains("ticket"))
        assertFalse(url.contains("password"))
    }

    @Test
    fun entryPageUsesTwoStepLikeTimetable() {
        assertEquals(
            "https://jwxt.ahstu.edu.cn/eams/stdExamTable.action",
            AhstuEndpoints.EXAM_ENTRY,
        )
        val src = readSource("app/src/main/java/dev/chronotable/core/net/ExamFetcher.kt")
        assertTrue(src.contains("EXAM_ENTRY"))
        assertTrue(src.contains("parseBatches"))
        // 安全：不得出现批量遍历/扫描 ID 的逻辑
        assertFalse(src.contains("for (id in"))
    }

    @Test
    fun examScreenHasThreeButtonsAndManualRefresh() {
        val src = readSource("app/src/main/java/dev/chronotable/ui/screens/ExamScreen.kt")
        assertTrue(src.contains("\"教务导入\""))
        assertTrue(src.indexOf("\"教务导入\"") < src.indexOf("\"添加考试\""))
        assertTrue(src.contains("\"刷新\""))
        assertTrue(src.contains("SourceDot"))
        assertTrue(src.contains("AppColor.ExamManualDot"))
        assertTrue(src.contains("ExamImportPhase.Preview"))
        // 仅手动：不能出现随页面进入自动触发的抓取
        assertFalse(src.contains("LaunchedEffect(Unit)"))
    }

    private fun readSource(path: String): String {
        for (candidate in listOf(path, path.removePrefix("app/"))) {
            val f = java.io.File(candidate)
            if (f.exists()) return f.readText()
        }
        throw AssertionError("找不到源码文件：$path（请在模块根目录运行测试）")
    }
}
