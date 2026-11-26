package dev.chronotable.ui.schedule

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chronotable.core.CourseText
import dev.chronotable.core.domain.CourseCard
import dev.chronotable.core.domain.ScheduleView
import dev.chronotable.core.model.Course
import dev.chronotable.core.model.Timetable
import dev.chronotable.ui.design.AppColor
import dev.chronotable.ui.design.AppType
import dev.chronotable.ui.design.Radius
import dev.chronotable.ui.design.courseToneOf
import dev.chronotable.ui.design.tapGesture
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 课程网格。
 *
 * ## 布局契约（全项目对齐的唯一依据）
 *
 *  - 左列是节次列，宽 [GridMetrics.timeColWidth]；
 *  - 右侧 N 个日列**等分剩余宽度**；
 *  - 行高 = `max(可用高度 / 节数, GridMetrics.rowHeight)`。
 *    **只有当"可视区放得下"时才等分铺满**；放不下（矮屏 / 横屏 / 分屏 / 大字号 / 节数 > 12）
 *    就退回最小行高并启用纵向滚动 —— 这样内容永远不会被压扁或被裁掉。
 *
 * ## 为什么必须能滚
 *
 * 旧实现里 `rowPx = floor(availPx / count)` 恒等于"铺满可视区"，
 * 于是节数越多每行越矮：12 节在 640dp 高的屏上每行只剩 ~50dp 还是够的，
 * 但用户把系统字体开到 1.3×、或横屏（可用高度骤降到 ~300dp）时，
 * 12 行被压成每行 25dp，课程名两行都放不下；`GridMetrics.rowHeight` 这个
 * "低于它就滚动"的约定当时写了却**从未被引用**。
 *
 * ## 换周手势
 *
 * 网格自己**不**拦截任何指针：换周只有两个入口（点「‹ ›」、点「回到本周」）。
 * 课程块的点击交给 [CourseBlockCard] 自己的 [tapGesture]（按位移判定，纵向滚动不误触）。
 * 纵向滑动归 [verticalScroll]。
 */
@Composable
fun ScheduleGrid(
    timetable: Timetable,
    view: ScheduleView,
    onCourseClick: (Course) -> Unit,
    modifier: Modifier = Modifier,
) {
    val dayCount = view.dayCount
    val slots = timetable.slots
    val count = slots.size.coerceAtLeast(1)

    BoxWithConstraints(modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val availPx = with(density) { maxHeight.toPx() }
        val availW = with(density) { maxWidth.toPx() }
        val timeColPx = with(density) { GridMetrics.timeColWidth.toPx() }
        val minRowPx = with(density) { GridMetrics.rowHeight.toPx() }

        // —— 几何：只在尺寸 / 天数 / 节数变化时重算（切周不重算）
        val geom = remember(availPx, availW, dayCount, count, minRowPx) {
            val fitted = floor(availPx / count)
            // 放得下 → 等分铺满；放不下 → 最小行高 + 滚动
            val rowPx = if (fitted >= minRowPx) fitted else minRowPx
            val colPx = floor((availW - timeColPx) / dayCount).coerceAtLeast(1f)
            GridGeometry(
                rowPx = rowPx,
                colPx = colPx,
                timeColPx = timeColPx,
                rows = count,
                days = dayCount,
                scrollable = rowPx * count > availPx + 0.5f,
            )
        }

        if (geom.scrollable) {
            // 网格总高度超出可视区：换成纵向滚动。
            // 用 BoxWithConstraints 测到的高度当"可视窗口"，网格自身高度由行数×行高决定。
            Box(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState()),
            ) {
                GridContent(timetable, view, geom, onCourseClick)
            }
        } else {
            GridContent(timetable, view, geom, onCourseClick)
        }
    }
}

/** 一次布局期算好的网格几何 */
private data class GridGeometry(
    val rowPx: Float,
    val colPx: Float,
    val timeColPx: Float,
    val rows: Int,
    val days: Int,
    /** 内容高于可视区，需要纵向滚动 */
    val scrollable: Boolean,
)

@Composable
private fun GridContent(
    timetable: Timetable,
    view: ScheduleView,
    geometry: GridGeometry,
    onCourseClick: (Course) -> Unit,
) {
    val density = LocalDensity.current
    val count = geometry.rows
    val dayCount = geometry.days
    val rowPx = geometry.rowPx
    val colPx = geometry.colPx
    val timeColPx = geometry.timeColPx
    val heightPx = rowPx * count

    val heightDp = with(density) { heightPx.toDp() }
    val widthDp = with(density) { (timeColPx + colPx * dayCount).toDp() }

    // 当前节次：只影响左侧圆圈，单独取，避免时钟变化时重画整张网格
    val currentSlot = view.currentSlotIndex

    // —— 颜色一次性取好：drawBehind / Canvas 的 lambda 不是 @Composable
    val cDivider = AppColor.Divider
    val cDividerSoft = AppColor.DividerSoft
    val cPrimary = AppColor.Primary
    val cGrouped = AppColor.Grouped
    val cToday = AppColor.TodayColumn
    val numNormal = AppColor.TextSecondary
    val numNow = AppColor.Bg

    val textMeasurer = rememberTextMeasurer()
    // 纯字号（不带颜色），颜色在 measure 时逐行给
    val numberStyle = AppType.CourseMeta.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    val numbers = remember(count, currentSlot, numNormal, numNow) {
        List(count) { i ->
            textMeasurer.measure(
                AnnotatedString("${i + 1}"),
                numberStyle.copy(color = if (i == currentSlot) numNow else numNormal),
            )
        }
    }
    val circlePx = with(density) { 18.dp.toPx() }

    Box(Modifier.width(widthDp).height(heightDp)) {

        // —— 网格线
        Canvas(Modifier.fillMaxSize()) {
            for (i in 1 until count) {
                val major = i % 4 == 0
                drawLine(
                    color = if (major) cDivider else cDividerSoft,
                    start = Offset(timeColPx, i * rowPx),
                    end = Offset(size.width, i * rowPx),
                    strokeWidth = if (major) 1.2f else 1f,
                )
            }
            for (d in 1 until dayCount) {
                val x = timeColPx + colPx * d
                drawLine(cDividerSoft, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
            }
        }

        // —— 今天所在列
        if (view.weekdayToday in 0 until dayCount) {
            Box(
                Modifier
                    .offsetPx(timeColPx + colPx * view.weekdayToday)
                    .width(with(density) { colPx.toDp() })
                    .height(heightDp)
                    .background(cToday),
            )
        }

        // —— 节次列：圆圈与数字画在同一个 Canvas 里，y 全部由 i * rowPx 一次算出
        Canvas(Modifier.width(with(density) { timeColPx.toDp() }).height(heightDp)) {
            val cx = size.width / 2f
            val top = 2.dp.toPx()
            for (i in 0 until count) {
                val cy = i * rowPx + top + circlePx / 2f
                if (i == currentSlot) {
                    drawCircle(cPrimary, radius = circlePx / 2f, center = Offset(cx, cy))
                    // 正在上课：外面再加一圈淡淡的环，扫一眼就知道"现在在这节"
                    drawCircle(
                        color = cPrimary.copy(alpha = 0.22f),
                        radius = circlePx / 2f + 2.5.dp.toPx(),
                        center = Offset(cx, cy),
                        style = Stroke(width = 1.5.dp.toPx()),
                    )
                } else {
                    drawCircle(cGrouped, radius = circlePx / 2f, center = Offset(cx, cy))
                }
                val l = numbers[i]
                drawText(l, topLeft = Offset(cx - l.size.width / 2f, cy - l.size.height / 2f))
            }
        }

        // —— 课程卡片
        for (day in 0 until dayCount) {
            val colX = timeColPx + colPx * day
            view.cardsOn(day).forEach { card ->
                val a = (card.startSlot - 1).coerceIn(0, count - 1)
                val b = (card.endSlot - 1).coerceIn(a, count - 1)
                key(card.key) {
                    Box(
                        Modifier
                            .offsetPx(colX + 1f, a * rowPx + 1f)
                            .width(with(density) { (colPx - 2f).toDp() })
                            .height(with(density) { (rowPx * (b - a + 1) - 2f).toDp() }),
                    ) {
                        CourseBlockCard(card, onClick = { onCourseClick(card.first) })
                    }
                }
            }
        }
    }
}

/** 绝对定位（像素）。比 `absoluteOffset { IntOffset }` 更直白，也省一次 lambda 分配。 */
private fun Modifier.offsetPx(x: Float, y: Float = 0f): Modifier =
    this.absoluteOffset { IntOffset(x.roundToInt(), y.roundToInt()) }

/**
 * 星期表头（固定不滚动）。与网格共用 [GridMetrics]，列宽与偏移完全一致。
 */
@Composable
fun DayHeaderRow(
    todayWeekday: Int,
    dayCount: Int,
    perDayCount: List<Int>,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val dayCol = (maxWidth - GridMetrics.timeColWidth) / dayCount
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.width(GridMetrics.timeColWidth))
            for (day in 0 until dayCount) {
                val isToday = day == todayWeekday
                Column(
                    Modifier.width(dayCol).padding(vertical = 1.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(if (isToday) AppColor.Primary else Color.Transparent),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            CourseText.weekdayShort(day),
                            style = AppType.WeekdayHeader.copy(
                                color = if (isToday) AppColor.Bg else AppColor.TextSecondary,
                                fontWeight = if (isToday) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            maxLines = 1,
                        )
                    }
                    Spacer(Modifier.height(1.dp))
                    Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(2.dp)) {
                        val n = perDayCount.getOrElse(day) { 0 }
                        if (n == 0) {
                            Box(Modifier.size(3.dp).clip(CircleShape).background(AppColor.Divider))
                        } else {
                            repeat(n.coerceAtMost(4)) {
                                Box(
                                    Modifier
                                        .size(3.dp)
                                        .clip(CircleShape)
                                        .background(if (isToday) AppColor.Primary else AppColor.TextTertiary),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 单个课程块：浅底 + 左侧色条。
 *
 * 按下反馈走 `graphicsLayer`（只改绘制矩阵），所以卡片里的文字**不会被重新排版**，
 * 按下去不会有任何"跳字"；手指划走时立刻回弹。
 *
 * 无障碍：整块是一个"按钮"，读屏播报「课程名 · 周几第几节 · 周次 · 地点」。
 */
@Composable
fun CourseBlockCard(
    card: CourseCard,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val first = card.first
    val tone = courseToneOf.toneOf(first.name)
    var pressed by remember { mutableStateOf(false) }
    val scale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (pressed) 0.955f else 1f,
        animationSpec = dev.chronotable.ui.design.Motion.pressSpec,
        label = "card-press",
    )
    val shape = RoundedCornerShape(Radius.s)
    val stacked = card.entries.size > 1
    val barColor = tone.bar
    val description = buildString {
        append(first.name)
        append("，").append(CourseText.weekday(first.weekday))
        append(" ").append(first.slotLabel())
        append("，").append(first.weeksLabel())
        if (first.location.isNotBlank()) append("，").append(first.location)
        if (stacked) append("，同格另有 ").append(card.entries.size - 1).append(" 门")
    }

    Box(
        modifier
            .fillMaxSize()
            .semantics { contentDescription = description }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(0.5f, 0.5f)
            }
            .clip(shape)
            .background(tone.bg)
            .tapGesture(onPressChange = { pressed = it }, onClick = onClick),
    ) {
        // 左侧色条
        Canvas(Modifier.fillMaxSize()) {
            drawRect(color = barColor, topLeft = Offset.Zero, size = Size(3.dp.toPx(), size.height))
        }
        // 左内边距压到 3dp：日列只有 ~45dp，多给 2dp 就能让 "JAVA" 不折行
        Column(Modifier.fillMaxSize().padding(start = 3.dp, end = 1.dp, top = 2.dp, bottom = 2.dp)) {
            Text(
                first.name,
                style = AppType.CourseChip.copy(color = tone.text),
                maxLines = if (card.slotCount >= 3) 5 else 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (card.slotCount >= 3 && first.location.isNotBlank()) {
                Spacer(Modifier.height(1.dp))
                Text(
                    first.location,
                    style = AppType.CourseMeta.copy(color = tone.text.copy(alpha = 0.68f)),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (stacked) {
                Spacer(Modifier.height(2.dp))
                // 同格多课：显式标出 +N，点进去看全部，而不是被后一门盖住
                Text(
                    "另有 ${card.entries.size - 1} 门",
                    style = AppType.CourseMeta.copy(color = tone.text.copy(alpha = 0.85f), fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                )
            }
        }
    }
}