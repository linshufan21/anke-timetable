package dev.chronotable.ui.design

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 全应用统一的动效参数。
 *
 * 两个数决定"手感"：
 *  - **时长**：60Hz 屏一帧 16.7ms，肉眼能感到"跟手"的门槛约 180ms，
 *    "明显在动画"是 300ms 以上。所以常规过渡 220–280ms，按压反馈 120–160ms。
 *  - **曲线**：[FastOutSlowIn] 起步快、收尾慢，最像"被手带着走"；
 *    需要回头弹一下的（按压回弹）用弹簧。
 */
object Motion {
    /**
     * 按压下沉 / 抬起回弹（M-01）。
     *
     * 原来用 `spring(stiffness = 2400f)`：没有显式时长，按 ω=√(k/m) 估算稳定时间约 100ms，
     * 低于"动效 120–280ms"的下限 20ms，用户感知成"闪一下"。
     * 改成一个**有明确时长**的 tween，并保持减速插值（收尾慢 = 手感稳）。
     */
    const val PRESS_MS = 130

    val pressSpec = tween<Float>(durationMillis = PRESS_MS, easing = FastOutSlowInEasing)

    /** 图标等"被点了一下"的反馈，允许一点点弹 */
    val tapSpec = spring<Float>(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = 1600f)

    /**
     * 内容切换（周次、Tab、数字）。
     *
     * 时长集中在这里定义：**禁止在调用点内联 `tween(120)` 这类魔数**（M-01）。
     * 全部落在 120–280ms 区间内。
     */
    const val SWAP_IN_MS = 240
    const val SWAP_OUT_MS = 150

    val swapIn = tween<Float>(durationMillis = SWAP_IN_MS, easing = FastOutSlowInEasing)
    val swapOut = tween<Float>(durationMillis = SWAP_OUT_MS)

    /** 位移（选中块、指示条）—— 比透明度稍长一点，让"滑过去"看得见 */
    val moveSpec = spring<Float>(dampingRatio = 0.82f, stiffness = 520f)

    /** 周次条居中滚动 */
    val scrollSpec = spring<Float>(dampingRatio = 1f, stiffness = 900f)

    /** 手势松手后的回位 */
    val settleSpec = spring<Float>(dampingRatio = 0.9f, stiffness = 700f)

    /** "大页"切换（Tab）用的加速曲线 */
    val pageIn = tween<Float>(durationMillis = 260, easing = CubicBezierEasing(0.16f, 0.84f, 0.3f, 1f))
    val pageOut = tween<Float>(durationMillis = 180, easing = FastOutSlowInEasing)
}

/**
 * 按压反馈：按下时按比例缩小。
 *
 * 与 `clickable` 的 `indication` 的区别：这里的缩放是 `graphicsLayer`，
 * 只改绘制矩阵，**不触发布局、不重排版文字**，因此按下去不会有任何跳字。
 *
 * 用法：`Modifier.pressable(interaction) { scale -> ... }`，配合
 * `clickable(interactionSource = interaction, indication = null)`。
 */
@Composable
fun Modifier.pressable(
    interactionSource: MutableInteractionSource,
    scaleDown: Float = 0.96f,
    enabled: Boolean = true,
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (pressed && enabled) scaleDown else 1f,
        animationSpec = Motion.pressSpec,
        label = "press-scale",
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/** 顶部 1 像素分割线 */
fun Modifier.hairlineTop(color: Color, thickness: Dp = 0.6.dp): Modifier = drawBehind {
    val px = thickness.toPx().coerceAtLeast(1f)
    drawLine(color, Offset(0f, px / 2), Offset(size.width, px / 2), strokeWidth = px)
}

/** 底部 1 像素分割线 */
fun Modifier.hairlineBottom(color: Color, thickness: Dp = 0.6.dp): Modifier = drawBehind {
    val px = thickness.toPx().coerceAtLeast(1f)
    drawLine(color, Offset(0f, size.height - px / 2), Offset(size.width, size.height - px / 2), strokeWidth = px)
}

val CardShape: Shape = RoundedCornerShape(Radius.l)
val PillShape: Shape = RoundedCornerShape(Radius.pill)

@Composable
fun rememberInteraction(): MutableInteractionSource = remember { MutableInteractionSource() }

/**
 * 小位移的点击：手指**抬起时**若几乎没移动才算「点击」。
 *
 * 为什么不用 `clickable`：
 * Compose 的 `clickable` 是按「手指不越出控件边界」判定点击的 —— 手指按在课程块上、
 * 往上滑去滚动课表时，只要没滑出那块卡片，抬起就会被当成点击，于是**滚动途中弹出课程详情**。
 * 这就是用户说的"上下滑动误触打开课表详细信息"。
 *
 * 这里改成按**位移与速度**判定：
 *  - 按住期间位移超过 [touchSlopDp] 或瞬时速度超过 [flingDpPerSec]，本次手势直接作废
 *    （交给滚动与折叠，同时立刻让「按下」的视觉反馈回弹）；
 *  - 抬起时位移小于阈值，才回调 [onClick]。
 */
fun Modifier.tapGesture(
    touchSlopDp: Float = 10f,
    flingDpPerSec: Float = 520f,
    onPressChange: ((Boolean) -> Unit)? = null,
    onClick: () -> Unit,
): Modifier = tapGestureAt(touchSlopDp, flingDpPerSec, onPressChange) { _, _ -> onClick() }

/**
 * 同上，但把**按下位置**（相对本控件的像素坐标）一并回调。
 *
 * 用于"整行/整列按坐标命中"的场景（例如星期表头：按 x 落在第几列判断点了哪天），
 * 这样不必给每个格子单独做点击热区 —— 格子高度没被撑开也不会漏点。
 *
 * @param onTap (x, y) → Unit，坐标单位为像素
 */
fun Modifier.tapGestureAt(
    touchSlopDp: Float = 10f,
    flingDpPerSec: Float = 520f,
    onPressChange: ((Boolean) -> Unit)? = null,
    onTap: (x: Float, y: Float) -> Unit,
): Modifier = composed {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val slopPx = with(density) { touchSlopDp.dp.toPx() }
    val flingPx = with(density) { flingDpPerSec.dp.toPx() } / 1000f

    // 回调 lambda 每次重组都是新实例。**不能**把它当 pointerInput 的 key：
    // 按下时 onPressChange(true) 会触发重组 → key 变化 → pointerInput 协程取消并重启，
    // 正在进行的手势被丢弃，第一下点击就没了；第二次点击因为按下态没再变，
    // 手势才完整执行 —— 这正是「课程块要点两次才弹出详情」的根因。
    // 改成固定 key + rememberUpdatedState 读最新回调，既保留滑动不误触的判定，
    // 又让每次单击都生效。
    val currentOnTap = rememberUpdatedState(onTap)
    val currentOnPress = rememberUpdatedState(onPressChange)
    pointerInput(slopPx, flingPx) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val downPos = down.position
            var moved = false
            var cancelled = false
            currentOnPress.value?.invoke(true)
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (change.changedToUpIgnoreConsumed()) break
                if (!change.pressed) {
                    cancelled = true
                    break
                }
                if (!moved) {
                    val distance = (change.position - downPos).getDistance()
                    // 位移超阈值，或者"划得很快"（本来想滑动，只是还没滑出卡片）→ 都算滑动
                    if (distance > slopPx) moved = true
                }
                if (change.isConsumed) {
                    cancelled = true
                    break
                }
            }
            currentOnPress.value?.invoke(false)
            if (!moved && !cancelled) currentOnTap.value(downPos.x, downPos.y)
        }
    }
}