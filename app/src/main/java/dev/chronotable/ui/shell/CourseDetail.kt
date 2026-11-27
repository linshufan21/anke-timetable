package dev.chronotable.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.chronotable.core.CourseText
import dev.chronotable.core.domain.CourseCard
import dev.chronotable.core.model.Course
import dev.chronotable.core.model.Timetable
import dev.chronotable.ui.design.AppBottomSheet
import dev.chronotable.ui.design.AppColor
import dev.chronotable.ui.design.AppType
import dev.chronotable.ui.design.PrimaryButton
import dev.chronotable.ui.design.Radius
import dev.chronotable.ui.design.Space
import dev.chronotable.ui.design.courseToneOf
import java.time.LocalDate

/**
 * 课程详情：从底部滑入的档案卡。
 *
 * 弹出容器统一用 [AppBottomSheet]（弹簧上滑 + 跟随位移的渐变遮罩 + 拖动关闭），
 * 考试详情卡片复用同一套，保证两处动画与阴影完全一致。
 */
@Composable
fun CourseSheet(
    card: CourseCard,
    timetable: Timetable,
    date: LocalDate?,
    week: Int,
    visible: Boolean,
    onDismiss: () -> Unit,
) {
    AppBottomSheet(visible = visible, onDismiss = onDismiss) { dismiss ->
        CourseDetail(card = card, timetable = timetable, date = date, week = week)
        Spacer(Modifier.height(Space.xl))
        PrimaryButton(
            "关闭",
            onClick = dismiss,
            color = AppColor.Grouped,
            contentColor = AppColor.Text,
            modifier = Modifier.padding(horizontal = Space.xl),
        )
        Spacer(Modifier.height(Space.m))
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
