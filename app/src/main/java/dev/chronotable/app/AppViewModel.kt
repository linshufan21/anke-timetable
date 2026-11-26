package dev.chronotable.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.chronotable.app.login.LoginUseCase
import dev.chronotable.app.login.TimetableImportUseCase
import dev.chronotable.app.state.LoginPhase
import dev.chronotable.app.state.StateStore
import dev.chronotable.app.state.Tab
import dev.chronotable.app.state.UiState
import dev.chronotable.BuildConfig
import dev.chronotable.core.async.AppDispatchers
import dev.chronotable.core.async.AppScope
import dev.chronotable.core.model.Course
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

    // —— 状态层
    private val store = StateStore(repo, AppScope.scope)
    val state: StateFlow<UiState> = store.state

    /** 一次性事件（提示文案），防止重组重复触发 */
    private val _events = Channel<String>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    // —— 用例
    private val importer = TimetableImportUseCase(store, fetcher, viewModelScope) { _events.trySend(it) }
    private val login = LoginUseCase(store, http, importer)

    init {
        // 冷启动：IO 线程一次读完三份文件 → 提交数据 → 预热索引 → 开始走时钟
        viewModelScope.launch {
            val cookies = store.bootstrap()
            http.importCookies(cookies)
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

    /** WebView 登录完成，交出 Cookie */
    fun finishWebLogin(cookies: List<WebCookies.Entry>) = login.onCookies(cookies)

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
            runCatching { java.io.File(filesDir, "last_script.js").delete() }
        }
    }

    fun refreshWeek() = store.refreshClock()

    /** 当前是否正在抓取（刷新按钮据此显示进度） */
    fun isFetching(): Boolean = store.current.login.phase == LoginPhase.Fetching
}