package dev.chronotable.ui.schedule

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chronotable.ui.design.AppColor

/**
 * 课表页的固定骨架。
 *
 * ```
 * ┌───────────────────────────────┐
 * │  TopBar     第 N 周 / 日期 / 操作 │  ← 固定
 * ├───────────────────────────────┤
 * │  WeekStrip  10 11 12 [13] 14…  │  ← 固定
 * ├───────────────────────────────┤
 * │  DayHeader  一 二 三 四 五 六 日 │  ← 固定，永不滚动
 * ├───────────────────────────────┤
 * │  Grid       课程块（可拖动换周）   │  ← 唯一可交互区域
 * ├───────────────────────────────┤
 * │  BottomBar  课表 / 设置          │  ← 常驻，独立占位
 * └───────────────────────────────┘
 * ```
 *
 * 这个骨架只负责"谁固定、谁在裁剪里"，具体内容由外部传入。
 */
@Composable
fun ScheduleScaffold(
    top: @Composable () -> Unit,
    dayHeader: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dayHeaderHeight: Dp = GridMetrics.dayHeaderHeight,
    body: @Composable () -> Unit,
) {
    Column(modifier.fillMaxSize().background(AppColor.Bg)) {
        Box(Modifier.fillMaxWidth()) { top() }

        // 星期表头：固定。用 graphicsLayer { clip = true } 做真实像素裁剪，
        // clipToBounds() 对"画到父容器外"的滚动内容无效，课程块会画到表头上。
        Box(
            Modifier
                .fillMaxWidth()
                .height(dayHeaderHeight)
                .hardClip()
                .background(AppColor.Bg),
        ) {
            dayHeader()
        }

        // 课程区：占满剩余高度，同样做硬裁剪
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .hardClip()
                .background(AppColor.Bg),
        ) {
            body()
        }
    }
}

internal fun Modifier.hardClip(): Modifier = this.then(Modifier.graphicsLayer { clip = true })

/** 统一的行高与时间列宽度，保证表头、时间列、课程块三者严格对齐 */
object GridMetrics {
    /** 节次列宽度：放一个带圈序号 */
    val timeColWidth: Dp = 22.dp

    /** 星期表头高度（星期 + 课数圆点两行） */
    val dayHeaderHeight: Dp = 30.dp

    /** 每节最小高度：低于它就改为滚动，不再硬压 */
    val rowHeight: Dp = 34.dp
}