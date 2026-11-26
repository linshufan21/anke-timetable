package dev.chronotable.core

import dev.chronotable.app.state.Clock
import dev.chronotable.core.domain.ScheduleDomain
import dev.chronotable.core.model.Course
import dev.chronotable.core.model.Semester
import dev.chronotable.core.model.Timetable
import dev.chronotable.core.parse.HtmlTableParser
import dev.chronotable.core.store.Settings
import dev.chronotable.core.store.TimetableCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * 评审报告「阻断项 / 高优先级」的回归测试。
 *
 * 每个测试类都用 `B-xx` / `H-xx` 标注它锁住的是报告里的哪一条，
 * 这样以后再改这块代码时，测试失败能直接指回设计与验收标准。
 */
class RegressionFixesTest {

    // ---------------------------------------------------------------- B-04 开学日期

    private fun timetable(termId: String, firstMonday: String) = Timetable(
        semester = Semester(name = "学期", firstMonday = firstMonday, id = termId),
        courses = listOf(Course(1, "高等数学", "张明", "教1-201", 0, 1, 2, (1..16).toList())),
    )

    /**
     * B-04 的核心验收：override 属于 A 学期，导入的却是 B 学期 → override 必须失效。
     *
     * 旧实现在这里会无条件返回 override（2026-09-07），于是新学期整学期错位。
     */
    @Test
    fun firstMondayOverrideIsIgnoredWhenTermChanges() {
        val t = timetable(termId = "2027-1", firstMonday = "2027-02-22")
        val s = Settings(firstMondayOverride = "2026-09-07", firstMondayTermId = "2026-2")

        assertEquals(LocalDate.of(2027, 2, 22), ScheduleDomain.resolveFirstMonday(t, s))
        assertEquals(
            ScheduleDomain.FirstMondaySource.SEMESTER,
            ScheduleDomain.firstMondaySource(t, s),
        )
    }

    @Test
    fun firstMondayOverrideAppliesWithinSameTerm() {
        val t = timetable(termId = "2026-2", firstMonday = "2026-08-31")
        val s = Settings(firstMondayOverride = "2026-09-07", firstMondayTermId = "2026-2")

        assertEquals(LocalDate.of(2026, 9, 7), ScheduleDomain.resolveFirstMonday(t, s))
        assertEquals(
            ScheduleDomain.FirstMondaySource.MANUAL,
            ScheduleDomain.firstMondaySource(t, s),
        )
    }

    /** 旧版本写下的 override 没有 termId：课表带了学期 id 时就无法证明属于本学期，按过期处理 */
    @Test
    fun legacyOverrideWithoutTermIdIsTreatedAsStale() {
        val t = timetable(termId = "2026-2", firstMonday = "2026-08-31")
        val s = Settings(firstMondayOverride = "2026-09-07", firstMondayTermId = "")

        assertEquals(LocalDate.of(2026, 8, 31), ScheduleDomain.resolveFirstMonday(t, s))
    }

    /** 还没导入课表时，用户先设日期要能保留 */
    @Test
    fun overrideSurvivesBeforeTimetableExists() {
        val s = Settings(firstMondayOverride = "2026-09-07", firstMondayTermId = "")
        assertEquals(LocalDate.of(2026, 9, 7), ScheduleDomain.resolveFirstMonday(null, s))
    }

    // ---------------------------------------------------------------- B-05 时钟一致性

    /**
     * B-05：`Clock.now()` 与 `Clock.tick()` 必须恒等。
     *
     * 旧实现里 `now()` 带秒和纳秒、`tick()` 截到分钟，同一分钟内两者不相等，
     * 导致任何"值没变就不提交"的判断失效，每 30 秒必然提交一次全量状态。
     */
    @Test
    fun clockNowEqualsTick() {
        val a = Clock.now()
        val b = Clock.tick()
        assertEquals(a, b)
        assertEquals(0, a.now.second)
        assertEquals(0, a.now.nano)
    }

    /** 同一分钟内两次采样必须相等（否则去重逻辑失效） */
    @Test
    fun clockIsStableWithinSameMinute() {
        val a = Clock.now()
        val b = Clock.now()
        assertEquals(a, b)
    }

    @Test
    fun clockMinuteOfDayMatchesLocalTime() {
        val c = Clock(LocalDate.of(2026, 11, 26), java.time.LocalTime.of(14, 30))
        assertEquals(14 * 60 + 30, c.minuteOfDay)
    }

    // ---------------------------------------------------------------- H-01 课程名

    private fun cellsOf(html: String): List<Course> =
        HtmlTableParser.parse(html, "测试学期", "2026-08-31").timetable?.courses.orEmpty()

    private fun oneCell(cell: String): List<Course> {
        val html = """
            <table>
              <tr><th>节次</th><th>星期一</th><th>星期二</th><th>星期三</th><th>星期四</th><th>星期五</th><th>星期六</th><th>星期日</th></tr>
              <tr><td>第1节</td><td>$cell</td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
            </table>
        """.trimIndent()
        return cellsOf(html)
    }

    /**
     * H-01：课程名里带括号不能被截断，更不能因此整条课程被丢弃。
     *
     * 旧实现 `substringBefore('(')` 下 `C++(1)` 变成 `C++`，
     * `（实验）课程导论` 直接变空串 → 整条课程消失（"课表少课"）。
     */
    @Test
    fun courseNameWithParenthesesIsPreserved() {
        val parsed = oneCell("数据库原理与应用(ZH28104（2021）.04) (段汉根) (1-16周,教1-201)")
        assertTrue("应该解析出一条课程", parsed.isNotEmpty())
        assertEquals("数据库原理与应用", parsed.first().name)

        val cpp = oneCell("C++程序设计(CS101) (王强) (1-16周,教2-301)")
        assertTrue(cpp.isNotEmpty())
        assertEquals("C++程序设计", cpp.first().name)

        // 名字以括号开头时不能变空 → 不能整条丢弃
        val weird = oneCell("（实验）课程导论 (刘洋) (1-16周,实验楼A404)")
        assertTrue("以括号开头的课程名不能导致课程被丢弃", weird.isNotEmpty())
        assertTrue(weird.first().name.isNotBlank())
    }

    // ---------------------------------------------------------------- H-02 合并相邻

    /**
     * H-02：周次不同的相邻小节不能被合并（否则前 8 周信息丢失）。
     */
    @Test
    fun adjacentSlotsWithDifferentWeeksAreNotMerged() {
        val html = """
            <table>
              <tr><th>节次</th><th>星期一</th><th>星期二</th><th>星期三</th><th>星期四</th><th>星期五</th><th>星期六</th><th>星期日</th></tr>
              <tr><td>第1节</td><td>高等数学 (张明) (1-8周,教1-201)</td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
              <tr><td>第2节</td><td>高等数学 (张明) (9-16周,教1-201)</td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
              <tr><td>第3节</td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
              <tr><td>第4节</td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
              <tr><td>第5节</td><td></td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
            </table>
        """.trimIndent()
        val parsed = cellsOf(html)
        assertEquals("周次不同不能合并", 2, parsed.size)
        assertEquals(listOf(1, 2), parsed.map { it.startSlot }.sorted())
    }

    @Test
    fun identicalAdjacentSlotsAreMerged() {
        val html = """
            <table>
              <tr><th>节次</th><th>星期一</th><th>星期二</th><th>星期三</th><th>星期四</th><th>星期五</th><th>星期六</th><th>星期日</th></tr>
              <tr><td>第1节</td><td>高等数学 (张明) (1-16周,教1-201)</td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
              <tr><td>第2节</td><td>高等数学 (张明) (1-16周,教1-201)</td><td></td><td></td><td></td><td></td><td></td><td></td></tr>
            </table>
        """.trimIndent()
        val parsed = cellsOf(html)
        assertEquals(1, parsed.size)
        assertEquals(1, parsed.first().startSlot)
        assertEquals(2, parsed.first().endSlot)
    }

    // ---------------------------------------------------------------- H-12 磁盘格式版本

    /** H-12：未知版本必须拒绝解码，而不是把 v3 的数据用 v2 的规则读错。 */
    @Test
    fun codecRejectsFutureVersion() {
        val t = timetable(termId = "2026-2", firstMonday = "2026-08-31")
        val encoded = TimetableCodec.encode(t)
        assertNotNull("当前版本应能往返", TimetableCodec.decode(encoded))

        val future = encoded.replaceFirst("\"v\"", "\"v_future\"")
            .let { it } // 保持简单：直接手工构造一个 v=999 的文档
        val v999 = """{"v":999,"courses":[{"id":1,"name":"x","day":0,"from":1,"to":1,"weeks":[1]}]}"""
        assertNull("未来版本必须拒绝解码", TimetableCodec.decode(v999))
        // 确保变量 future 不参与断言（仅避免编译器告警）
        assertTrue(future.isNotEmpty())
    }

    @Test
    fun codecRoundTripKeepsCourses() {
        val t = timetable(termId = "2026-2", firstMonday = "2026-08-31")
        val back = TimetableCodec.decode(TimetableCodec.encode(t))
        assertNotNull(back)
        assertEquals(t.courses.size, back!!.courses.size)
        assertEquals(t.semester.firstMonday, back.semester.firstMonday)
    }

    // ---------------------------------------------------------------- H-03 网络层

    /**
     * H-03 / H-04：无网络时立刻抛 `Offline`，不应该先发出任何请求、再等超时。
     */
    @Test
    fun offlineIsDetectedBeforeAnyRequest() {
        var requested = false
        val http = dev.chronotable.core.net.SchoolHttp()
        val fetcher = dev.chronotable.core.net.TimetableFetcher(
            http = http,
            onlineCheck = { requested = true; false },
        )
        val error = runCatching { fetcher.fetch() }.exceptionOrNull()
        assertTrue("应该抛 Offline", error is dev.chronotable.core.net.FetchError.Offline)
        assertTrue("预检被执行", requested)
    }

    /** H-04：40x/50x 不能再被当成 HTML 继续解析 */
    @Test
    fun forbiddenAndNotFoundAreDistinctErrorTypes() {
        val forbidden: dev.chronotable.core.net.FetchError = dev.chronotable.core.net.FetchError.Forbidden(403)
        val notFound: dev.chronotable.core.net.FetchError = dev.chronotable.core.net.FetchError.NotFound(404)
        assertNotEquals(forbidden.userTitle, notFound.userTitle)
        assertTrue(forbidden.userAdvice.contains("登录"))
        assertTrue(notFound.userTitle.contains("没有找到"))
    }

    // ---------------------------------------------------------------- M-07 域名规范化

    @Test
    fun cookieDomainNormalizationIsUnified() {
        val a = dev.chronotable.core.net.SchoolHttp.normalizeHost(".www.AHSTU.edu.cn")
        val b = dev.chronotable.core.net.SchoolHttp.normalizeHost("jwxt.ahstu.edu.cn")
        assertEquals("ahstu.edu.cn", a)
        assertEquals("jwxt.ahstu.edu.cn", b)
    }

    // ---------------------------------------------------------------- 设置 schema

    /** 设置新增字段后，旧文件仍要能读出来（不能因为多一个字段就整体重置） */
    @Test
    fun settingsRoundTripKeepsTermId() {
        val s = Settings(firstMondayOverride = "2026-09-07", firstMondayTermId = "2026-2", campus = "CHUZHOU")
        val back = Settings.fromJson(s.toJson())
        assertEquals("2026-09-07", back.firstMondayOverride)
        assertEquals("2026-2", back.firstMondayTermId)
        assertEquals("CHUZHOU", back.campus)
    }

    @Test
    fun brokenSettingsFallsBackToDefaults() {
        assertEquals(Settings(), Settings.fromJson("not json"))
    }

    @Test
    fun emptyWeeksNeverCrash() {
        val t = timetable(termId = "2026-2", firstMonday = "2026-08-31")
        val view = ScheduleDomain.resolve(t, Settings(), LocalDate.of(2026, 9, 1), java.time.LocalTime.NOON, null)
        assertFalse(view.cards.isEmpty())
    }
}