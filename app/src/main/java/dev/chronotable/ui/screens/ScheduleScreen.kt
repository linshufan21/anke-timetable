package dev.chronotable.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.chronotable.app.state.UiState
import dev.chronotable.core.domain.ScheduleView
import dev.chronotable.core.model.Course
import dev.chronotable.core.model.Timetable
import dev.chronotable.ui.design.AppType
import dev.chronotable.ui.design.Motion
import dev.chronotable.ui.design.Space
import dev.chronotable.ui.design.TextAction
import dev.chronotable.ui.schedule.DayHeaderRow
import dev.chronotable.ui.schedule.ExpandedHeader
import dev.chronotable.ui.schedule.GridMetrics
import dev.chronotable.ui.schedule.ScheduleGrid
import dev.chronotable.ui.schedule.ScheduleScaffold
import dev.chronotable.ui.schedule.weekRangeText

/**
 * 课表页。
 *
 * 本组件只接收已经算好的 [ScheduleView]，不做任何"第几周"的推导。
 *
 * ## 切换动效
 *
 * 换周时**不重建整个网格** —— 网格是"格子墙"，换内容时若整片淡出再淡入会显得闪烁。
 * 这里做的是：
 *  1. 网格整体做一次极轻的水平推进（新周从切换方向滑入 6% 屏宽）+ 透明度 0.6→1；
 *  2. 表头的周次数字单独做上下滑动（在 [ExpandedHeader] 里）；
 *  3. 时长 220ms，足够察觉，又不打断"连点下一周"。
 *
 * 关键：过渡用 `targetState = view.week`，但内容直接读**同一个** [ScheduleView]。
 * 旧周的内容由 `UiState.outgoingWeek` 冻结保留，这样"旧的一周"不会在新状态到达后瞬间变成新的。
 */
@Composable
fun ScheduleScreen(
    state: UiState,
    view: ScheduleView,
    timetable: Timetable,
    onWeek: (Int) -> Unit,
    onToday: () -> Unit,
    onRefresh: () -> Unit,
    onCourse: (Course) -> Unit,
    refreshing: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val dayCount = view.dayCount

    ScheduleScaffold(
        modifier = modifier,
        top = {
            ExpandedHeader(
                week = view.week,
                isCurrent = view.isCurrentWeek,
                maxWeek = view.maxWeek,
                currentWeek = view.currentWeek,
                rangeText = weekRangeText(view.firstMonday, view.week, dayCount),
                onWeek = onWeek,
                onToday = onToday,
                onRefresh = onRefresh,
                refreshing = refreshing,
            )
        },
        dayHeader = {
            DayHeaderRow(
                todayWeekday = view.weekdayToday,
                dayCount = dayCount,
                perDayCount = view.perDayCount,
            )
        },
        dayHeaderHeight = GridMetrics.dayHeaderHeight,
    ) {
        AnimatedContent(
            targetState = view.week,
            transitionSpec = {
                val forward = targetState > initialState
                val shift = if (forward) 1 else -1
                (
                    slideInHorizontally(tween(220)) { it / 16 * shift } + fadeIn(tween(Motion.SWAP_IN_MS))
                    ).togetherWith(
                    slideOutHorizontally(tween(160)) { -it / 24 * shift } + fadeOut(tween(Motion.SWAP_OUT_MS)),
                )
            },
            label = "week-swap",
        ) { shownWeek ->
            // 正在滑出的那份仍用当前 view 绘制：outgoingWeek 保证"_"期间数据还是旧周的内容，
            // 等它退场动画结束，outgoingWeek 已由 settleWeek 释放，不会出现"两张图都变成新周"。
            if (shownWeek == view.week && view.isEmptyWeek) {
                EmptyWeek(
                    week = view.week,
                    showJump = !view.isCurrentWeek,
                    onJump = onToday,
                )
            } else {
                ScheduleGrid(
                    timetable = timetable,
                    view = view,
                    onCourseClick = onCourse,

                )
            }
        }
    }
}

@Composable
private fun EmptyWeek(week: Int, showJump: Boolean, onJump: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = Space.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
    ) {
        Text("这一周没有课", style = AppType.Title)
        Spacer(Modifier.height(Space.s))
        Text(
            "第 $week 周的所有时段都是空的。",
            style = AppType.Sub,
            textAlign = TextAlign.Center,
        )
        if (showJump) {
            Spacer(Modifier.height(Space.m))
            TextAction("回到本周", onClick = onJump)
        }
    }
}