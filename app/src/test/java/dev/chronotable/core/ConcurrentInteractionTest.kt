package dev.chronotable.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.2.6「并发操作响应」回归（源码契约）。
 *
 * 底部导航的模型：点击立即改状态、`animateDpAsState` 自动追赶、没有动画锁、没有全屏拦截层。
 * 卡片旧实现是串行的三件套：`dismissing` 布尔锁 + `onDismiss()` 放在退出动画末尾 +
 * 全屏遮罩 `clickable` 吞掉下层所有触摸。
 *
 * 项目未引入 `compose-ui-test`，JVM 单测无法真正派发触摸事件，因此沿用项目既有做法
 * 用源码契约锁定关键结构；动画手感仍需真机确认。
 */
class ConcurrentInteractionTest {

    private val sheet = "app/src/main/java/dev/chronotable/ui/design/AppBottomSheet.kt"
    private val root = "app/src/main/java/dev/chronotable/ui/shell/AppRoot.kt"
    private val exam = "app/src/main/java/dev/chronotable/ui/screens/ExamScreen.kt"
    private val course = "app/src/main/java/dev/chronotable/ui/shell/CourseDetail.kt"
    private val bar = "app/src/main/java/dev/chronotable/ui/shell/BottomBar.kt"

    @Test
    fun dismissUpdatesStateImmediatelyAndHasNoAnimationLock() {
        val src = readSource(sheet)
        assertTrue("关闭必须立即回调 onDismiss，不能等退出动画", src.contains("val dismissAction: () -> Unit = { onDismiss() }"))
        assertFalse("不该再有 dismissing 布尔锁", src.contains("var dismissing"))
        assertFalse("不该再有动画期间吞掉操作的早退", src.contains("if (dismissing) return"))
        val exitTail = src.substringAfter("offset.animateTo(screenPx, tween(180", "").take(160)
        assertFalse("退出动画结束后不能再回调 onDismiss（状态早已清空）", exitTail.contains("onDismiss"))
        assertTrue("退出动画结束后才结束在场", src.indexOf("exitingDone = true") > src.indexOf("offset.animateTo(screenPx"))
    }

    @Test
    fun animationFollowsVisibleStateAndCanBeRedirected() {
        val src = readSource(sheet)
        assertTrue("动画应由 visible 状态驱动，而非 dismiss() 里起一次性协程", src.contains("LaunchedEffect(visible)"))
        assertTrue(src.contains("offset.animateTo(0f, spring(dampingRatio = 0.9f"))
        assertTrue(src.contains("offset.animateTo(screenPx, tween(180, easing = FastOutSlowInEasing))"))
        assertTrue("退出途中改主意要能从当前位移重定向", src.contains("exitingDone = false"))
        assertTrue("离场动画未播完前仍要在场", src.contains("val present = visible || !exitingDone"))
        assertTrue(src.contains("if (!present) return"))
    }

    @Test
    fun scrimCancelsFromTheFirstFrameButPassesThroughWhileExiting() {
        val src = readSource(sheet)
        // 1.2.7：settled 门控必须彻底移除，否则卡片弹起期间点空白无反应
        // 只查代码特征，避免注释里解释旧实现时误判
        assertFalse("不能再有 settled 状态变量", src.contains("var settled"))
        assertFalse("不能再把遮罩门控推迟到动画结束", src.contains("visible && settled"))
        assertTrue("遮罩从进场第一帧起即可点取消", Regex("""val interactive = visible\b""").containsMatchIn(src))
        assertTrue("遮罩 clickable 仍须条件挂载（退出期间放行）", src.contains("if (interactive) Modifier.clickable("))
        assertTrue("面板 draggable 仍须条件挂载", src.contains("if (visible) Modifier.draggable("))
        assertEquals("遮罩 clickable 只能有一处", 1, Regex("""Modifier\.clickable\(""").findAll(src).count())
        assertTrue("返回键只在在场期间接管", src.contains("BackHandler(enabled = present"))
        assertTrue("不在场时不绘制也不占用命中测试", src.contains("if (!present) return"))
    }

    @Test
    fun cancellingDuringEntranceRedirectsTheSpringAndKeepsExitPassThrough() {
        val src = readSource(sheet)
        // 1.2.6 缺陷：settled 在 spring 进场结束后才置 true，约 240ms 内遮罩没有 clickable。
        // 现在取消立即回调，LaunchedEffect(visible) 取消旧动画并从当前位移滑回，不排队、不重播。
        assertTrue("取消必须立即回调 onDismiss", src.contains("val dismissAction: () -> Unit = { onDismiss() }"))
        assertTrue("动画由 visible 单一状态驱动", src.contains("LaunchedEffect(visible)"))
        assertTrue(src.contains("offset.animateTo(0f, spring(dampingRatio = 0.9f"))
        assertTrue(src.contains("offset.animateTo(screenPx, tween(180, easing = FastOutSlowInEasing))"))
        assertTrue("离场动画未播完前仍要在场，但 interactive=false", src.contains("val present = visible || !exitingDone"))
        assertTrue(src.contains("if (interactive) Modifier.clickable("))
    }

    @Test
    fun animationSpecsAreUnchanged() {
        // 并发改造不得改变 1.2.3 定下的动画风格
        val src = readSource(sheet)
        assertTrue(src.contains("0.26f * scrim"))
        assertTrue(src.contains("offset.value / 900f"))
        assertTrue(src.contains("spring(dampingRatio = 0.9f"))
        assertTrue(src.contains("spring(dampingRatio = 0.85f, stiffness = 700f)"))
        assertTrue(src.contains("WindowInsets.navigationBars"))
    }

    @Test
    fun bothDetailSheetsAreControlledByVisible() {
        assertTrue(readSource(course).contains("AppBottomSheet(visible = visible, onDismiss = onDismiss)"))
        val examSrc = readSource(exam)
        assertTrue(examSrc.contains("AppBottomSheet(visible = visible, onDismiss = onDismiss)"))
        assertTrue(examSrc.contains("visible = detailExam != null"))
        assertTrue(readSource(root).contains("visible = selected != null"))
    }

    @Test
    fun snapshotsKeepExitAnimationAliveAfterStateClears() {
        val rootSrc = readSource(root)
        assertTrue(rootSrc.contains("SideEffect { if (selected != null) lastSelected.value = selected }"))
        assertTrue(rootSrc.contains("val sheetCourse = selected ?: lastSelected.value"))
        assertTrue(rootSrc.contains("key(sheetCourse.id)"))
        val examSrc = readSource(exam)
        assertTrue(examSrc.contains("val sheetExam = detailExam ?: lastDetail.value"))
        assertTrue(examSrc.contains("onDismiss = { detailExam = null }"))
        assertTrue(examSrc.contains("onClick = { detailExam = exam }"))
    }

    @Test
    fun tabSwitchIsConcurrentAndDoesNotLeaveAFloatingCourseSheet() {
        val src = readSource(root)
        assertTrue("切页必须与卡片离场同时发生", src.contains("onTab = { tab -> vm.select(null); vm.setTab(tab) }"))
        assertFalse("不能再直接把 setTab 绑上去而遗留跨页卡片", src.contains("onTab = vm::setTab"))
    }

    @Test
    fun bottomBarReferenceModelHasNoLocks() {
        val src = readSource(bar)
        assertTrue(src.contains("animateDpAsState("))
        assertTrue(src.contains("clickable(interactionSource = src, indication = null, onClick = onClick)"))
        assertFalse("导航条不该有动画进行中的禁用态", src.contains("enabled = !"))
        assertFalse(src.contains("var isAnimating"))
    }

    @Test
    fun examDeleteIsGuardedWhileSheetIsExiting() {
        val src = readSource(exam)
        assertTrue("卡片滑走时不能重复触发删除", src.contains("if (visible) { onRemove(exam.id); dismiss() }"))
    }

    private fun readSource(path: String): String {
        for (candidate in listOf(path, path.removePrefix("app/"))) {
            val f = java.io.File(candidate)
            if (f.exists()) return f.readText()
        }
        throw AssertionError("找不到源码文件：$path（请在模块根目录运行测试）")
    }
}
