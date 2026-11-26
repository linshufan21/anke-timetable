package dev.chronotable.ui.design

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp


// ---------------------------------------------------------------- 按钮

/**
 * 主按钮：大圆角实心块。
 * 按下时轻微缩小并加深，释放后弹回 —— 全应用唯一的按钮手感。
 */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = AppColor.Primary,
    contentColor: Color = Color.White,
    loading: Boolean = false,
) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed && enabled) 0.975f else 1f,
        Motion.pressSpec,
        label = "btn",
    )
    val bg by animateColorAsState(
        when {
            !enabled -> color.copy(alpha = 0.35f)
            pressed -> mix(color, Color.Black, 0.12f)
            else -> color
        },
        tween(110),
        label = "btn-bg",
    )
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(Radius.l))
            .background(bg)
            .clickable(interactionSource = src, indication = null, enabled = enabled && !loading, onClick = onClick)
            .padding(horizontal = Space.xl, vertical = Space.m),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            if (loading) {
                Spinner(size = 16.dp, color = contentColor)
                Spacer(Modifier.width(Space.s))
            }
            Text(text, style = AppType.Button.copy(color = contentColor), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** 行内文字按钮（「回到本周」「重试」这种） */
@Composable
fun TextAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = AppColor.Primary,
    enabled: Boolean = true,
) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val alpha by animateFloatAsState(if (pressed) 0.45f else 1f, Motion.pressSpec, label = "action")
    Text(
        text,
        style = AppType.BodyStrong.copy(
            color = if (enabled) color.copy(alpha = alpha) else AppColor.TextTertiary,
        ),
        // 触控热区 >= 48dp（H-07）：
        // 原来只有 21+8=29dp，而"回到本周""重试""稍后再说"都是主路径操作，很容易点空。
        // minimumInteractiveComponentSize 只扩热区、不改视觉位置，不会让排版跳动。
        modifier = modifier
            .minimumInteractiveComponentSize()
            .graphicsLayer { scaleX = 1f - (1f - alpha) * 0.03f; scaleY = 1f - (1f - alpha) * 0.03f }
            .clip(RoundedCornerShape(Radius.s))
            .semantics { role = Role.Button }
            .clickable(interactionSource = src, indication = null, enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        maxLines = 1,
    )
}

// ---------------------------------------------------------------- 容器

/** 白底卡片。分组列表靠这个 + 分割线拼出来。 */
@Composable
fun Card(
    modifier: Modifier = Modifier,
    shape: Shape = CardShape,
    color: Color = AppColor.Surface,
    padding: Dp = Space.cardPadding,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val base = modifier.clip(shape).background(color)
    val clickable = if (onClick != null) {
        val src = remember { MutableInteractionSource() }
        base.clickable(interactionSource = src, indication = null, onClick = onClick)
    } else base
    Box(clickable.padding(padding)) { content() }
}

/** 分组容器：圆角卡片，用于设置页 */
@Composable
fun GroupedCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(
        modifier
            .fillMaxWidth()
            .shadow(Elevation.card, CardShape, clip = false)
            .clip(CardShape)
            .background(AppColor.Surface),
    ) { content() }
}

// ---------------------------------------------------------------- 反馈

/** 圆形加载指示器（自绘，避免 M3 默认的紫色） */
@Composable
fun Spinner(
    size: Dp = 20.dp,
    color: Color = AppColor.Primary,
    stroke: Dp = 2.dp,
) {
    androidx.compose.material3.CircularProgressIndicator(
        modifier = Modifier.size(size),
        color = color,
        strokeWidth = stroke,
        trackColor = Color.Transparent,
        strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
    )
}

/**
 * 轻提示：底部浮起的胶囊。
 *
 * 进出用「淡入 + 轻微上浮/下沉 + 极小缩放」，比 expand/shrink 便宜：
 * 后者每帧都要重新测量高度，这里是纯绘制层动画。
 */
@Composable
fun Toast(
    message: String?,
    modifier: Modifier = Modifier,
    onGone: () -> Unit = {},
) {
    AnimatedVisibility(
        visible = message != null,
        enter = fadeIn(tween(140)) +
            slideInVertically(tween(220)) { it / 2 } +
            scaleIn(tween(220), initialScale = 0.94f),
        exit = fadeOut(tween(160)) + slideOutVertically(tween(160)) { it / 3 },
        modifier = modifier,
    ) {
        Box(
            Modifier
                .padding(horizontal = Space.l)
                .shadow(Elevation.float, RoundedCornerShape(Radius.pill), clip = false)
                .clip(RoundedCornerShape(Radius.pill))
                .background(AppColor.ToastBg)
                .padding(horizontal = Space.l, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(message.orEmpty(), style = AppType.Body.copy(color = Color.White), maxLines = 2)
        }
    }
    androidx.compose.runtime.LaunchedEffect(message) {
        if (message != null) {
            kotlinx.coroutines.delay(2200)
            onGone()
        }
    }
}

/** 一个圆点，用于「当前周」等状态标记 */
@Composable
fun Dot(color: Color, size: Dp = 6.dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(CircleShape).background(color))
}

/**
 * 手绘箭头（chevron）。用 Canvas 而不是 "‹›" 字符：
 * 字符的基线、字宽随系统字体变化，在两台手机上位置会差 1–2dp，视觉上"不齐"。
 */
@Composable
fun Chevron(
    color: Color,
    modifier: Modifier = Modifier,
    pointsRight: Boolean = true,
    size: Dp = 16.dp,
    stroke: Dp = 2.dp,
) {
    Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val strokePx = stroke.toPx()
        val cx = w / 2f
        val tipX = if (pointsRight) cx + w * 0.16f else cx - w * 0.16f
        val backX = if (pointsRight) cx - w * 0.16f else cx + w * 0.16f
        val top = h * 0.2f
        val bottom = h * 0.8f
        val path = androidx.compose.ui.graphics.Path().apply {
            moveTo(backX, top)
            lineTo(tipX, h / 2f)
            lineTo(backX, bottom)
        }
        drawPath(
            path = path,
            color = color,
            style = androidx.compose.ui.graphics.drawscope.Stroke(
                width = strokePx,
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
                join = androidx.compose.ui.graphics.StrokeJoin.Round,
            ),
        )
    }
}

/** 细分割线（与 GroupedCard 内部间距对齐） */
@Composable
fun RowDivider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(start = Space.cardPadding).height(0.6.dp).background(AppColor.DividerSoft))
}

/** 颜色线性插值（Compose 的 lerp 在部分版本里对 Color 支持有限，这里自己算，语义明确） */
fun mix(a: Color, b: Color, t: Float): Color {
    val f = t.coerceIn(0f, 1f)
    return Color(
        red = a.red + (b.red - a.red) * f,
        green = a.green + (b.green - a.green) * f,
        blue = a.blue + (b.blue - a.blue) * f,
        alpha = a.alpha + (b.alpha - a.alpha) * f,
    )
}
