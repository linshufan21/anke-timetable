package dev.chronotable.core

import dev.chronotable.core.labelWithTime
import dev.chronotable.core.model.Campus
import dev.chronotable.core.model.Exam
import dev.chronotable.core.model.ExamBatch
import dev.chronotable.core.net.AhstuEndpoints
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/**
 * 1.2.2 的三组交互 / 稳定性回归：
 *  1. 批次切换 HTTP 500：数据页必须始终带必需的 examBatch.id；
 *  2. 考试列表精简 + 底部详情卡片 + 「时间待定」文案；
 *  3. 课表课程块单击即弹出详情（pointerInput key 不能随重组变化）。
 *
 * 手势与 Compose 结构在 JVM 单测里无法真正点击，用源码契约断言锁住关键实现，
 * 与项目里 LoginFlowRegressionTest 的做法一致。
 */
class ExamInteractionRegressionTest {

    // ------------------------------------------------ 批次切换 500

    @Test
    fun examTypeSwitchStillCarriesRequiredBatchId() {
        // 1.2.1 点「期末考试」会拼出 ?examType.id=1，本校 Struts action 取不到批次 → 500
        val url = AhstuEndpoints.examTableUrl(ExamBatch("examType.id", "1", "期末考试"), "203")
        assertTrue(url.contains("examBatch.id=862"))
        assertTrue(url.contains("examType.id=1"))
        assertTrue(url.contains("semester.id=203"))
        assertFalse(url.contains("?examType.id="))
    }

    @Test
    fun realBatchSwitchKeepsUrlShape() {
        val url = AhstuEndpoints.examTableUrl(ExamBatch("examBatch.id", "863", "期末考试"))
        assertEquals(
            "https://jwxt.ahstu.edu.cn/eams/stdExamTable!examTable.action?examBatch.id=863",
            url,
        )
    }

    @Test
    fun inventedBatchTypesAreNotOfferedInUi() {
        val screen = readSource("app/src/main/java/dev/chronotable/ui/screens/ExamScreen.kt")
        assertFalse("界面不能再出现虚构的 examType 兜底选项", screen.contains("fallbackTypes()"))
        assertFalse(screen.contains("重新抓取当前批次"))
    }

    @Test
    fun examScreenHasNoDebugTextBetweenTitleAndButtons() {
        val screen = readSource("app/src/main/java/dev/chronotable/ui/screens/ExamScreen.kt")
        // 1.2.4：标题与三个按钮之间不放摘要、批次说明、诊断入口、图例等调试性文字
        for (noise in listOf("下一场", "当前考试批次", "切换考试批次", "查看抓取诊断", "知道了", "手动 / 粘贴")) {
            assertFalse("考试页不应再出现「$noise」", screen.contains(noise))
        }
        // 功能入口必须还在
        assertTrue(screen.contains("\"教务导入\""))
        assertTrue(screen.contains("\"添加考试\""))
        assertTrue(screen.contains("\"粘贴导入\""))
        assertTrue(screen.contains("\"刷新\""))
    }

    @Test
    fun examFailuresAreReportedViaToast() {
        val main = readSource("app/src/main/java/dev/chronotable/MainActivity.kt")
        assertTrue("events 通道必须有收集者，否则 notify 永不显示", main.contains("vm.events.collect"))
        val useCase = readSource("app/src/main/java/dev/chronotable/app/login/ExamImportUseCase.kt")
        assertTrue(useCase.contains("没有识别到考试安排，原有考试未改动"))
        assertTrue(useCase.contains("已有考试未改动"))
    }

    @Test
    fun fetcherIgnoresBatchTypesNotPresentOnPage() {
        val fetcher = readSource("app/src/main/java/dev/chronotable/core/net/ExamFetcher.kt")
        assertTrue(fetcher.contains("忽略页面未提供的批次参数"))
        assertTrue(fetcher.contains("candidates.any"))
        assertTrue(fetcher.contains("lastDiagnostics"))
    }

    @Test
    fun failureDiagnosticsIncludeFullProcessLog() {
        val useCase = readSource("app/src/main/java/dev/chronotable/app/login/ExamImportUseCase.kt")
        assertTrue(useCase.contains("fetcher.lastDiagnostics"))
        assertTrue(useCase.contains("diagnostics = emptyList()"))
    }

    // ------------------------------------------------ 列表与详情卡片

    @Test
    fun examListRowIsCompactAndOpensBottomDetail() {
        val screen = readSource("app/src/main/java/dev/chronotable/ui/screens/ExamScreen.kt")
        assertTrue(screen.contains("ExamDetailSheet"))
        assertTrue(screen.contains("AppBottomSheet"))
        assertTrue(screen.contains("detailExam"))
        // 主目录行：整行可点，只显示科目与时间
        assertTrue(screen.contains("exam.dateText()"))
        assertTrue(screen.contains("exam.timeLabel()"))
        assertTrue(screen.contains(".clickable(onClick = onClick)"))
        // 删除入口已收进底部卡片，列表行里不再有红色删除按钮
        val row = screen.substringAfter("private fun ExamRow(").substringBefore("private fun ExamEditor(")
        assertFalse(row.contains("删除"))
    }

    @Test
    fun examWithoutExactTimeDoesNotShowMidnight() {
        val exam = Exam(
            id = 1,
            name = "数据库原理与应用",
            start = LocalDateTime.of(2026, 12, 11, 0, 0),
            source = Exam.SOURCE_EAMS,
        )
        assertFalse(exam.hasExactTime)
        assertTrue(exam.shortTime().contains("时间待定"))
        assertFalse(exam.shortTime().contains("00:00"))
        assertTrue(exam.timeLabel().contains("时间待定"))
        assertEquals("12月11日 周五", exam.dateText())
        // 没给具体时刻的考试，当天上午仍应算「即将到来」
        assertFalse(exam.isPast(LocalDateTime.of(2026, 12, 11, 10, 0)))
        assertTrue(exam.isPast(LocalDateTime.of(2026, 12, 12, 0, 1)))
    }

    @Test
    fun examWithExactTimeStillShowsClockAndRange() {
        val exam = Exam(
            id = 2,
            name = "高等数学",
            start = LocalDateTime.of(2026, 12, 30, 9, 0),
            end = LocalDateTime.of(2026, 12, 30, 11, 0),
        )
        assertTrue(exam.hasExactTime)
        assertTrue(exam.shortTime().contains("09:00"))
        assertEquals("09:00–11:00", exam.timeLabel())
    }

    // ------------------------------------------------ 课表单击

    @Test
    fun tapGestureDoesNotRestartOnPressRecomposition() {
        val interaction = readSource("app/src/main/java/dev/chronotable/ui/design/Interaction.kt")
        assertTrue(interaction.contains("rememberUpdatedState"))
        assertTrue(interaction.contains("pointerInput(slopPx, flingPx)"))
        assertFalse("回调 lambda 不能再作为 pointerInput 的 key", interaction.contains("pointerInput(onTap"))
        assertTrue(interaction.contains("currentOnTap.value"))
        // 滑动不误触的位移判定必须保留
        assertTrue(interaction.contains("distance > slopPx"))
    }

    // ------------------------------------------------ 1.2.3：统一底部卡片 / 考试时间 / 校区名

    @Test
    fun bothDetailSheetsUseTheSharedBottomSheet() {
        val exam = readSource("app/src/main/java/dev/chronotable/ui/screens/ExamScreen.kt")
        val course = readSource("app/src/main/java/dev/chronotable/ui/shell/CourseDetail.kt")
        val shared = readSource("app/src/main/java/dev/chronotable/ui/design/AppBottomSheet.kt")
        // 1.2.6：改为受控可见性，状态即时、动画追赶、输入不阻塞
        assertTrue(exam.contains("AppBottomSheet(visible = visible"))
        assertTrue(course.contains("AppBottomSheet(visible = visible"))
        // 遮罩透明度跟随面板位移连续变化，不再用固定黑色遮罩（卡片上方阴影会闪烁）
        assertTrue(shared.contains("0.26f * scrim"))
        assertTrue(shared.contains("offset.value / 900f"))
        assertTrue(shared.contains("spring(dampingRatio = 0.9f"))
        assertFalse("考试卡片不能再自带固定遮罩", exam.contains("0x66000000"))
    }

    @Test
    fun examDateAndTimeAreOneField() {
        val screen = readSource("app/src/main/java/dev/chronotable/ui/screens/ExamScreen.kt")
        assertTrue(screen.contains("DetailLine(\"考试时间\""))
        assertFalse(screen.contains("DetailLine(\"日期\""))
        assertFalse(screen.contains("DetailLine(\"时间\""))
        // 与「时间待定」语义重复的自动备注不再展示
        assertTrue(screen.contains("未提供具体时间"))
        assertTrue(screen.contains("filter {"))
    }

    @Test
    fun examWithoutExactTimeShowsShortPendingLabel() {
        val exam = Exam(id = 3, name = "数据库原理与应用", start = LocalDateTime.of(2026, 12, 11, 0, 0))
        assertEquals("时间待定", exam.timeLabel())
        assertFalse(exam.shortTime().contains("00:00"))
    }

    @Test
    fun campusDisplayNameIsLonghuFengyang() {
        assertEquals("龙湖/凤阳", Campus.FENGYANG.shortLabel)
        assertEquals("龙湖/凤阳校区", Campus.FENGYANG.label)
        assertEquals("龙湖/凤阳校区 · 第1节 08:00", Campus.FENGYANG.labelWithTime())
        // 存储值仍是 FENGYANG，旧设置不会失效
        assertEquals(Campus.FENGYANG, Campus.of("FENGYANG"))
        assertEquals("滁州", Campus.CHUZHOU.shortLabel)
    }

    @Test
    fun campusSegmentedButtonUsesShortLabel() {
        val settings = readSource("app/src/main/java/dev/chronotable/ui/screens/SettingsScreen.kt")
        assertTrue(settings.contains("campus.shortLabel"))
        assertFalse(settings.contains("substringBefore(\" /\")"))
    }

    // ------------------------------------------------ 1.2.4：标题 / 滑块 / 精简

    @Test
    fun allThreePageTitlesUseTheSameLargeStyle() {
        val week = readSource("app/src/main/java/dev/chronotable/ui/schedule/WeekStrip.kt")
        val settings = readSource("app/src/main/java/dev/chronotable/ui/screens/SettingsScreen.kt")
        val exam = readSource("app/src/main/java/dev/chronotable/ui/screens/ExamScreen.kt")
        assertTrue(Regex("\"课表\"[\\s\\S]{0,180}AppType.Large").containsMatchIn(week))
        assertTrue(Regex("\"设置\"[\\s\\S]{0,80}AppType.Large").containsMatchIn(settings))
        assertTrue(Regex("\"考试\"[\\s\\S]{0,80}AppType.Large").containsMatchIn(exam))
    }

    @Test
    fun campusSwitchUsesSlidingPillLikeBottomBar() {
        val settings = readSource("app/src/main/java/dev/chronotable/ui/screens/SettingsScreen.kt")
        val bottom = readSource("app/src/main/java/dev/chronotable/ui/shell/BottomBar.kt")
        assertTrue(settings.contains("BoxWithConstraints"))
        assertTrue(settings.contains("animateDpAsState"))
        assertTrue(settings.contains("campus-pill"))
        // 与底部导航栏同一套弹簧参数，保证手感一致
        val springSpec = "spring(dampingRatio = 0.8f, stiffness = 520f)"
        assertTrue(settings.contains(springSpec))
        assertTrue(bottom.contains("dampingRatio = 0.8f"))
        // 不再用「两个各自渐变底色」的做法
        assertFalse(settings.contains("label = \"campus-seg\""))
    }

    private fun readSource(path: String): String {
        for (candidate in listOf(path, path.removePrefix("app/"))) {
            val f = java.io.File(candidate)
            if (f.exists()) return f.readText()
        }
        throw AssertionError("找不到源码文件：$path（请在模块根目录运行测试）")
    }
}
