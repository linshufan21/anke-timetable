package dev.chronotable.app.login

import dev.chronotable.app.state.ExamImportPhase
import dev.chronotable.app.state.ExamImportState
import dev.chronotable.app.state.LoginPhase
import dev.chronotable.app.state.StateStore
import dev.chronotable.core.async.AppDispatchers
import dev.chronotable.core.domain.ExamMerge
import dev.chronotable.core.model.Exam
import dev.chronotable.core.model.ExamBatch
import dev.chronotable.core.net.ExamFetcher
import dev.chronotable.core.net.FetchError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * 教务考试导入用例：抓取 → （教务导入时）预览 → 确认 → 合并落盘。
 *
 * 并发模型与 [TimetableImportUseCase] 一致：单飞、可取消、序号防旧结果覆盖。
 * 批次切换（期中 / 期末 / 补考）只由用户在界面上点选触发，不自动遍历，
 * 每次动作最多两次 GET（见 [ExamFetcher]）。
 */
class ExamImportUseCase(
    private val store: StateStore,
    private val fetcher: ExamFetcher,
    private val scope: CoroutineScope,
    private val notify: (String) -> Unit,
    /** 落盘出口（ViewModel 注入 Repo.saveExams） */
    private val persist: (List<Exam>) -> Unit,
) {

    private var running: Job? = null
    private var seq = 0

    val isRunning: Boolean get() = running?.isActive == true

    /**
     * @param preview true = 教务导入（先预览再确认）；false = 刷新（直接合并）
     * @param batch 用户手动指定的批次；null = 保留上次选择 / 由入口页自动挑选期末
     * @return true = 真的发起了抓取；false = 已有任务在跑
     */
    fun start(preview: Boolean, batch: ExamBatch? = null): Boolean {
        if (running?.isActive == true) return false
        val mine = ++seq
        val previous = store.current.examImport
        val pinned = batch ?: previous.pinnedBatch
        fetcher.setRequestedBatch(pinned)
        store.setExamImport(
            previous.copy(
                phase = ExamImportPhase.Fetching,
                previewRequested = preview,
                message = "",
                advice = "",
                pinnedBatch = pinned,
                // 每次动作重新记，避免把上一轮的异常行一条条堆到诊断页里
                diagnostics = emptyList(),
            ),
        )
        running = scope.launch {
            val job = coroutineContext.job
            val result = withContext(AppDispatchers.io) { runCatching { fetcher.fetch() } }
            if (!job.isActive) return@launch
            ensureActive()
            if (mine != seq) return@launch

            result.onSuccess { r ->
                store.setFetchLog(r.diagnostics)
                val base = ExamImportState(
                    batches = r.batches,
                    selectedBatch = r.selectedBatch,
                    pinnedBatch = pinned,
                    diagnostics = r.diagnostics,
                    previewRequested = preview,
                )
                if (r.exams.isEmpty()) {
                    // 解析失败 / 学校页面改版 / 落在没发布的那档：绝不删除已有考试
                    store.closeLogin()
                    store.setExamImport(
                        base.copy(
                            phase = ExamImportPhase.Failed,
                            message = "没有识别到考试安排",
                            advice = buildString {
                                append("原有考试未改动。当前批次")
                                append(r.selectedBatch?.let { "「${it.label.ifBlank { it.id }}」" } ?: "（默认）")
                                append("可能尚未发布（例如期中考试），可切换到「期末考试」再试；")
                                append("也可以先用「添加考试」手工录入。")
                            },
                        ),
                    )
                    // 页面上不再常驻失败文案，改用轻提示反馈（MainActivity 收集 events → Toast）
                    notify("没有识别到考试安排，原有考试未改动")
                    if (r.unparsed.isNotEmpty()) notify("有 ${r.unparsed.size} 行未能识别")
                    return@onSuccess
                }
                if (preview) {
                    store.closeLogin()
                    store.setExamImport(
                        base.copy(
                            phase = ExamImportPhase.Preview,
                            drafts = r.exams,
                            unparsed = r.unparsed,
                        ),
                    )
                } else {
                    applyMerge(r.exams, base)
                }
            }.onFailure { e ->
                if (e is CancellationException) return@onFailure
                if (mine != seq) return@onFailure
                val (title, advice) = when (e) {
                    is FetchError -> e.userTitle to e.userAdvice
                    else -> "导入失败" to (e.message ?: "未知错误")
                }
                // 完整过程日志（含每次 GET 的 HTTP 状态码、候选批次、表格诊断），
                // 而不是只显示一行「异常: 学校服务器返回错误」。
                val failLines = fetcher.lastDiagnostics + listOf(
                    "异常类型: " + e::class.java.simpleName,
                    "异常信息: " + (e.message ?: "-"),
                    "处理建议: " + advice.take(120),
                )
                store.setFetchLog(failLines)
                if (store.current.login.open) {
                    store.updateLogin { it.copy(phase = LoginPhase.Failed, message = title, hint = advice) }
                }
                store.setExamImport(
                    store.current.examImport.copy(
                        phase = ExamImportPhase.Failed,
                        message = title,
                        advice = advice,
                        previewRequested = preview,
                        diagnostics = failLines,
                    ),
                )
                notify("$title，已有考试未改动")
            }
        }
        return true
    }

    /** 用户在预览浮层点「确认导入」 */
    fun confirm() {
        val drafts = store.current.examImport.drafts
        if (drafts.isEmpty()) return
        applyMerge(drafts, ExamImportState())
    }

    private fun applyMerge(fetched: List<Exam>, next: ExamImportState) {
        val result = ExamMerge.merge(store.current.exams, fetched)
        store.setExams(result.exams)
        persist(result.exams)
        store.setExamImport(next)
        store.closeLogin()
        notify(
            buildString {
                append("已更新 ${result.added + result.updated} 场考试")
                if (result.added > 0) append("（新增 ${result.added}）")
                if (result.keptManual > 0) append(" · 保留 ${result.keptManual} 场手工记录")
            },
        )
    }

    /** 取消抓取并清掉流程状态（关闭登录向导 / 放弃预览） */
    fun cancel() {
        seq++
        running?.cancel()
        running = null
        store.setExamImport(
            store.current.examImport.copy(
                phase = ExamImportPhase.Idle,
                drafts = emptyList(),
                unparsed = emptyList(),
                message = "",
                advice = "",
            ),
        )
    }
}
