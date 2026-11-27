package dev.chronotable.ui.screens

import androidx.compose.ui.text.font.FontWeight
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.chronotable.app.state.UiState
import dev.chronotable.core.model.Timetable
import dev.chronotable.ui.design.AppColor
import dev.chronotable.ui.design.AppType
import dev.chronotable.ui.design.GroupedCard
import dev.chronotable.ui.design.PrimaryButton
import dev.chronotable.ui.design.Radius
import dev.chronotable.ui.design.Space
import dev.chronotable.ui.design.TextAction
import dev.chronotable.ui.design.hairlineBottom
import java.time.LocalDate

/**
 * 设置页。分组列表 + 右对齐的数值/开关，完全按 iOS/Telegram 的信息层级来排。
 */
@Composable
fun SettingsScreen(
    state: UiState,
    timetable: Timetable?,
    onLogin: () -> Unit,
    onSetFirstMonday: (LocalDate) -> Unit,
    onToggleWeekend: (Boolean) -> Unit,
    onCampus: (dev.chronotable.core.model.Campus) -> Unit,
    onFollowToday: (Boolean) -> Unit,
    rememberCredentials: Boolean,
    onToggleRememberCredentials: (Boolean) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 开学日期只读一次：scheduleView 是缓存的，但没必要为两个字段触发两次访问
    val firstMonday = state.scheduleView.firstMonday
    var confirmClear by remember { mutableStateOf(false) }
    var pickDate by remember { mutableStateOf(false) }

    Column(
        modifier
            .fillMaxSize()
            .background(AppColor.Bg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Space.pagePadding),
    ) {
        Spacer(Modifier.height(Space.s))
        Text("设置", style = AppType.Large)
        Spacer(Modifier.height(Space.xl))

        SectionTitle("账号")
        GroupedCard {
            RowItem(
                title = "重新登录 / 更新课表",
                onClick = onLogin,
                showDivider = true,
                value = null,
            )
            SwitchItem(
                title = "记住账号密码",
                checked = rememberCredentials,
                onChecked = onToggleRememberCredentials,
                showDivider = false,
            )
        }

        Spacer(Modifier.height(Space.xl))
        SectionTitle("学期")
        GroupedCard {
            // 校区决定每节课的作息：滁州校区整体比龙湖/凤阳晚 20 分钟
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Space.cardPadding, vertical = Space.m),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("校区", style = AppType.Body)
            }
            // 校区切换：与底部导航栏同一套「滑动胶囊」——选中态是一块会滑过去的胶囊，
            // 而不是两个各自渐变底色；动画参数（spring 0.8f / 520f）与 BottomBar 完全一致。
            Box(Modifier.fillMaxWidth().padding(horizontal = Space.cardPadding)) {
                BoxWithConstraints(
                    Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .clip(RoundedCornerShape(Radius.m))
                        .background(AppColor.Grouped),
                ) {
                    val campuses = dev.chronotable.core.model.Campus.entries
                    val current = dev.chronotable.core.model.Campus.of(state.settings.campus)
                    val selectedIndex = campuses.indexOf(current).coerceAtLeast(0)
                    val itemWidth = maxWidth / 2
                    val pillX by animateDpAsState(
                        targetValue = 4.dp + itemWidth * selectedIndex.toFloat(),
                        animationSpec = spring(dampingRatio = 0.8f, stiffness = 520f),
                        label = "campus-pill",
                    )
                    Box(
                        Modifier
                            .offset(x = pillX, y = 4.dp)
                            .size(itemWidth - 8.dp, 36.dp)
                            .clip(RoundedCornerShape(Radius.s))
                            .background(AppColor.Surface),
                    )
                    Row(Modifier.fillMaxSize()) {
                        campuses.forEach { campus ->
                            val active = campus == current
                            val color by animateColorAsState(
                                if (active) AppColor.Text else AppColor.TextSecondary,
                                tween(160),
                                label = "campus-label",
                            )
                            Box(
                                Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(Radius.s))
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = { onCampus(campus) },
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    campus.shortLabel,
                                    style = AppType.Body.copy(
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        color = color,
                                    ),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(Space.m))
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(start = Space.cardPadding)
                    .height(0.6.dp)
                    .background(AppColor.DividerSoft),
            )
            RowItem(
                title = "开学第一周",
                onClick = { pickDate = !pickDate },
                value = firstMonday?.toString() ?: "未设置",
            )
            RowItem(
                title = "学期",
                value = timetable?.semester?.name?.ifBlank { "未知" } ?: "—",
                onClick = null,
                showDivider = false,
            )
        }
        if (pickDate) {
            Spacer(Modifier.height(Space.s))
            DatePickerInline(
                initial = firstMonday ?: defaultMonday(state.clock.today),
                onPick = {
                    onSetFirstMonday(it)
                    pickDate = false
                },
            )
        }

        Spacer(Modifier.height(Space.xl))
        SectionTitle("显示")
        GroupedCard {
            SwitchItem(
                title = "显示周末",
                checked = state.settings.showWeekend,
                onChecked = onToggleWeekend,
            )
            SwitchItem(
                title = "自动定位本周",
                checked = state.settings.followToday,
                onChecked = onFollowToday,
                showDivider = false,
            )
        }

        Spacer(Modifier.height(Space.xl))
        SectionTitle("关于")
        GroupedCard {
            RowItem(title = "课表来源", value = "安徽科技学院 教务系统", onClick = null)
            RowItem(title = "数据存储", value = "仅本机", onClick = null, showDivider = false)
        }
        Spacer(Modifier.height(Space.s))
        UpdateSection()

        Spacer(Modifier.height(Space.xl))
        if (!confirmClear) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(Radius.l))
                    .background(AppColor.Surface)
                    .clickable { confirmClear = true }
                    .padding(Space.cardPadding),
            ) {
                Text("清除本机数据", style = AppType.Body.copy(color = AppColor.Danger))
            }
        } else {
            GroupedCard {
                Column(Modifier.padding(Space.cardPadding)) {
                    Text("清除后课表和登录状态都会删除", style = AppType.Body)
                    Spacer(Modifier.height(Space.m))
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        PrimaryButton(
                            "确认清除",
                            onClick = { onClear(); confirmClear = false },
                            color = AppColor.Danger,
                            modifier = Modifier.weight(1f),
                        )
                        Box(Modifier.weight(1f)) {
                            PrimaryButton(
                                "取消",
                                onClick = { confirmClear = false },
                                color = AppColor.Grouped,
                                contentColor = AppColor.Text,
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(Space.l))
    }
}

private fun defaultMonday(today: LocalDate): LocalDate =
    today.minusDays((today.dayOfWeek.value - 1).toLong())

@Composable
private fun SectionTitle(text: String) {
    Text(
        text.uppercase(),
        style = AppType.Caption,
        modifier = Modifier.padding(start = Space.s, bottom = Space.s),
    )
}

@Composable
private fun RowItem(
    title: String,
    value: String? = null,
    onClick: (() -> Unit)? = null,
    showDivider: Boolean = true,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = Space.cardPadding, vertical = Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = AppType.Body, modifier = Modifier.weight(1f))
        if (value != null) {
            Text(value, style = AppType.Body.copy(color = AppColor.TextSecondary), maxLines = 1)
        }
        if (onClick != null) {
            Spacer(Modifier.width(Space.s))
            Chevron()
        }
    }
    if (showDivider) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(start = Space.cardPadding)
                .height(0.6.dp)
                .background(AppColor.DividerSoft),
        )
    }
}

@Composable
private fun SwitchItem(
    title: String,
    checked: Boolean,
    onChecked: (Boolean) -> Unit,
    showDivider: Boolean = true,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onChecked(!checked) }
            .padding(horizontal = Space.cardPadding, vertical = Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = AppType.Body, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onChecked,
            colors = SwitchDefaults.colors(
                checkedThumbColor = AppColor.Bg,
                checkedTrackColor = AppColor.Success,
                uncheckedThumbColor = AppColor.Bg,
                uncheckedTrackColor = AppColor.Divider,
                uncheckedBorderColor = androidx.compose.ui.graphics.Color.Transparent,
            ),
        )
    }
    if (showDivider) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(start = Space.cardPadding)
                .height(0.6.dp)
                .background(AppColor.DividerSoft),
        )
    }
}

@Composable
private fun Chevron() {
    Text("›", style = AppType.Body.copy(color = AppColor.TextTertiary))
}

/**
 * 简易日期选择：用「上一周 / 下一周」滚动，把某个周一切到第 1 周。
 * 不做日历控件 —— 用户只需要在一两个月内挑一下。
 */
@Composable
private fun DatePickerInline(initial: LocalDate, onPick: (LocalDate) -> Unit) {
    var monday by remember { mutableStateOf(initial) }
    GroupedCard {
        Column(Modifier.padding(Space.cardPadding)) {
            Text("开学日期（第 1 周的周一）", style = AppType.BodyStrong)
            Spacer(Modifier.height(Space.s))
            Row(verticalAlignment = Alignment.CenterVertically) {
                StepButton("−") { monday = monday.minusWeeks(1) }
                Text(
                    "${monday.year}年${monday.monthValue}月${monday.dayOfMonth}日",
                    style = AppType.Title,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
                StepButton("+") { monday = monday.plusWeeks(1) }
            }
            Spacer(Modifier.height(Space.m))
            PrimaryButton("确认为第 1 周", onClick = { onPick(monday) })
        }
    }
}

@Composable
private fun StepButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .width(44.dp)
            .height(44.dp)
            // 触控热区 >= 48dp（H-07）
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(Radius.m))
            .background(AppColor.Grouped)
            .semantics { role = Role.Button }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = AppType.Title)
    }
}