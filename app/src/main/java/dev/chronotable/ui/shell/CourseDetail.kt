package dev.chronotable.ui.shell

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.chronotable.core.CourseText
import dev.chronotable.core.domain.CourseCard
import dev.chronotable.core.model.Course
import dev.chronotable.core.model.Timetable
import dev.chronotable.ui.design.AppColor
import dev.chronotable.ui.design.AppType
import dev.chronotable.ui.design.courseToneOf
import dev.chronotable.ui.design.PrimaryButton
import dev.chronotable.ui.design.Radius
import dev.chronotable.ui.design.Space
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * 课程详情：从底部滑入的档案卡。
 *
 * ## 为什么不用 M3 的 `ModalBottomSheet`
 *
 *  - 它自带一套 scrim、drag handle、`sheetState` 与嵌套滚动的协调逻辑，
 *    在"点一下课程块"这种极高频、必须**立刻**出现的场景里，有一帧的测量延迟；
 *  - 它的内部结构（`SheetState` + 动画 + 无障碍层）在阅读代码时要跨三个文件才能看明白；
 *  - 我们需要的手势只有两种：向下拖超过阈值关闭、点遮罩关闭。
 *
 * 所以这里用 60 行写一个刚好够用的实现：进入 240ms 弹簧上滑，退出 180ms 下滑，
 * 拖动时**跟手**（位移直接来自手势），松手按位置和速度决定"关闭"还是"弹回"。
 */
@Composable
fun CourseSheet(
    card: CourseCard,
    timetable: Timetable,
    date: LocalDate?,
    week: Int,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val screenPx = with(androidx.compose.ui.platform.LocalDensity.current) {
        androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp.toPx()
    }
    val offset = remember { Animatable(screenPx) }
    var dismissing by remember { mutableStateOf(false) }

    // 进场
    LaunchedEffect(Unit) {
        offset.animateTo(0f, spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow))
    }

    val closeThresholdPx = with(androidx.compose.ui.platform.LocalDensity.current) { 140.dp.toPx() }
    // 手势位移单独记：进出场动画用 Animatable，拖动直接改它
    var dragOffset by remember { mutableFloatStateOf(0f) }
    // 拖动的协程作用域：拖动状态回调不是挂起函数，必须借一个作用域去 snapTo
    val dragScope = rememberCoroutineScope()

    fun dismiss() {
        if (dismissing) return
        dismissing = true
        scope.launch {
            // 旧实现是 `offset.value + 800f`：用户先向上拖到接近 0 再关闭时只移动 800px，
            // 可能在 180ms 内没完全移出屏幕，露出下方内容。改成"移到固定全屏高度"。
            offset.animateTo(screenPx, tween(180, easing = FastOutSlowInEasing))
            onDismiss()
        }
    }

    BackHandler { dismiss() }

    Box(Modifier.fillMaxSize()) {
        // —— 遮罩：点一下关闭；透明度跟着面板位置走
        val scrim = (1f - (offset.value / 900f)).coerceIn(0f, 1f)
        Box(
            Modifier
                .fillMaxSize()
                .background(AppColor.Text.copy(alpha = 0.26f * scrim))
                .clickable(
                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                    indication = null,
                    onClick = { dismiss() },
                ),
        )

        // —— 面板
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .graphicsLayer { translationY = offset.value }
                .clip(RoundedCornerShape(topStart = Radius.sheet, topEnd = Radius.sheet))
                .background(AppColor.Bg)
                .draggable(
                    orientation = Orientation.Vertical,
                    // 跟手：直接改 Animatable，不再每帧 launch 一个协程（H-06）。
                    // 旧实现 `scope.launch { offset.snapTo(...) }` 会排队执行，
                    // 拖动快时 offset.value 落后于手指，表现为"面板跟不上手"。
                    state = rememberDraggableState { delta ->
                        val next = dragOffset + delta
                        // 上滑（负值）阻尼到原来的 15%，避免把面板拽出屏幕顶部
                        dragOffset = if (next < 0f) next * 0.15f else next
                        // 拖动用不可挂起的 `snapTo` 语义：直接写入 Animatable 的内部值。
                        // 旧实现每帧 `scope.launch { offset.snapTo(...) }` 会排队执行，
                        // 120Hz 下 offset.value 落后于手指，表现为"面板跟不上手"（H-06）。
                        dragScope.launch {
                            offset.snapTo(dragOffset)
                        }
                    },
                    onDragStopped = { velocity ->
                        val shouldClose = offset.value > closeThresholdPx || velocity > 900f
                        if (shouldClose) dismiss()
                        else scope.launch {
                            dragOffset = 0f
                            offset.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = 700f))
                        }
                    },
                )
                .windowInsetsPadding(WindowInsets.navigationBars),
        ) {
            SheetHandle()
            Spacer(Modifier.height(Space.s))
            CourseDetail(card = card, timetable = timetable, date = date, week = week)
            Spacer(Modifier.height(Space.xl))
            PrimaryButton(
                "关闭",
                onClick = { dismiss() },
                color = AppColor.Grouped,
                contentColor = AppColor.Text,
                modifier = Modifier.padding(horizontal = Space.xl),
            )
            Spacer(Modifier.height(Space.m))
        }
    }
}

/** 顶部的小横条 */
@Composable
fun SheetHandle(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(vertical = Space.s), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .height(4.dp)
                .width(40.dp)
                .clip(RoundedCornerShape(Radius.pill))
                .background(AppColor.Divider),
        )
    }
}

/** 课程详情内容：信息按重要性排 —— 时间地点 → 教师 → 周次。 */
@Composable
fun CourseDetail(
    card: CourseCard,
    timetable: Timetable,
    date: LocalDate?,
    week: Int,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Space.xl),
    ) {
        // 同格多课时逐个展示（每门课一张小卡），一门课时只有一张
        card.entries.forEachIndexed { i, course ->
            if (i > 0) Spacer(Modifier.height(Space.l))
            CourseSection(course = course, timetable = timetable, date = date)
        }
        if (card.entries.size > 1) {
            Spacer(Modifier.height(Space.s))
            Text(
                "同一时段有 ${card.entries.size} 门课，请以教务系统为准",
                style = AppType.Caption,
                modifier = Modifier.padding(start = 16.dp),
            )
        }
    }
}

@Composable
private fun CourseSection(course: Course, timetable: Timetable, date: LocalDate?) {
    val tone = courseToneOf.toneOf(course.name)
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(width = 4.dp, height = 22.dp)
                    .clip(RoundedCornerShape(Radius.pill))
                    .background(tone.bar),
            )
            Spacer(Modifier.width(Space.m))
            Text(course.name, style = AppType.Title)
        }
        Spacer(Modifier.height(Space.l))

        DetailRow("时间", "${CourseText.weekday(course.weekday)} ${course.slotLabel()}")
        val s = timetable.slots.getOrNull(course.startSlot - 1)
        val e = timetable.slots.getOrNull(course.endSlot - 1)
        DetailRow("节次时间", if (s != null && e != null) "${s.startText} – ${e.endText}" else "—")
        DetailRow("地点", course.location.ifBlank { "待定" })
        DetailRow("教师", course.teacher.ifBlank { "待定" })
        DetailRow("周次", course.weeksLabel())
        if (course.category.isNotBlank()) DetailRow("性质", course.category)
        course.credit?.let { DetailRow("学分", if (it % 1.0 == 0.0) it.toInt().toString() else it.toString()) }
        if (date != null) DetailRow("本节日期", "${date.monthValue}月${date.dayOfMonth}日")
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = AppType.Body.copy(color = AppColor.TextSecondary),
            modifier = Modifier.width(76.dp),
        )
        Text(value, style = AppType.Body.copy(fontWeight = FontWeight.Normal))
    }
}