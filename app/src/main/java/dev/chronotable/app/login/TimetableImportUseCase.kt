package dev.chronotable.app.login

import dev.chronotable.app.state.LoginPhase
import dev.chronotable.app.state.StateStore
import dev.chronotable.app.state.Tab
import dev.chronotable.core.async.AppDispatchers
import dev.chronotable.core.async.SingleFlight
import dev.chronotable.core.model.Campus
import dev.chronotable.core.net.FetchError
import dev.chronotable.core.net.TimetableFetcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * 课表导入用例：调用网络层抓取 → 落盘 → 更新状态。
 *
 * ## 并发
 *
 *  - **同一时刻只抓一次**：连点"刷新"不会发两遍请求、不会两条日志互相覆盖；
 *  - **可取消**：[cancel] 会中断正在进行的那次；被取消的请求不会把 Failed 写进界面
 *    （用户已经关了弹层，再弹一个"失败"是惊吓）；
 *  - **旧结果不覆盖新结果**：每次运行有递增序号，只有"最近的这一次"有资格提交状态。
 *
 * ## 修复（B-06）
 *
 * 旧实现的两个竞态：
 *  1. `retry()` 先把 phase 改成 `Fetching`、再调 `start()`；而 `start()` 发现已有任务在跑
 *     就直接 return —— 界面停在"正在读取课表…"而实际没有任何任务，等于卡死。
 *     现在 `start()` 会**返回是否真的启动了**，调用方据此回滚 phase。
 *  2. `cancel()` 只 `running?.cancel()`，不递增 `seq`；被取消任务的 `finally`
 *     无法分辨"我是被取消的"还是"我被取消后紧接着又来了新的"。现在 `cancel()` 也递增序号。
 */
class TimetableImportUseCase(
    private val store: StateStore,
    private val fetcher: TimetableFetcher,
    private val scope: CoroutineScope,
    /** 一次性的提示文案出口（Snack / Toast），由 ViewModel 注入 */
    private val notify: (String) -> Unit,
) {

    private var running: Job? = null
    private var seq = 0

    /** 是否正在抓取（界面据此禁用"刷新"） */
    val isRunning: Boolean get() = running?.isActive == true

    /**
     * 启动一次抓取。已有任务在跑时**不重复发请求**。
     *
     * @return true = 本次真的发起了抓取；false = 已有任务在跑，本次被忽略
     *         （调用方必须据此回滚"正在加载"的界面状态，否则会卡在加载页）
     */
    fun start(): Boolean {
        if (running?.isActive == true) return false
        val mine = ++seq
        running = scope.launch {
            val job = coroutineContext.job
            val campus = Campus.of(store.current.settings.campus)
            val result = withContext(AppDispatchers.io) { runCatching { fetcher.fetch(campus) } }

            // 被更新的请求取代 / 用户取消 —— 两者都不许写界面
            if (!job.isActive) return@launch
            ensureActive()
            if (mine != seq) return@launch

            result.onSuccess { r ->
                // 新学期：旧的手动开学日期自动作废（B-04）
                val termChanged = store.onTimetableImported(r.timetable)
                store.setFetchLog(r.diagnostics)
                store.updateLogin { it.copy(phase = LoginPhase.Done, hint = "", message = "") }
                // 导入完成后**不要**把周次固定成具体数字：
                // 固定（pinnedWeek != null）意味着从此不再跟随时间线，
                // 下周打开应用还会停在导入那一周。这里回到"跟随今天"。
                store.unpinWeek()
                store.setTab(Tab.Schedule)
                // 关键修复：导入成功后必须关闭登录层。
                // AppRoot 以 login.open 决定是否渲染登录向导；此前只把 phase 改成 Done，
                // 却从未把 open 置 false，于是 LoginFlow 的 Done 兜底页
                // （"完成 / 正在打开课表…"）永久停留，用户只能杀进程重启才看得到课表。
                // 设计与注释都声称"由本用例直接关闭登录层"，实现里却漏了这一步。
                store.closeLogin()
                val distinct = r.timetable.courses.map { it.name }.distinct().size
                notify(
                    buildString {
                        append("已导入 $distinct 门课 · ${r.timetable.courses.size} 个时段")
                        if (termChanged) append("；检测到新学期，开学日期已按教务系统更新")
                    },
                )
            }.onFailure { e ->
                if (e is CancellationException) return@onFailure
                if (mine != seq) return@onFailure
                val (title, advice) = when (e) {
                    is FetchError -> e.userTitle to e.userAdvice
                    else -> "导入失败" to (e.message ?: "未知错误")
                }
                store.setFetchLog(
                    buildList {
                        add("异常类型: " + e::class.java.simpleName)
                        add("异常信息: " + (e.message ?: "-"))
                    },
                )
                store.updateLogin { it.copy(phase = LoginPhase.Failed, message = title, hint = advice) }
            }
        }
        return true
    }

    /** 取消正在进行的抓取（关闭登录弹层、退出登录流程时调用） */
    fun cancel() {
        seq++
        running?.cancel()
        running = null
    }
}