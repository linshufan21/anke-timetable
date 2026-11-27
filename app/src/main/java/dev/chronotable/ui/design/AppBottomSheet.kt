package dev.chronotable.ui.design

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * 全应用统一的「从底部滑入的档案卡」容器，课程详情与考试详情共用。
 *
 * ## 并发响应模型（1.2.6，对标 [dev.chronotable.ui.shell.BottomBar]）
 *
 * 底部导航之所以「点完不用等动画」是因为：点击立即更新状态、胶囊用
 * `animateDpAsState` 自动追赶新状态、且没有任何 `isAnimating` 锁或全屏拦截层。
 * 旧版卡片恰好相反，是串行模型：
 *  - `dismiss()` 起协程播 180ms 退出动画，**动画结束才回调 `onDismiss()`** → 状态更新被延后；
 *  - `dismissing` 布尔锁让动画期间的后续操作全部失效；
 *  - 全屏遮罩的 `clickable` 覆盖在页面和底部导航之上，吞掉一切触摸。
 *
 * 现在改成受控可见性：
 *  1. `visible` 一变，[LaunchedEffect] 立刻取消上一轮动画并从**当前位移**重定向到新目标
 *     （退出滑到一半又点开，会直接滑回来，不排队、不重播）；
 *  2. 关闭时 `onDismiss()` **立即**回调，外部状态当场清空；
 *     离场动画由本组件用 `present` 再保留 180ms 独立播完；
 *  3. **进场第一帧起遮罩就接管「点空白取消」**（1.2.7）：卡片还在往上弹时点空白
 *     也能立刻返回主界面，不用等弹簧动画跑完；进场中的向下拖动同样可用。
 *     1.2.6 曾用 `settled` 把遮罩推迟到停稳后才挂 `clickable`，导致进场期间点空白无反应；
 *     按用户要求只保留「瞬间取消」，**不提供**进场期间点下层课程块连续切换卡片的能力；
 *  4. **退出中不挂任何手势**：`visible=false` 时遮罩不 `clickable`、面板不 `draggable`，
 *     Compose 命中测试直接穿透到下层，取消后立刻能进行下一步操作；
 *  5. 无布尔锁：快速连点即时生效，动画由 `visible` 驱动并可从当前位移重定向。
 *
 * 动画规格与 1.2.3 完全一致：进场弹簧上滑、遮罩 alpha 跟随位移连续变化、
 * 退出 180ms 下滑、拖动跟手，保证风格不因并发改造而变。
 */
@Composable
fun AppBottomSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.(dismiss: () -> Unit) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val screenPx = with(density) { LocalConfiguration.current.screenHeightDp.dp.toPx() }
    val offset = remember { Animatable(screenPx) }

    /** 离场动画是否已播完；false = 逻辑上已关闭但还需留在组合里播完下滑 */
    var exitingDone by remember { mutableStateOf(true) }
    /** 是否仍需要绘制：逻辑可见 OR 离场动画未播完 */
    val present = visible || !exitingDone

    // key 只有 visible：状态一变就取消旧动画、从当前值重定向，和 animateDpAsState 同一语义。
    // 进场途中点空白 → visible 立刻变 false → 本协程被取消、从当前位移直接滑回，不排队。
    LaunchedEffect(visible) {
        if (visible) {
            exitingDone = false
            offset.animateTo(0f, spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow))
        } else {
            offset.animateTo(screenPx, tween(180, easing = FastOutSlowInEasing))
            exitingDone = true
        }
    }

    /** 状态即时：不等动画。父级把 visible 置 false 后，本组件自己播完离场。 */
    val dismissAction: () -> Unit = { onDismiss() }
    BackHandler(enabled = present, onBack = dismissAction)

    val closeThresholdPx = with(density) { 140.dp.toPx() }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val dragScope = rememberCoroutineScope()
    val scrimInteraction = remember { MutableInteractionSource() }
    val dragState = rememberDraggableState { delta ->
        val next = dragOffset + delta
        // 上滑阻尼到 15%，避免把面板拽出屏幕顶部
        dragOffset = if (next < 0f) next * 0.15f else next
        dragScope.launch { offset.snapTo(dragOffset) }
    }

    // 不在场时不绘制，也不占用命中测试 —— 触摸直接落到下层页面
    if (!present) return

    /**
     * 遮罩从进场第一帧起就接管「点空白取消」：卡片还在上滑时点空白也立刻返回主界面，
     * 不等弹簧动画结束。退出期间 visible=false → 遮罩与面板都不挂手势，输入穿透到下层。
     */
    val interactive = visible

    Box(Modifier.fillMaxSize()) {
        // 遮罩：alpha 跟着面板位移走，进场平滑渐显，避免固定遮罩的闪烁感
        val scrim = (1f - (offset.value / 900f)).coerceIn(0f, 1f)
        Box(
            Modifier
                .fillMaxSize()
                .background(AppColor.Text.copy(alpha = 0.26f * scrim))
                .then(
                    if (interactive) Modifier.clickable(
                        interactionSource = scrimInteraction,
                        indication = null,
                        onClick = dismissAction,
                    ) else Modifier,
                ),
        )

        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .graphicsLayer { translationY = offset.value }
                .clip(RoundedCornerShape(topStart = Radius.sheet, topEnd = Radius.sheet))
                .background(AppColor.Bg)
                .then(
                    if (visible) Modifier.draggable(
                        orientation = Orientation.Vertical,
                        state = dragState,
                        onDragStopped = { velocity ->
                            val shouldClose = offset.value > closeThresholdPx || velocity > 900f
                            if (shouldClose) dismissAction()
                            else scope.launch {
                                dragOffset = 0f
                                offset.animateTo(0f, spring(dampingRatio = 0.85f, stiffness = 700f))
                            }
                        },
                    ) else Modifier,
                )
                .windowInsetsPadding(WindowInsets.navigationBars),
        ) {
            SheetHandle()
            Spacer(Modifier.height(Space.s))
            content(dismissAction)
        }
    }
}

/** 卡片顶部的小横条（课程 / 考试详情共用） */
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
