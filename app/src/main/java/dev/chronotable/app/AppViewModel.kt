package dev.chronotable.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.chronotable.app.login.ExamImportUseCase
import dev.chronotable.app.login.LoginUseCase
import dev.chronotable.app.login.TimetableImportUseCase
import dev.chronotable.app.state.ExamImportPhase
import dev.chronotable.app.state.ExamImportState
import dev.chronotable.app.state.LoginPhase
import dev.chronotable.app.state.PostLoginAction
import dev.chronotable.app.state.StateStore
import dev.chronotable.app.state.Tab
import dev.chronotable.app.state.UiState
import dev.chronotable.BuildConfig
import dev.chronotable.core.async.AppDispatchers
import dev.chronotable.core.async.AppScope
import dev.chronotable.core.model.Course
import dev.chronotable.core.net.ExamFetcher
import dev.chronotable.core.net.ProbeResult
import dev.chronotable.core.net.SchoolHttp
import dev.chronotable.core.net.TimetableFetcher
import dev.chronotable.core.net.WebCookies
import dev.chronotable.core.store.Repo
import dev.chronotable.core.store.Settings
import dev.chronotable.data.KeystoreCrypto
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/**
 * 唯一的 Android ViewModel —— **只做转发**。
 *
 * 真正的逻辑都在下面几层：
 * ```
 *  core/domain/  推导（第几周、每天几节课…）      纯函数，可单测
 *  core/net/     网络（登录后抓课表）             无状态，可并发
 *  core/store/   存储（设置、课表、Cookie）       串行落盘，不碰网络
 *  app/state/    StateStore：唯一持有 UiState 的地方
 *  app/login/    LoginUseCase / TimetableImportUseCase：流程编排
 * ```
 */
class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val filesDir = app.filesDir

    // —— 数据层（写盘走应用级作用域：界面销毁也要把设置存完）
    private val repo = Repo(filesDir, KeystoreCrypto, AppScope.scope)

    // —— 网络层（原始脚本只在 debug 落盘，便于核对解析规则）
    private val http = SchoolHttp()
    /** 无网预检：旧实现要等 12s 连接超时才告诉用户"连不上"（H-03） */
    private val connectivity = Connectivity(app)

    // —— 网络层：只在 debug 构建把原始脚本落盘，release 不写任何抓取原文
    private val fetcher = TimetableFetcher(
        http = http,
        rawSink = if (BuildConfig.DEBUG) {
            { raw -> runCatching { java.io.File(filesDir, "last_script.js").writeText(raw) } }
        } else {
            null
        },
        onlineCheck = { connectivity.isOnline() },
    )

    // —— 考试抓取（同样只在 debug 落盘原始响应，便于核对解析规则）
    private val examFetcher = ExamFetcher(
        http = http,
        onlineCheck = { connectivity.isOnline() },
        rawSink = if (BuildConfig.DEBUG) {
            { name, raw -> runCatching { java.io.File(filesDir, name).writeText(raw) } }
        } else {
            null
        },
    )

    // —— 状态层
    private val store = StateStore(repo, AppScope.scope)
    val state: StateFlow<UiState> = store.state

    /** 一次性事件（提示文案），防止重组重复触发 */
    private val _events = Channel<String>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    // —— 用例
    private val importer = TimetableImportUseCase(store, fetcher, viewModelScope) { _events.trySend(it) }
    private val examImporter = ExamImportUseCase(
        store = store,
        fetcher = examFetcher,
        scope = viewModelScope,
        notify = { _events.trySend(it) },
        persist = { exams -> repo.saveExams(exams) },
    )
    private val login = LoginUseCase(store, http, importer, examImporter)

    /** 考试页请求节流：避免连点给学校服务器制造异常流量 */
    private var lastExamActionAt = 0L

    init {
        // 冷启动：IO 线程一次读完各文件 → 提交数据 → 预热索引 → 开始走时钟
        viewModelScope.launch {
            val snapshot = store.bootstrap()
            http.importCookies(snapshot.cookies)
            store.setSavedCredentials(snapshot.credentials)
            store.setExams(snapshot.exams)
            store.warmUp()
        }
        viewModelScope.launch { tickClock() }
    }

    /** 每 30 秒刷新"当前第几节"；值不变时 StateStore 不会提交，等于零成本 */
    private suspend fun tickClock() {
        while (true) {
            delay(30_000)
            store.refreshClock()
        }
    }

    // ------------------------------------------------------------ 导航

    fun setTab(tab: Tab) = store.setTab(tab)

    /** 点周次胶囊：切周并触发过渡动效 */
    fun setWeek(week: Int) = store.pinWeek(week)


    /** 回到「跟随今天」 */
    fun jumpToToday() = store.unpinWeek()

    fun select(course: Course?) = store.select(course)

    fun toast(message: String?) = store.toast(message)

    // ------------------------------------------------------------ 考试
    fun addExam(exam: dev.chronotable.core.model.Exam) {
        store.addExam(exam)
        repo.saveExams(store.current.exams)
        toast("已添加「${exam.name}」")
    }

    fun addExams(exams: List<dev.chronotable.core.model.Exam>) {
        if (exams.isEmpty()) return
        store.addExams(exams)
        repo.saveExams(store.current.exams)
        toast("已导入 ${exams.size} 场考试")
    }

    fun removeExam(id: Long) {
        store.removeExam(id)
        repo.saveExams(store.current.exams)
        toast("已删除")
    }

    // ------------------------------------------------ 教务导入 / 考试刷新

    /** 「教务导入」按钮：抓取后先预览，用户确认才写盘 */
    fun importExamsFromEams() = beginExamAction(preview = true)

    /** 标题右侧「刷新」：抓取后直接合并，仅手动触发（不进页面自动刷新） */
    fun refreshExams() = beginExamAction(preview = false)

    /**
     * 切换教务页面上的显示内容（期中考试 / 期末考试 / 补考…）。
     * 用户实测期中无数据、期末才有；这里保留用户选择，后续刷新也沿用。
     */
    fun selectExamBatch(batch: dev.chronotable.core.model.ExamBatch) =
        beginExamAction(preview = true, batch = batch, force = true)

    private fun beginExamAction(
        preview: Boolean,
        batch: dev.chronotable.core.model.ExamBatch? = null,
        force: Boolean = false,
    ) {
        if (examImporter.isRunning) return
        val now = System.currentTimeMillis()
        // 用户主动切换批次属于明确意图，不受节流限制（但仍是一次性单请求）
        if (!force && now - lastExamActionAt < EXAM_ACTION_THROTTLE_MS) {
            toast("刚更新过，请稍等半分钟再试")
            return
        }
        lastExamActionAt = now
        // 保留已有批次列表与用户选择，避免切换/登录后丢失
        store.setExamImport(
            store.current.examImport.copy(
                phase = ExamImportPhase.Fetching,
                previewRequested = preview,
                pinnedBatch = batch ?: store.current.examImport.pinnedBatch,
                message = "",
                advice = "",
                diagnostics = emptyList(),
            ),
        )

        viewModelScope.launch {
            // 与课表刷新共用一次会话探测：考试页与课表同域，不额外发请求
            val probe = withContext(AppDispatchers.io) {
                runCatching { fetcher.probe() }.getOrElse {
                    ProbeResult.Offline(it.message ?: "无法连接")
                }
            }
            if (probe is ProbeResult.Online && !probe.needLogin) {
                if (!examImporter.start(preview, batch)) {
                    store.setExamImport(
                        ExamImportState(
                            phase = ExamImportPhase.Failed,
                            message = "正在更新中",
                            advice = "请稍候再试。",
                            previewRequested = preview,
                        ),
                    )
                }
            } else {
                // 会话失效：打开登录向导（凭据已预填），滑块完成后自动续做本次动作
                store.openLogin(PostLoginAction.Exam)
                val hint = if (probe is ProbeResult.Online) {
                    "登录已过期，账号密码已填好，完成滑块即可继续"
                } else {
                    "当前无法连接学校服务器，可重试或稍后再试"
                }
                store.updateLogin { it.copy(hint = hint) }
            }
        }
    }

    /** 预览浮层点「确认导入」 */
    fun confirmEamsImport() = examImporter.confirm()

    /** 放弃预览 / 关闭失败提示 */
    fun dismissEamsImport() = examImporter.cancel()

    private companion object {
        const val EXAM_ACTION_THROTTLE_MS = 30_000L
    }

    // ------------------------------------------------------------ 设置

    fun updateSettings(transform: (Settings) -> Settings) {
        store.saveSettings(transform(store.current.settings))
    }

    fun setShowWeekend(on: Boolean) = updateSettings { it.copy(showWeekend = on) }

    fun setFollowToday(on: Boolean) = updateSettings { it.copy(followToday = on) }

    fun setCampus(campus: dev.chronotable.core.model.Campus) {
        updateSettings { it.copy(campus = campus.name) }
        store.toast("作息已切换为${store.rebuildSlots().label}")
    }

    /**
     * 手动校准开学第一周周一（B-04）。
     *
     * **只写 `settings`，不再写 `timetable.semester`**：
     *  - `settings.firstMondayOverride` 是唯一权威值；
     *  - `timetable.semester.firstMonday` 是教务系统返回的只读快照，只在没有 override 时兜底；
     *  - 同时记下当时所属的学期 id，换学期后 override 会自动失效
     *    （见 `ScheduleDomain.resolveFirstMonday`）。
     *
     * 旧实现两处都写、且无条件优先 override、全工程没有清除逻辑 ——
     * 新学期导入后仍按上学期日期算周次，整学期错位。
     */
    fun setFirstMonday(date: LocalDate) {
        val termId = store.current.timetable?.semester?.id.orEmpty()
        updateSettings {
            it.copy(firstMondayOverride = date.toString(), firstMondayTermId = termId)
        }
        store.toast("开学日期已设为 $date")
    }

    /** 撤销手动校准，回到教务系统给的日期 */
    fun clearFirstMonday() {
        store.clearFirstMondayOverride()
        store.toast("已恢复为教务系统的开学日期")
    }

    // ------------------------------------------------------------ 登录

    fun openLogin() = store.openLogin()

    /**
     * 刷新课表：会话有效则静默抓取（零输入、无滑块），失效才打开登录向导。
     *
     * 这是「凭据记忆」方案的核心体验：已存 Cookie 有效时，点一下刷新直接更新；
     * 只有学校把会话踢回登录页时，才需要用户完成一次滑块（账号密码已自动填好）。
     * 失败面板依赖 login.open，所以静默抓取也在登录层内以 Fetching 阶段执行，
     * 保证失败可见；成功时 importer 会自动关闭登录层回到课表。
     */
    fun refresh() = viewModelScope.launch {
        val probe = withContext(AppDispatchers.io) {
            runCatching { fetcher.probe() }.getOrElse {
                dev.chronotable.core.net.ProbeResult.Offline(it.message ?: "无法连接")
            }
        }
        if (probe is dev.chronotable.core.net.ProbeResult.Online && !probe.needLogin) {
            // 会话有效：打开登录层但直接进入抓取阶段，避免表单闪烁
            store.openLogin()
            store.updateLogin { it.copy(phase = LoginPhase.Fetching, hint = "正在更新…", message = "") }
            if (!importer.start()) {
                store.updateLogin { it.copy(phase = LoginPhase.Failed, message = "正在更新中", hint = "请稍候重试") }
            }
        } else {
            // 会话失效 / 无网：走登录向导（凭据已在 openLogin 中预填）
            store.openLogin()
            val hint = if (probe is dev.chronotable.core.net.ProbeResult.Online) {
                "登录已过期，账号密码已填好，完成滑块即可更新"
            } else {
                "当前无法连接学校服务器，可重试或稍后再试"
            }
            store.updateLogin { it.copy(hint = hint) }
        }
    }

    fun closeLogin() {
        login.abort()
        store.closeLogin()
    }

    fun loginId(text: String) = store.updateLogin { it.copy(studentId = text.trim(), message = "") }

    fun loginPassword(text: String) = store.updateLogin { it.copy(password = text, message = "") }

    fun toggleShowPassword() = store.updateLogin { it.copy(showPassword = !it.showPassword) }

    fun submitCredentials() = login.submit()

    /** 网页导航轨迹：整批替换，一次状态提交 */
    fun onWebTrace(lines: List<String>) = login.onTrace(lines)

    /** 网页里的一行进度提示 */
    fun setWebHint(text: String) = login.setHint(text)

    fun backToCredentials() {
        login.abort()
        store.backToCredentials()
    }

    /** WebView 登录完成，交出 Cookie；同时按开关记忆凭据 */
    fun finishWebLogin(cookies: List<WebCookies.Entry>) {
        val s = store.current.login
        if (s.rememberCredentials && s.studentId.isNotBlank() && s.password.isNotBlank()) {
            val cred = dev.chronotable.core.store.SavedCredentials(
                studentId = s.studentId,
                password = s.password,
                savedAt = System.currentTimeMillis(),
            )
            repo.saveCredentials(cred)
            store.setSavedCredentials(cred)
        }
        login.onCookies(cookies)
    }

    /** 切换「记住账号密码」：关闭时立即删除已存凭据 */
    fun setRememberCredentials(on: Boolean) {
        updateSettings { it.copy(rememberCredentials = on) }
        store.updateLogin { it.copy(rememberCredentials = on) }
        if (!on) {
            repo.clearCredentials()
            store.setSavedCredentials(null)
        }
    }

    fun retryFetch() = login.retry()

    /** 只探测在线状态，不做任何登录 */
    fun probe(onResult: (ProbeResult) -> Unit = {}) {
        viewModelScope.launch {
            val r = withContext(AppDispatchers.io) {
                runCatching { fetcher.probe() }.getOrElse { ProbeResult.Offline(it.message ?: "") }
            }
            onResult(r)
        }
    }

    // ------------------------------------------------------------ 维护

    fun clearAll() {
        login.abort()
        viewModelScope.launch {
            store.clearAll { http.clearCookies() }
            store.setSavedCredentials(null)
            runCatching { java.io.File(filesDir, "last_script.js").delete() }
        }
    }

    fun refreshWeek() = store.refreshClock()

    /** 当前是否正在抓取（刷新按钮据此显示进度） */
    fun isFetching(): Boolean = store.current.login.phase == LoginPhase.Fetching
}