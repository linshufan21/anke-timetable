package dev.chronotable.app.state

import dev.chronotable.core.async.AppDispatchers
import dev.chronotable.core.domain.ScheduleDomain
import dev.chronotable.core.domain.ScheduleView
import dev.chronotable.core.model.Course
import dev.chronotable.core.model.Timetable
import dev.chronotable.core.store.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime

/** 主界面三个 Tab（考试位于中间，底部栏三等分） */
enum class Tab { Schedule, Exam, Settings }

/** 学校所在时区：课表 / 校历 / 上课时刻一律按它计算，不跟随设备时区 */
val SCHOOL_ZONE: java.time.ZoneId = java.time.ZoneId.of("Asia/Shanghai")

/** 登录向导的步骤 */
enum class LoginPhase {
    /** 输入学号密码（表单由本应用绘制） */
    Credentials,
    /** 内嵌网页：用户自己完成滑块验证 / 二次认证 */
    Verify,
    /** 抓取课表（首次登录、或设置页"刷新"） */
    Fetching,
    /** 成功 */
    Done,
    /** 失败 */
    Failed,
}

/**
 * 登录向导的局部状态。
 *
 * 从 [UiState] 里拆出来单独成类：它只在登录流程中被改写，
 * 和"已经稳定的课表"是两条独立的状态流，混在一个大对象里
 * 会导致每次输入学号都让整个课表界面重组。
 */
data class LoginState(
    val open: Boolean = false,
    val phase: LoginPhase = LoginPhase.Credentials,
    val studentId: String = "",
    val password: String = "",
    val showPassword: Boolean = false,
    /** 失败时的一句话结论 */
    val message: String = "",
    /** 失败时的建议 / 过程提示 */
    val hint: String = "",
    /** 内嵌网页的地址 */
    val webUrl: String = "",
    /** 是否记住账号密码（表单勾选；来自 Settings，默认开启） */
    val rememberCredentials: Boolean = true,
    /** 登录完成后要做的事：抓课表，还是续做考试导入/刷新 */
    val postLogin: PostLoginAction = PostLoginAction.Timetable,
) {
    val canSubmit: Boolean get() = studentId.isNotBlank() && password.isNotBlank()
}

/**
 * 登录向导的「后续动作」。
 *
 * 会话失效时，考试页也会打开同一套登录向导；滑块完成后不能再默认去抓课表，
 * 否则用户会被切回课表 Tab、刚点的教务导入也丢了。
 */
enum class PostLoginAction { Timetable, Exam }

/** 教务导入 / 考试刷新的瞬时状态（跨越登录向导，所以放全局而不放 Composable 的 remember） */
enum class ExamImportPhase { Idle, Fetching, Preview, Failed }

data class ExamImportState(
    val phase: ExamImportPhase = ExamImportPhase.Idle,
    /** Preview 阶段待确认的草稿 */
    val drafts: List<dev.chronotable.core.model.Exam> = emptyList(),
    /** 页面里没识别出来的行，预览中如实提示 */
    val unparsed: List<String> = emptyList(),
    val message: String = "",
    val advice: String = "",
    /** 本次动作是「教务导入（要预览）」还是「刷新（直接合并）」 */
    val previewRequested: Boolean = true,
    /** 教务页面上可切换的考试批次 / 类型（期中、期末、补考…） */
    val batches: List<dev.chronotable.core.model.ExamBatch> = emptyList(),
    /** 当前使用的批次 */
    val selectedBatch: dev.chronotable.core.model.ExamBatch? = null,
    /** 用户手动选中的批次；非空时不再自动挑选 */
    val pinnedBatch: dev.chronotable.core.model.ExamBatch? = null,
    /** 网络/解析诊断（表格数、表头命中），失败时展示便于定位 */
    val diagnostics: List<String> = emptyList(),
) {
    val loading: Boolean get() = phase == ExamImportPhase.Fetching
}

/** 抓取过程的诊断记录（失败面板里展示，方便定位是哪一步出了问题） */
data class Diagnostics(
    /** 会话来源，例如 "3 个域 / 8 个 Cookie" */
    val sessionSource: String = "",
    /** WebView 的导航轨迹 */
    val trace: List<String> = emptyList(),
    /** 网络层每一步的日志 */
    val fetchLog: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = sessionSource.isBlank() && trace.isEmpty() && fetchLog.isEmpty()

    /** 拼成给用户看的行列表（最多 [limit] 行，从近到远） */
    fun lines(limit: Int = 24): List<String> = buildList {
        add("会话来源: " + sessionSource.ifBlank { "未经过网页登录" })
        addAll(fetchLog)
        addAll(trace)
    }.takeLast(limit)
}

/**
 * 全局界面状态 = 「数据」+「导航」+「瞬时反馈」。
 *
 * ## 为什么按"变化频率"分组
 *
 * 界面每 30 秒刷新一次"当前第几节"，每点一次周次还要改一次导航字段。
 * 如果它们和课表放在同一个大对象里，`copy()` 一次就把整张表标记为新的，
 * 全部课程块跟着重组 —— 这正是"点周次要顿一下"的来源。
 *
 * 现在分三层，谁变只通知谁：
 * ```
 *  ScheduleView  ← 课表 / 设置 / 选中周次 变了才重算（派生值，每个状态实例只算一次）
 *  Hot           ← 时钟：每 30 秒变一次，只喂给"当前节次"那一个圆圈
 *  UiState       ← 其余：Tab、弹层、提示、诊断
 * ```
 */
data class UiState(
    val booting: Boolean = true,
    val timetable: Timetable? = null,
    val settings: Settings = Settings(),
    val tab: Tab = Tab.Schedule,
    /** 用户手动选过的周次；null = 跟随今天 */
    val pinnedWeek: Int? = null,
    /** 时钟：单独一个不可变对象，值不变时 `==` 相等，不会触发重组 */
    val clock: Clock = Clock.now(),
    val toast: String? = null,
    val login: LoginState = LoginState(),
    val selected: Course? = null,
    val diagnostics: Diagnostics = Diagnostics(),
    /** 本机已存的凭据（加密文件读出的内存快照；仅含账号，密码不参与派生/展示） */
    val savedCredentials: dev.chronotable.core.store.SavedCredentials? = null,
    /** 用户导入的考试安排 */
    val exams: List<dev.chronotable.core.model.Exam> = emptyList(),
    /** 教务导入 / 刷新的流程状态 */
    val examImport: ExamImportState = ExamImportState(),

) {
    /**
     * 界面需要的展示模型。
     *
     * ## 为什么它不是 `by lazy`（B-05）
     *
     * `UiState` 是 `data class`，每次 `copy()` 都产生**新实例**，
     * 而 `by lazy` 只对同一实例有效 —— 于是每一次 `toast()`、`setTab()`、
     * `addTrace()`、每 30 秒的 `refreshClock()` 都会让整张课表重新推导
     * （`ScheduleDomain.resolve` → `nest()` 新建 List、`perDayCount` 全量遍历）。
     *
     * 真正的缓存放在 [StateStore.derived] 里，key 只有四个：
     * `timetable / settings / pinnedWeek / today`。
     * **时钟的分钟数不在 key 里** —— 它只影响"当前第几节"（[ScheduleView.currentSlotIndex]），
     * 由 [StateStore.hot] 单独喂给节次列。
     *
     * 这里的 `get()` 只是把缓存读出来；[StateStore] 保证在每次提交状态前已算好。
     */
    @Transient
    internal var resolved: ScheduleView? = null

    val scheduleView: ScheduleView
        get() = resolved ?: ScheduleDomain.resolve(
            timetable = timetable,
            settings = settings,
            today = clock.today,
            now = clock.now,
            selectedWeek = pinnedWeek,
        )

    /** 计算本实例对应的 [ScheduleView]（不写回 [resolved]）。 */
    internal fun computeView(): ScheduleView = ScheduleDomain.resolve(
        timetable = timetable,
        settings = settings,
        today = clock.today,
        now = clock.now,
        selectedWeek = pinnedWeek,
    )

    /**
     * [ScheduleView] 的真正输入。只有这四个变了才需要重新推导；
     * 时钟分钟、提示文案、Tab、诊断日志都不在其列。
     */
    internal fun deriveKey(): DeriveKey = DeriveKey(
        timetable = timetable,
        settings = settings,
        pinnedWeek = pinnedWeek,
        today = clock.today,
    )
}

/** [UiState.scheduleView] 的缓存键 */
internal data class DeriveKey(
    val timetable: Timetable?,
    val settings: Settings,
    val pinnedWeek: Int?,
    val today: LocalDate,
)

/** 把算好的 view 塞进状态副本里（`resolved` 是 `internal var`，不参与 `copy` 的等值语义） */
private fun UiState.withResolved(view: ScheduleView): UiState = also { it.resolved = view }

/**
 * 与时间相关的字段。单独成类是为了让"时钟变"和"课表变"互不牵连。
 *
 * ## 为什么只有一个工厂方法（B-05）
 *
 * 旧实现同时有 `now()` 和 `tick()`：
 * ```
 * now()  = Clock(LocalDate.now(), LocalTime.now())                          // 带秒/纳秒
 * tick() = Clock(LocalDate.now(), LocalTime.now().withSecond(0).withNano(0)) // 截到分钟
 * ```
 * 两者在同一分钟内**不相等**，于是：
 *  - `UiState` 的默认值用 `now()`、`refreshClock()` 用 `tick()` —— 任何一次
 *    `it.clock == next` 的判断都会失败，每 30 秒必然提交一次新状态；
 *  - `UiState` 是 `data class`，每次 `copy()` 都是新实例，`scheduleView` 的
 *    `by lazy` 只对**同一实例**有效 → 每一次 `toast()` / `setTab()` / 每 30 秒的时钟
 *    刷新，都会让整张课表重新推导一遍。
 *
 * 现在只保留一个 [now]，内部就取到分钟；`now() === tick()` 恒成立。
 */
data class Clock(val today: LocalDate, val now: LocalTime) {
    /** 今天 0 点起的分钟数（`NowLine` 需要的就是这个精度） */
    val minuteOfDay: Int get() = now.hour * 60 + now.minute

    companion object {
        /**
         * 只精确到分钟：秒变了不必刷新界面，也让"同一分钟内两次采样"必然相等。
         *
         * 时区：显式固定 `Asia/Shanghai`（[SCHOOL_ZONE]）。学校在中国，
         * 课表时刻表与校历都按北京时间编排；跟随设备时区会在跨时区漫游、
         * 或用户手动改时区时让"现在是第几周 / 第几节"整体偏移。
         */
        fun now(): Clock {
            val zoned = java.time.ZonedDateTime.now(SCHOOL_ZONE)
            return Clock(
                today = zoned.toLocalDate(),
                now = zoned.toLocalTime().withSecond(0).withNano(0),
            )
        }

        /** 兼容旧调用点：语义与 [now] 完全相同 */
        fun tick(): Clock = now()
    }
}

/**
 * 单一状态源。
 *
 * 规矩：
 *  - 只有这里持有 `MutableStateFlow<UiState>`；
 *  - 所有派生量走 [UiState.scheduleView]，不在别处再算一遍；
 *  - 写文件的动作交给 [dev.chronotable.core.store.Repo]，这里只负责状态。
 */
class StateStore(
    private val repo: dev.chronotable.core.store.Repo,
    /** 后台落盘用的作用域（应用级，不随界面销毁） */
    private val scope: CoroutineScope,
) {

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    val current: UiState get() = _state.value

    /**
     * [ScheduleView] 缓存（B-05）。
     *
     * 只在 [DeriveKey] 变化时重新推导；时钟每分钟变化只会命中缓存。
     * 所有写入都发生在状态提交的同一个 `update {}` 闭包里，因此不会读到撕裂的中间态。
     */
    private var derivedKey: DeriveKey? = null
    private var derivedView: ScheduleView? = null

    private fun viewFor(next: UiState): ScheduleView {
        val key = next.deriveKey()
        val cached = derivedView
        if (cached != null && derivedKey == key) return cached
        return next.computeView()
    }

    /** 所有状态写入的唯一入口：算好 view → CAS 提交 → 更新缓存 */
    private fun update(block: (UiState) -> UiState) {
        // CAS 循环：并发写入时保证"读到的 view 和提交的状态"配对
        while (true) {
            val prev = _state.value
            val next = block(prev)
            if (next === prev) return
            val view = viewFor(next)
            if (_state.compareAndSet(prev, next.withResolved(view))) {
                derivedKey = next.deriveKey()
                derivedView = view
                return
            }
        }
    }

    /**
     * 冷启动加载。
     *
     * 旧实现：3 线程池并行读 + 另起一个"等待线程" join —— 两次跨线程往返，
     * 而且初始化期间用户如果已经点到别的 Tab，会被这次提交**覆盖回课表页**（竞态）。
     * 现在：一次 `withContext(IO)` 读完，回来后在当前线程**只写数据字段**，
     * 不碰导航字段，用户此前做的操作全部保留。
     */
    suspend fun bootstrap(): dev.chronotable.core.store.Repo.Snapshot {
        val snapshot = repo.loadAll()
        update {
            it.copy(
                booting = false,
                timetable = snapshot.timetable,
                settings = snapshot.settings,
                clock = Clock.tick(),
            )
        }
        return snapshot
    }

    // ------------------------------------------------------------ 导航

    fun setTab(tab: Tab) = update { if (it.tab == tab) it else it.copy(tab = tab) }

    /** 整份替换状态（只有"清除数据"这种场景需要） */
    private fun setState(next: UiState) = update { next }

    /**
     * 锁定周次。
     *
     * 这里**不读** `scheduleView.maxWeek`：那等于在点击的路径上把整张课表再推导一遍。
     * 上界直接取课表自身的 [Timetable.lastWeek]（O(课程数)，课表不变时本来就该缓存）。
     */
    fun pinWeek(week: Int) {
        update { s ->
            val max = (s.timetable?.lastWeek ?: Timetable.DEFAULT_MAX_WEEK).coerceAtLeast(1)
            val w = week.coerceIn(1, max)
            if (s.pinnedWeek == w) s else s.copy(pinnedWeek = w)
        }
    }

    fun unpinWeek() = update { if (it.pinnedWeek == null) it else it.copy(pinnedWeek = null) }

    fun select(course: Course?) = update { if (it.selected == course) it else it.copy(selected = course) }

    fun toast(message: String?) = update { if (it.toast == message) it else it.copy(toast = message) }

    /** 每 30 秒一次；值相同则不提交，避免无意义的全局重组 */
    fun refreshClock() {
        val next = Clock.tick()
        update { if (it.clock == next) it else it.copy(clock = next) }
    }

    // ------------------------------------------------------------ 登录状态

    /**
     * 打开登录页。若用户开启记忆且有已存凭据，直接预填账号与密码，
     * 这样会话失效时用户只需完成滑块，无需重新输入。
     */
    fun openLogin(action: PostLoginAction = PostLoginAction.Timetable) = update {
        val cred = it.savedCredentials
        val prefill = if (it.settings.rememberCredentials && cred != null) cred else null
        it.copy(
            login = LoginState(
                open = true,
                studentId = prefill?.studentId ?: it.settings.lastStudentId,
                password = prefill?.password.orEmpty(),
                rememberCredentials = it.settings.rememberCredentials,
                postLogin = action,
            ),
        )
    }

    /** 凭据文件读入后的内存快照更新 */
    fun setSavedCredentials(c: dev.chronotable.core.store.SavedCredentials?) =
        update { if (it.savedCredentials == c) it else it.copy(savedCredentials = c) }

    // ------------------------------------------------------------ 考试
    fun addExam(exam: dev.chronotable.core.model.Exam) =
        update { it.copy(exams = (it.exams + exam).sortedBy { e -> e.start }) }

    fun addExams(newExams: List<dev.chronotable.core.model.Exam>) =
        update { it.copy(exams = (it.exams + newExams).sortedBy { e -> e.start }) }

    fun removeExam(id: Long) = update { it.copy(exams = it.exams.filterNot { e -> e.id == id }) }

    fun setExams(exams: List<dev.chronotable.core.model.Exam>) = update { it.copy(exams = exams) }

    /** 教务导入 / 刷新流程状态的整批提交 */
    fun setExamImport(state: ExamImportState) = update { it.copy(examImport = state) }

    fun closeLogin() = update { if (!it.login.open) it else it.copy(login = it.login.copy(open = false)) }

    fun backToCredentials() = update {
        it.copy(login = it.login.copy(phase = LoginPhase.Credentials, webUrl = ""))
    }

    fun updateLogin(block: (LoginState) -> LoginState) = update { it.copy(login = block(it.login)) }

    // ------------------------------------------------------------ 设置

    /** 状态立即生效；写盘在后台串行进行，主线程不碰文件 */
    fun saveSettings(next: Settings): Settings {
        update { it.copy(settings = next) }
        repo.saveSettings(next)
        return next
    }

    fun saveTimetable(t: Timetable?) {
        update { it.copy(timetable = t) }
        if (t == null) repo.clearTimetable() else repo.saveTimetable(t)
    }

    /**
     * 新学期导入后的收尾（B-04）。
     *
     * 学期 id 变了 → 旧的手动开学日期自动作废，并告诉用户"已按教务系统更新"。
     * 不做这一步的话，用户上学期校准过的日期会一直生效，新学期整学期错位。
     *
     * @return true = 检测到学期变化，override 已被忽略
     */
    fun onTimetableImported(t: Timetable): Boolean {
        val before = current
        val prevTerm = before.timetable?.semester?.id.orEmpty()
        val newTerm = t.semester.id
        val staleOverride = before.settings.firstMondayOverride.isNotBlank() &&
            prevTerm.isNotBlank() && newTerm.isNotBlank() && prevTerm != newTerm
        update { s ->
            s.copy(
                timetable = t,
                settings = if (staleOverride) {
                    s.settings.copy(firstMondayOverride = "", firstMondayTermId = "")
                } else {
                    s.settings
                },
            )
        }
        repo.saveTimetable(t)
        if (staleOverride) {
            val cleared = current.settings
            repo.saveSettings(cleared)
        }
        return staleOverride
    }

    /** 清掉"手动开学日期"，回到跟随教务快照 */
    fun clearFirstMondayOverride(): Settings {
        val next = current.settings.copy(firstMondayOverride = "", firstMondayTermId = "")
        return saveSettings(next)
    }

    /** 切换校区后重算作息表（不动课程本身，只改每节的时刻） */
    fun rebuildSlots(): dev.chronotable.core.model.Campus {
        val campus = dev.chronotable.core.model.Campus.of(current.settings.campus)
        current.timetable?.let { saveTimetable(it.copy(slots = dev.chronotable.core.model.BellSlot.forCampus(campus))) }
        return campus
    }

    /** 保存 Cookie（登录后立即落盘，重启应用仍能更新课表） */
    fun saveCookies(byHost: Map<String, Map<String, String>>) {
        repo.saveCookies(byHost)
    }

    // ------------------------------------------------------------ 诊断

    /**
     * 诊断日志写入频率很低（一次抓取十几行），但原来每行一次 `copy`，
     * 30 行就是 30 次全局状态提交、30 次可能的重组。现在整批一次提交。
     */
    fun addTrace(line: String) = update {
        if (it.diagnostics.trace.size >= 40) it
        else it.copy(diagnostics = it.diagnostics.copy(trace = it.diagnostics.trace + line))
    }

    fun replaceTrace(lines: List<String>) = update {
        val same = it.diagnostics.trace == lines
        if (same) it else it.copy(diagnostics = it.diagnostics.copy(trace = lines.takeLast(40)))
    }

    fun setSessionSource(text: String) = update {
        if (it.diagnostics.sessionSource == text) it
        else it.copy(diagnostics = it.diagnostics.copy(sessionSource = text))
    }

    fun setFetchLog(lines: List<String>) = update {
        it.copy(diagnostics = it.diagnostics.copy(fetchLog = lines))
    }

    // ------------------------------------------------------------ 维护

    suspend fun clearAll(onCookiesClear: () -> Unit) {
        onCookiesClear()
        repo.clearAll()
        setState(UiState(booting = false, clock = Clock.tick(), settings = Settings()))
    }

    /** 后台预热：把按周索引在 IO 线程先建好，切周时只需查表 */
    fun warmUp() {
        val t = current.timetable ?: return
        scope.launch(AppDispatchers.compute) {
            runCatching { t.index.onWeek(current.scheduleView.week) }
        }
    }
}