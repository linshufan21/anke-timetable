package dev.chronotable.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.chronotable.app.state.ExamImportPhase
import dev.chronotable.app.state.ExamImportState
import dev.chronotable.core.domain.ExamView
import dev.chronotable.core.model.Exam
import dev.chronotable.core.parse.ExamTextParser
import dev.chronotable.ui.design.AppBottomSheet
import dev.chronotable.ui.design.AppColor
import dev.chronotable.ui.design.AppType
import dev.chronotable.ui.design.GroupedCard
import dev.chronotable.ui.design.PrimaryButton
import dev.chronotable.ui.design.Radius
import dev.chronotable.ui.design.RowDivider
import dev.chronotable.ui.design.Space
import dev.chronotable.ui.design.TextAction
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * 考试页：即将到来 / 已结束两段列表 + 手工录入 + 文本粘贴导入 + 教务导入。
 *
 * 列表只保留「科目 + 考试时间」两行，点整行从底部弹出详情卡片展示
 * 地点 / 座位 / 课程代码 / 备注 / 来源等信息（用户明确要求的显示优化）。
 * 全部复用现有设计系统，风格与课表/设置一致。
 */
@Composable
fun ExamScreen(
    view: ExamView,
    examImport: ExamImportState,
    onAdd: (Exam) -> Unit,
    onAddMany: (List<Exam>) -> Unit,
    onRemove: (Long) -> Unit,
    onEamsImport: () -> Unit,
    onRefreshExams: () -> Unit,
    onConfirmEamsImport: () -> Unit,
    onDismissEamsImport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showEditor by remember { mutableStateOf(false) }
    var showImport by remember { mutableStateOf(false) }
    /** 从底部弹出的详情卡片；null = 已关闭（状态即时清空，不等动画） */
    var detailExam by remember { mutableStateOf<Exam?>(null) }
    // 关闭后保留最后一次数据，让卡片独立播完离场动画；期间列表与底部导航已可响应下一次点击
    val lastDetail = remember { mutableStateOf<Exam?>(null) }
    SideEffect { detailExam?.let { lastDetail.value = it } }
    val sheetExam = detailExam ?: lastDetail.value

    Box(modifier.fillMaxSize().background(AppColor.Bg)) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Space.pagePadding),
        ) {
            Spacer(Modifier.height(Space.s))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("考试", style = AppType.Large)
                Spacer(Modifier.weight(1f))
                // 仅手动刷新：不进页面自动请求学校服务器
                TextAction(
                    text = if (examImport.loading) "更新中…" else "刷新",
                    onClick = onRefreshExams,
                    enabled = !examImport.loading,
                )
            }
            // 标题与三个按钮之间不放任何说明文字：这是产品界面，不是调试面板。
            // 抓取失败 / 没有识别到安排等状态改由 Toast 反馈（MainActivity 收集 events）。
            Spacer(Modifier.height(Space.m))
            Row {
                // 教务导入：蓝色主按钮（用户确认的主路径）
                PrimaryButton(
                    "教务导入",
                    onClick = onEamsImport,
                    modifier = Modifier.weight(1f),
                    enabled = !examImport.loading,
                    loading = examImport.loading,
                )
                Spacer(Modifier.width(Space.s))
                PrimaryButton(
                    "添加考试",
                    onClick = { showEditor = true },
                    modifier = Modifier.weight(1f),
                    color = AppColor.Grouped,
                    contentColor = AppColor.Text,
                )
                Spacer(Modifier.width(Space.s))
                PrimaryButton(
                    "粘贴导入",
                    onClick = { showImport = true },
                    modifier = Modifier.weight(1f),
                    color = AppColor.Grouped,
                    contentColor = AppColor.Text,
                )
            }
            Spacer(Modifier.height(Space.xxl))

            if (view.upcoming.isEmpty() && view.past.isEmpty()) {
                GroupedCard {
                    Text(
                        "暂无考试安排",
                        style = AppType.Sub,
                        modifier = Modifier.padding(Space.cardPadding),
                    )
                }
            } else {
                SectionTitle("即将到来（${view.upcoming.size}）")
                GroupedCard {
                    if (view.upcoming.isEmpty()) {
                        Text(
                            "暂无即将到来的考试",
                            style = AppType.Caption,
                            modifier = Modifier.padding(Space.cardPadding),
                        )
                    } else {
                        view.upcoming.forEachIndexed { i, exam ->
                            ExamRow(
                                exam = exam,
                                onClick = { detailExam = exam },
                                showDivider = i != view.upcoming.lastIndex,
                            )
                        }
                    }
                }
                if (view.past.isNotEmpty()) {
                    Spacer(Modifier.height(Space.sectionGap))
                    SectionTitle("已结束（${view.past.size}）")
                    GroupedCard {
                        view.past.take(20).forEachIndexed { i, exam ->
                            ExamRow(
                                exam = exam,
                                onClick = { detailExam = exam },
                                showDivider = i != minOf(view.past.size, 20) - 1,
                                dimmed = true,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(Space.xxxl))
        }

        if (showEditor) {
            ExamEditor(
                onDismiss = { showEditor = false },
                onSave = { exam -> onAdd(exam); showEditor = false },
            )
        }
        if (showImport) {
            ExamImport(
                onDismiss = { showImport = false },
                onConfirm = { exams -> onAddMany(exams); showImport = false },
            )
        }
        if (examImport.phase == ExamImportPhase.Preview) {
            EamsPreview(state = examImport, onDismiss = onDismissEamsImport, onConfirm = onConfirmEamsImport)
        }
        // 底部详情卡片：状态即时、动画追赶。关闭后输入通道立即恢复，
        // 卡片用 sheetExam 的数据快照独立播完离场，不阻塞下一次点击。
        if (sheetExam != null) {
            key(sheetExam.id) {
                ExamDetailSheet(
                    exam = sheetExam,
                    visible = detailExam != null,
                    onDismiss = { detailExam = null },
                    onRemove = onRemove,
                )
            }
        }
    }
}

/**
 * 来源发光点：蓝色 = 教务系统，淡黄色 = 手工 / 粘贴导入。
 * 外层半透明光晕 + 内层实点，颜色在 Composable 作用域取好再传给 Canvas（避免在非 Compose 上下文读 Local）。
 */
@Composable
private fun SourceDot(fromEams: Boolean) {
    val color = if (fromEams) AppColor.Primary else AppColor.ExamManualDot
    Canvas(modifier = Modifier.size(12.dp)) {
        val r = size.minDimension / 2
        drawCircle(color = color.copy(alpha = 0.22f), radius = r)
        drawCircle(color = color, radius = r * 0.46f)
    }
}

/**
 * 从底部弹出的考试详情卡片。
 *
 * 弹出容器直接复用 [AppBottomSheet]（与课程详情完全同一套弹簧动画、跟随位移的渐变遮罩、
 * 拖动与返回键关闭），不再自己画固定黑色遮罩 —— 那会让卡片上方阴影闪烁、风格也不统一。
 *
 * 主目录只放科目与考试时间，这里才展示地点、座位、课程代码、备注、来源等全部字段；
 * 日期与时间合并成一行「考试时间」（日期本来就是考试时间的一部分），
 * 与时间待定语义重复的自动备注会被过滤，避免同一句话说两遍。
 */
@Composable
private fun ExamDetailSheet(
    exam: Exam,
    visible: Boolean,
    onDismiss: () -> Unit,
    onRemove: (Long) -> Unit,
) {
    AppBottomSheet(visible = visible, onDismiss = onDismiss) { dismiss ->
        // 与课程详情一致：内容过长时可滚动，不会被屏幕底部裁掉
        Column(
            Modifier
                .padding(horizontal = Space.xl)
                .verticalScroll(rememberScrollState()),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SourceDot(fromEams = exam.fromEams)
                Spacer(Modifier.width(Space.s))
                Text(exam.name, style = AppType.Title)
            }
            Spacer(Modifier.height(Space.xs))
            Text(
                if (exam.fromEams) "来自教务系统" else "手工 / 粘贴导入",
                style = AppType.Caption.copy(color = AppColor.TextSecondary),
            )
            Spacer(Modifier.height(Space.m))
            GroupedCard {
                DetailLine("考试时间", "${exam.dateText()} · ${exam.timeLabel()}")
                if (exam.location.isNotBlank()) DetailLine("地点", exam.location)
                if (exam.seat.isNotBlank()) DetailLine("座位", exam.seat)
                if (exam.courseCode.isNotBlank()) DetailLine("课程代码", exam.courseCode)
                // 「教务系统未提供具体时间」这类提示已由上面的「时间待定」表达，不再重复展示
                val note = exam.note.split("；")
                    .filter { it.isNotBlank() && !it.contains("未提供具体时间") }
                    .joinToString("；")
                if (note.isNotBlank()) DetailLine("备注", note)
                DetailLine("来源", if (exam.fromEams) "教务导入" else "手工 / 粘贴导入")
            }
            Spacer(Modifier.height(Space.m))
            TextAction(
                "删除这场考试",
                // 离场动画期间不再响应，避免卡片滑走时手指落上来造成重复删除
                onClick = { if (visible) { onRemove(exam.id); dismiss() } },
                color = AppColor.Danger,
            )
            Spacer(Modifier.height(Space.l))
            PrimaryButton(
                "关闭",
                onClick = dismiss,
                color = AppColor.Grouped,
                contentColor = AppColor.Text,
            )
            Spacer(Modifier.height(Space.m))
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Space.cardPadding, vertical = Space.s),
    ) {
        Text(
            label,
            style = AppType.Caption.copy(color = AppColor.TextSecondary),
            modifier = Modifier.width(72.dp),
        )
        Text(value, style = AppType.Body, modifier = Modifier.weight(1f))
    }
}

/** 教务导入预览：确认后才写盘；未识别的行明示，不静默吞掉 */
@Composable
private fun EamsPreview(state: ExamImportState, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    Overlay(title = "教务导入预览", onDismiss = onDismiss) {
        Text("识别到 ${state.drafts.size} 场考试", style = AppType.BodyStrong)
        Spacer(Modifier.height(Space.s))
        Text(
            "蓝色发光点表示来自教务系统。确认后会替换已有的教务考试，" +
                "手工添加的记录会原样保留。",
            style = AppType.Caption,
        )
        Spacer(Modifier.height(Space.m))
        GroupedCard {
            state.drafts.take(12).forEachIndexed { i, exam ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Space.cardPadding, vertical = Space.m),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SourceDot(fromEams = true)
                    Spacer(Modifier.width(Space.s))
                    Column(Modifier.weight(1f)) {
                        Text(exam.name, style = AppType.Body)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            buildString {
                                append(exam.shortTime())
                                if (exam.location.isNotBlank()) append(" · ${exam.location}")
                                if (exam.seat.isNotBlank()) append(" · 座位${exam.seat}")
                            },
                            style = AppType.Caption,
                        )
                    }
                }
                if (i != minOf(state.drafts.size, 12) - 1) RowDivider()
            }
        }
        if (state.unparsed.isNotEmpty()) {
            Spacer(Modifier.height(Space.m))
            Text(
                "${state.unparsed.size} 行未能识别，已忽略（可在教务系统核对）",
                style = AppType.Caption.copy(color = AppColor.Warning),
            )
        }
        Spacer(Modifier.height(Space.l))
        PrimaryButton(
            "确认导入（${state.drafts.size}）",
            enabled = state.drafts.isNotEmpty(),
            onClick = onConfirm,
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = AppType.Headline)
    Spacer(Modifier.height(Space.sectionTitleGap))
}

/**
 * 主目录行：只显示「科目 + 考试时间」，整行可点，点开底部详情卡片。
 * 教务页面没给具体时间时显示「时间待定」，不再把 00:00 当成真实开考时间。
 */
@Composable
private fun ExamRow(
    exam: Exam,
    onClick: () -> Unit,
    showDivider: Boolean,
    dimmed: Boolean = false,
) {
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = Space.cardPadding, vertical = Space.m),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SourceDot(fromEams = exam.fromEams)
            Spacer(Modifier.width(Space.s))
            Column(Modifier.weight(1f)) {
                Text(
                    exam.name,
                    style = AppType.Body.copy(color = if (dimmed) AppColor.TextSecondary else AppColor.Text),
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "${exam.dateText()} · ${exam.timeLabel()}",
                    style = AppType.Caption,
                )
            }
            Text("详情 ›", style = AppType.Caption.copy(color = AppColor.TextTertiary))
        }
        if (showDivider) RowDivider()
    }
}

/** 手工录入：科目 / 开始 / 结束 / 地点 / 座位 / 备注；日期用文本输入，简单可靠 */
@Composable
private fun ExamEditor(onDismiss: () -> Unit, onSave: (Exam) -> Unit) {
    var name by remember { mutableStateOf("") }
    var start by remember { mutableStateOf("") }
    var end by remember { mutableStateOf("") }
    var loc by remember { mutableStateOf("") }
    var seat by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val fmt = remember { DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm") }

    Overlay(title = "添加考试", onDismiss = onDismiss) {
        Field("科目", name, { name = it }, "例如 高等数学")
        Field("开始时间", start, { start = it }, "2026-12-30 09:00")
        Field("结束时间（可选）", end, { end = it }, "2026-12-30 11:00")
        Field("地点", loc, { loc = it }, "例如 教1-201")
        Field("座位", seat, { seat = it }, "例如 15")
        Field("备注", note, { note = it }, "例如 开卷")
        if (error.isNotBlank()) {
            Spacer(Modifier.height(Space.s))
            Text(error, style = AppType.Caption.copy(color = AppColor.Danger))
        }
        Spacer(Modifier.height(Space.l))
        PrimaryButton("保存", onClick = {
            val st = runCatching { LocalDateTime.parse(start.trim(), fmt) }.getOrNull()
            if (name.isBlank() || st == null) {
                error = "请填写科目，并按「年-月-日 时:分」填写开始时间"
            } else {
                val en = end.takeIf { it.isNotBlank() }?.let {
                    runCatching { LocalDateTime.parse(it.trim(), fmt) }.getOrNull()
                }
                onSave(
                    Exam(
                        id = System.currentTimeMillis(),
                        name = name.trim(),
                        start = st,
                        end = en,
                        location = loc.trim(),
                        seat = seat.trim(),
                        note = note.trim(),
                    ),
                )
            }
        })
    }
}

/** 粘贴导入：解析预览 + 确认，未解析的行明确提示 */
@Composable
private fun ExamImport(onDismiss: () -> Unit, onConfirm: (List<Exam>) -> Unit) {
    var text by remember { mutableStateOf("") }
    val parsed = remember(text) {
        if (text.isBlank()) null else ExamTextParser.parse(text, java.time.Year.now().value)
    }

    Overlay(title = "粘贴导入", onDismiss = onDismiss) {
        Text(
            "每行一场考试，例如：\n2026-12-30 09:00 高等数学 教1-201 座位15",
            style = AppType.Caption,
        )
        Spacer(Modifier.height(Space.s))
        Box(Modifier.fillMaxWidth().heightIn(min = 120.dp)) {
            BasicTextField(
                value = text,
                onValueChange = { text = it },
                textStyle = LocalTextStyle.current.copy(color = AppColor.Text),
                cursorBrush = SolidColor(AppColor.Primary),
                modifier = Modifier.fillMaxWidth(),
            )
            if (text.isEmpty()) Text("在这里粘贴考试安排…", style = AppType.Caption.copy(color = AppColor.TextTertiary))
        }
        if (parsed != null) {
            Spacer(Modifier.height(Space.m))
            Text("识别到 ${parsed.exams.size} 场", style = AppType.BodyStrong)
            parsed.exams.take(12).forEach { e ->
                Text("· ${e.name} ${e.shortTime()} ${e.location}", style = AppType.Caption)
            }
            if (parsed.unparsed.isNotEmpty()) {
                Text("${parsed.unparsed.size} 行未能识别，已忽略", style = AppType.Caption.copy(color = AppColor.Warning))
            }
        }
        Spacer(Modifier.height(Space.l))
        PrimaryButton(
            "确认导入",
            enabled = parsed != null && parsed.exams.isNotEmpty(),
            onClick = { parsed?.let { onConfirm(it.exams) } },
        )
    }
}

/** 通用浮层：白底卡片 + 返回标题 */
@Composable
private fun Overlay(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(AppColor.Bg.copy(alpha = 0.96f))
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Space.pagePadding, vertical = Space.l),
    ) {
        Column {
            TextAction("取消", onClick = onDismiss)
            Spacer(Modifier.height(Space.l))
            Text(title, style = AppType.Title)
            Spacer(Modifier.height(Space.xxl))
            content()
        }
    }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, placeholder: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = Space.s)) {
        Text(label, style = AppType.Sub)
        Spacer(Modifier.height(Space.xs))
        Box(
            Modifier
                .fillMaxWidth()
                .background(AppColor.Grouped, RoundedCornerShape(Radius.s))
                .padding(horizontal = Space.m, vertical = Space.s),
        ) {
            BasicTextField(
                value = value,
                onValueChange = onChange,
                textStyle = LocalTextStyle.current.copy(color = AppColor.Text),
                cursorBrush = SolidColor(AppColor.Primary),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Text),
                modifier = Modifier.fillMaxWidth(),
            )
            if (value.isEmpty()) Text(placeholder, style = AppType.Caption.copy(color = AppColor.TextTertiary))
        }
    }
}
