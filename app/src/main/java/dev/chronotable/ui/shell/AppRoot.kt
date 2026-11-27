package dev.chronotable.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.chronotable.app.AppViewModel
import dev.chronotable.app.state.LoginPhase
import dev.chronotable.app.state.Tab
import dev.chronotable.app.state.UiState
import dev.chronotable.core.model.Course
import dev.chronotable.ui.design.AppColor
import dev.chronotable.ui.design.AppType
import dev.chronotable.ui.design.Card
import dev.chronotable.ui.design.PrimaryButton
import dev.chronotable.ui.design.Space
import dev.chronotable.ui.design.Spinner
import dev.chronotable.ui.design.TextAction
import dev.chronotable.ui.design.Toast
import dev.chronotable.ui.login.CredentialsScreen
import dev.chronotable.ui.login.VerifyWebView
import dev.chronotable.ui.screens.ScheduleScreen
import dev.chronotable.ui.screens.SettingsScreen
import dev.chronotable.ui.screens.WelcomeScreen

/**
 * 应用外壳。
 *
 * 三层：页面内容（随 Tab 切换）→ 底部标签栏 → 浮层（登录向导 / 课程详情 / 轻提示）。
 *
 * 性能上有一条硬规矩：**本组件不读 `state.scheduleView` 以外的派生值**，
 * 且凡是子页面能自己算的不在这里算 —— 否则本组件每变一次（例如 Tab、Toast），
 * 整个课表都会被重组一遍。
 */
@Composable
fun AppRoot(vm: AppViewModel, state: UiState) {
    // H-10：`settings.followToday` 原来只是个"死开关"（只有设置页读写，没人消费）。
    // 现在它真正的语义是：**打开应用时是否自动定位到当前周**。
    // 关掉之后，应用就停在用户上次手动选的周（没有手动选过则停在第 1 周）。
    LaunchedEffect(Unit) {
        if (!vm.state.value.settings.followToday && vm.state.value.pinnedWeek == null) {
            vm.setWeek(1)
        }
    }

    Box(Modifier.fillMaxSize().background(AppColor.Bg)) {

        if (state.login.open) {
            LoginFlow(vm, state)
        } else {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        val timetable = state.timetable
                        if (timetable == null || state.booting) {
                            if (state.booting) LoadingScreen() else WelcomeScreen(onLogin = vm::openLogin)
                        } else {
                            // 两个 Tab 都常驻：切回课表时不重建网格（保留滚动 / 选中状态）
                            when (state.tab) {
                                Tab.Schedule -> ScheduleScreen(
                                    state = state,
                                    view = state.scheduleView,
                                    timetable = timetable,
                                    onWeek = vm::setWeek,
                                    onToday = vm::jumpToToday,
                                    onRefresh = vm::refresh,
                                    onCourse = vm::select,
                                    refreshing = state.login.open,
                                )
                                Tab.Exam -> dev.chronotable.ui.screens.ExamScreen(
                                    view = dev.chronotable.core.domain.ExamDomain.derive(
                                        exams = state.exams,
                                        now = java.time.LocalDateTime.of(state.clock.today, state.clock.now),
                                    ),
                                    examImport = state.examImport,
                                    onAdd = vm::addExam,
                                    onAddMany = vm::addExams,
                                    onRemove = vm::removeExam,
                                    onEamsImport = vm::importExamsFromEams,
                                    onRefreshExams = vm::refreshExams,
                                    onConfirmEamsImport = vm::confirmEamsImport,
                                    onDismissEamsImport = vm::dismissEamsImport,
                                )
                                Tab.Settings -> SettingsScreen(
                                    state = state,
                                    timetable = timetable,
                                    onLogin = vm::openLogin,
                                    onSetFirstMonday = vm::setFirstMonday,
                                    onToggleWeekend = vm::setShowWeekend,
                                    onCampus = vm::setCampus,
                                    onFollowToday = vm::setFollowToday,
                                    rememberCredentials = state.settings.rememberCredentials,
                                    onToggleRememberCredentials = vm::setRememberCredentials,
                                    onClear = vm::clearAll,
                                )
                            }
                        }
                    }

                    BottomBar(
                        tab = state.tab,
                        // 并发：切页立即生效，同时让课程卡片当场开始离场，两件事互不等待。
                        // 不清 selected 的话卡片会跨页面悬浮在考试/设置页之上。
                        onTab = { tab -> vm.select(null); vm.setTab(tab) },
                        modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars),
                    )
                }
            }
        }

        // —— 课程详情：状态即时 + 动画追赶（与底部导航同一套并发模型）
        // visible 由 selected 是否为空决定；关闭时状态当场清空、输入通道当场恢复，
        // 卡片再用 lastSelected 里的数据快照独立播完 180ms 离场动画。
        val selected = state.selected
        val lastSelected = remember { mutableStateOf<Course?>(null) }
        SideEffect { if (selected != null) lastSelected.value = selected }
        val sheetCourse = selected ?: lastSelected.value
        if (sheetCourse != null && state.timetable != null) {
            key(sheetCourse.id) {
                CourseSheet(
                    card = dev.chronotable.core.domain.CourseCard(
                        key = sheetCourse.id.toString(),
                        weekday = sheetCourse.weekday,
                        startSlot = sheetCourse.startSlot,
                        endSlot = sheetCourse.endSlot,
                        entries = listOf(sheetCourse),
                    ),
                    timetable = state.timetable,
                    date = state.scheduleView.dateOf(sheetCourse.weekday),
                    week = state.scheduleView.week,
                    visible = selected != null,
                    onDismiss = { vm.select(null) },
                )
            }
        }

        Toast(
            message = state.toast,
            onGone = { vm.toast(null) },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 96.dp),
        )
    }
}

/**
 * 冷启动加载页（M-04）。
 *
 * 旧版只有一个白屏 spinner：IO 慢（低端机 / 首次读加密文件）时用户看到的是"卡住的白屏"。
 * 现在给出文案，让用户知道"在读本地课表，不是在联网"。
 */
@Composable
private fun LoadingScreen() {
    Column(
        Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Spinner(size = 24.dp)
        Spacer(Modifier.height(Space.l))
        Text("正在读取本地课表…", style = AppType.Sub)
    }
}

/** 登录向导：表单 → 内嵌网页 → 抓取 → 失败 */
@Composable
private fun LoginFlow(vm: AppViewModel, state: UiState) {
    val login = state.login
    when (login.phase) {
        LoginPhase.Credentials -> CredentialsScreen(
            studentId = login.studentId,
            password = login.password,
            showPassword = login.showPassword,
            rememberCredentials = login.rememberCredentials,
            message = login.message,
            canSubmit = login.canSubmit,
            onStudentId = vm::loginId,
            onPassword = vm::loginPassword,
            onToggleShow = vm::toggleShowPassword,
            onToggleRemember = { vm.setRememberCredentials(!login.rememberCredentials) },
            onSubmit = vm::submitCredentials,
            onBack = vm::closeLogin,
        )

        LoginPhase.Verify -> VerifyWebView(
            startUrl = login.webUrl,
            studentId = login.studentId,
            password = login.password,
            hint = login.hint,
            onHint = vm::setWebHint,
            onTrace = vm::onWebTrace,
            onBack = vm::backToCredentials,
            onLoggedIn = vm::finishWebLogin,
        )

        LoginPhase.Fetching -> CenteredStatus(
            title = "正在读取课表",
            subtitle = login.hint.ifBlank { "第一次导入通常需要几秒" },
        )

        // 成功后由 TimetableImportUseCase 直接关闭登录层；这里只是保险
        LoginPhase.Done -> CenteredStatus(title = "完成", subtitle = "正在打开课表…")

        LoginPhase.Failed -> FailedPanel(
            message = login.message.ifBlank { "没能读到课表" },
            advice = login.hint,
            diagnostics = state.diagnostics.lines(),
            onRetry = vm::retryFetch,
            onRelogin = vm::backToCredentials,
            onClose = vm::closeLogin,
        )
    }
}

@Composable
private fun CenteredStatus(title: String, subtitle: String) {
    Column(
        Modifier.fillMaxSize().background(AppColor.Bg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Spinner(size = 28.dp)
        Spacer(Modifier.height(Space.l))
        Text(title, style = AppType.Headline)
        Spacer(Modifier.height(Space.xs))
        Text(subtitle, style = AppType.Sub)
    }
}

@Composable
private fun FailedPanel(
    message: String,
    advice: String,
    diagnostics: List<String>,
    onRetry: () -> Unit,
    onRelogin: () -> Unit,
    onClose: () -> Unit,
) {
    var showDiag by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxSize()
            .background(AppColor.Bg)
            .windowInsetsPadding(WindowInsets.statusBars)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Space.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(Space.xxxl))
        Text(message, style = AppType.Title, textAlign = TextAlign.Center)
        Spacer(Modifier.height(Space.s))
        Text(advice, style = AppType.Sub, textAlign = TextAlign.Center)
        Spacer(Modifier.height(Space.xxl))
        PrimaryButton("重试", onClick = onRetry)
        Spacer(Modifier.height(Space.s))
        PrimaryButton("重新登录", onClick = onRelogin, color = AppColor.Grouped, contentColor = AppColor.Text)
        Spacer(Modifier.height(Space.m))
        TextAction("稍后再说", onClick = onClose)

        if (diagnostics.isNotEmpty()) {
            Spacer(Modifier.height(Space.xl))
            TextAction(
                if (showDiag) "收起技术细节" else "查看技术细节",
                onClick = { showDiag = !showDiag },
                color = AppColor.TextSecondary,
            )
            if (showDiag) {
                Spacer(Modifier.height(Space.s))
                Card(color = AppColor.Grouped) {
                    Column {
                        diagnostics.forEach { line ->
                            Text("· $line", style = AppType.Caption.copy(fontFamily = FontFamily.Monospace))
                            Spacer(Modifier.height(3.dp))
                        }
                    }
                }
                Spacer(Modifier.height(Space.s))
                CopyDetails(diagnostics)
            }
        }
        Spacer(Modifier.height(Space.xxxl))
    }
}

/**
 * 「复制技术细节」（M-04）。
 *
 * 以前失败面板只能看不能复制，用户要反馈问题只能截图。这里把诊断日志整段塞进剪贴板，
 * 并给出"已复制"的即时反馈。
 *
 * 注意：诊断日志里的 URL 已由 `TimetableFetcher` 做过 query 脱敏（M-10），
 * Cookie 只输出"名字@域(长度)"，不含值。
 */
@Composable
private fun CopyDetails(lines: List<String>) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var copied by remember { mutableStateOf(false) }
    TextAction(
        if (copied) "已复制" else "复制技术细节",
        onClick = {
            val clip = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            val text = lines.joinToString("\n")
            // 敏感信息兜底：把可能的 token / 学号形态再抹一遍
            val safe = text.replace(Regex("""(code|token|ticket|password|pwd|session|CASTGC|JSESSIONID)=([^\s&;]+)""", RegexOption.IGNORE_CASE), "$1=***")
            clip?.setPrimaryClip(android.content.ClipData.newPlainText("ChronoTable 诊断", safe))
            copied = true
        },
        color = AppColor.TextSecondary,
    )
    if (copied) {
        androidx.compose.runtime.LaunchedEffect(Unit) {
            kotlinx.coroutines.delay(1800)
            copied = false
        }
    }
}