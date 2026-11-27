package dev.chronotable.ui.shell

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.chronotable.app.state.Tab
import dev.chronotable.ui.design.AppColor
import dev.chronotable.ui.design.AppType
import dev.chronotable.ui.design.Motion
import dev.chronotable.ui.design.Radius
import dev.chronotable.ui.design.Space

/**
 * 底部标签栏。白底 + 顶部一条极细分割线，选中项为主色。
 *
 * 选中态是一块**滑动的胶囊**（而不是两个各自变色的图标）：
 * 手指从「课表」划到「设置」时，胶囊跟着滑过去，方向感比"颜色切换"清楚得多。
 */
@Composable
fun BottomBar(
    tab: Tab,
    onTab: (Tab) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 画布回调里不能调 @Composable，颜色必须先在这里取好
    val divider = AppColor.Divider
    Column(
        modifier
            .fillMaxWidth()
            .drawBehind {
                // 顶部投影：由深到浅的几层，营造"浮起"的层级感
                val layers = 6
                for (i in 0 until layers) {
                    val alpha = 0.045f * (1f - i.toFloat() / layers)
                    drawLine(
                        color = Color.Black.copy(alpha = alpha),
                        start = Offset(0f, -i.toFloat() - 0.5f),
                        end = Offset(size.width, -i.toFloat() - 0.5f),
                        strokeWidth = 1f,
                    )
                }
                drawLine(divider, Offset(0f, 0f), Offset(size.width, 0f), strokeWidth = 1f)
            }
            .background(AppColor.Bg)
            .padding(top = Space.s, bottom = Space.xs),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // 三等分：课表 / 考试 / 设置。tab.ordinal 决定胶囊停在第几格。
            val itemWidth = maxWidth / 3
            val index = tab.ordinal.toFloat()
            // 胶囊比整格窄：留出的空隙让"选中"看起来是一块浮起来的标签，而不是整格底色
            val pillWidth = itemWidth - 24.dp
            val pillHeight = 44.dp
            val pillX by animateDpAsState(
                targetValue = itemWidth * index + 12.dp,
                animationSpec = androidx.compose.animation.core.spring(
                    dampingRatio = 0.8f,
                    stiffness = 520f,
                ),
                label = "tab-pill",
            )
            Box(
                Modifier
                    .offset(x = pillX)
                    .size(pillWidth, pillHeight)
                    .clip(RoundedCornerShape(Radius.m))
                    .background(AppColor.PrimarySoft),
            )
            Row(Modifier.fillMaxWidth()) {
                TabItem("课表", tab == Tab.Schedule, Modifier.weight(1f)) { onTab(Tab.Schedule) }
                TabItem("考试", tab == Tab.Exam, Modifier.weight(1f)) { onTab(Tab.Exam) }
                TabItem("设置", tab == Tab.Settings, Modifier.weight(1f)) { onTab(Tab.Settings) }
            }
        }
    }
}

@Composable
private fun TabItem(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) 0.9f else 1f,
        Motion.tapSpec,
        label = "tab",
    )
    val color by animateColorAsState(
        if (selected) AppColor.Primary else AppColor.TextSecondary,
        androidx.compose.animation.core.tween(160),
        label = "tab-color",
    )
    Column(
        modifier
            // 无障碍（H-08）：Canvas 图标读屏看不到，用整格的语义描述代替
            .semantics {
                role = Role.Tab
                this.selected = selected
                contentDescription = label
            }
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(Radius.m))
            .clickable(interactionSource = src, indication = null, onClick = onClick)
            .padding(vertical = Space.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.graphicsLayer { scaleX = scale; scaleY = scale }) {
            TabGlyph(label, color)
        }
        Spacer(Modifier.height(Space.xs))
        Text(
            label,
            style = AppType.Badge.copy(
                color = color,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            ),
        )
    }
}

/** 用 Canvas 画的极简图标：格子 / 圆点。不引入图片资源，也不引第三方图标库。 */
@Composable
private fun TabGlyph(label: String, color: Color) {
    Canvas(Modifier.size(22.dp)) {
        val w = size.width
        val h = size.height
        val stroke = 1.6.dp.toPx()
        when (label) {
            "课表" -> {
                val gap = w * 0.16f
                val cw = (w - gap) / 2
                listOf(0f to 0f, cw + gap to 0f, 0f to cw + gap, cw + gap to cw + gap).forEach { (x, y) ->
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(x, y),
                        size = Size(cw, cw),
                        cornerRadius = CornerRadius(cw * 0.28f),
                        style = Stroke(stroke),
                    )
                }
            }
            "考试" -> {
                // 日历/试卷：外框 + 顶部横线 + 一条对勾
                val r = CornerRadius(w * 0.14f)
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * 0.12f, h * 0.16f),
                    size = Size(w * 0.76f, h * 0.7f),
                    cornerRadius = r,
                    style = Stroke(stroke),
                )
                drawLine(
                    color = color,
                    start = Offset(w * 0.12f, h * 0.36f),
                    end = Offset(w * 0.88f, h * 0.36f),
                    strokeWidth = stroke,
                )
                drawLine(color, Offset(w * 0.34f, h * 0.64f), Offset(w * 0.46f, h * 0.76f), stroke)
                drawLine(color, Offset(w * 0.46f, h * 0.76f), Offset(w * 0.7f, h * 0.5f), stroke)
            }
            else -> {
                val r = w * 0.34f
                drawCircle(color, radius = r, center = Offset(w / 2, h / 2), style = Stroke(stroke))
                drawCircle(color, radius = w * 0.11f, center = Offset(w / 2, h / 2))
            }
        }
    }
}