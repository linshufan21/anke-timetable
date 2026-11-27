package dev.chronotable.ui.schedule

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.chronotable.core.WeekMath
import dev.chronotable.ui.design.AppColor
import dev.chronotable.ui.design.AppType
import dev.chronotable.ui.design.Dot
import dev.chronotable.ui.design.Radius
import dev.chronotable.ui.design.Space
import dev.chronotable.ui.design.TextAction

/**
 * 周切换 —— 只有一件事：换周。
 *
 * ```
 *        ‹     ██ 第 13 周 ██     ›
 *              11月23日 – 11月29日
 * ```
 *
 * 点 `‹` 上一周，点 `›` 下一周，点中间回到本周。
 * 不滑动、不高亮整排、不居中、不做动画状态机 —— 没有这些东西就不会有那些 bug。
 */
@Composable
fun WeekSwitcher(
    week: Int,
    maxWeek: Int,
    currentWeek: Int?,
    rangeText: String,
    onWeek: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val canPrev = week > 1
    val canNext = week < maxWeek
    val isCurrent = currentWeek != null && week == currentWeek

    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = Space.pagePadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        StepButton(text = "‹", enabled = canPrev) { onWeek(week - 1) }

        // 中间这块**不可点**：切周只能走 ‹ ›，"回到本周"只能走右上角那一个按钮。
        // 多个入口指向同一件事，就是状态互相打架的开始。
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "第 $week 周",
                    style = AppType.Title,
                    maxLines = 1,
                )
                if (isCurrent) {
                    Spacer(Modifier.width(6.dp))
                    Dot(AppColor.Primary, 5.dp)
                }
            }
            if (rangeText.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    rangeText,
                    style = AppType.Caption,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }

        StepButton(text = "›", enabled = canNext) { onWeek(week + 1) }
    }
}

@Composable
private fun StepButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            // 44dp 视觉尺寸 + 48dp 热区（H-07）
            .size(width = 44.dp, height = 44.dp)
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(Radius.m))
            .background(if (enabled) AppColor.Grouped else AppColor.Grouped.copy(alpha = 0.4f))
            .semantics {
                role = Role.Button
                contentDescription = if (text == "‹") "上一周" else "下一周"
            }
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = AppType.Title.copy(
                color = if (enabled) AppColor.Text else AppColor.TextTertiary,
            ),
        )
    }
}

// ———————————————————————————————————————————————— 顶部

/** 日期区间文本：11月23日 – 11月29日 */
fun weekRangeText(firstMonday: java.time.LocalDate?, week: Int, weekdays: Int = 7): String {
    firstMonday ?: return ""
    val start = WeekMath.dateOf(firstMonday, week, 0) ?: return ""
    val end = start.plusDays((weekdays - 1).toLong())
    fun fmt(d: java.time.LocalDate) = "${d.monthValue}月${d.dayOfMonth}日"
    return "${fmt(start)} – ${fmt(end)}"
}

/** 课表页顶部：学期行 + 刷新 + 周切换 */
@Composable
fun ExpandedHeader(
    week: Int,
    isCurrent: Boolean,
    maxWeek: Int,
    currentWeek: Int?,
    rangeText: String,
    onWeek: (Int) -> Unit,
    onToday: () -> Unit,
    onRefresh: () -> Unit,
    refreshing: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = Space.pagePadding, end = Space.pagePadding, top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "课表",
                // 与考试页「考试」、设置页「设置」统一用页面大标题（28sp）
                style = AppType.Large,
                modifier = Modifier.weight(1f),
            )
            // 「回到本周」常驻：它做的是"取消手动选周、恢复跟随时间线"，
            // 只要处于手动选周状态就该能一键回来。
            if (!isCurrent) TextAction("回到本周", onClick = onToday)
            RefreshAction(refreshing = refreshing, onClick = onRefresh)
        }

        Spacer(Modifier.height(10.dp))

        WeekSwitcher(
            week = week,
            maxWeek = maxWeek,
            currentWeek = currentWeek,
            rangeText = rangeText,
            onWeek = onWeek,
        )

        Spacer(Modifier.height(10.dp))
    }
}

/** 「刷新」 */
@Composable
private fun RefreshAction(refreshing: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            // 触控热区 >= 48dp（H-07）：「刷新」是课表页的主要操作之一
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(Radius.s))
            .semantics { role = Role.Button }
            .clickable(enabled = !refreshing, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (refreshing) {
            androidx.compose.material3.CircularProgressIndicator(
                modifier = Modifier.size(13.dp),
                color = AppColor.Primary,
                strokeWidth = 1.6.dp,
            )
            Spacer(Modifier.width(5.dp))
        }
        Text(
            if (refreshing) "刷新中" else "刷新",
            style = AppType.BodyStrong.copy(color = AppColor.Primary),
            maxLines = 1,
        )
    }
}