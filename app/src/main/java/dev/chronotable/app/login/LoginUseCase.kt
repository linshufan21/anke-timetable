package dev.chronotable.app.login

import dev.chronotable.app.state.LoginPhase
import dev.chronotable.app.state.PostLoginAction
import dev.chronotable.app.state.StateStore
import dev.chronotable.core.net.AhstuEndpoints
import dev.chronotable.core.net.SchoolHttp
import dev.chronotable.core.net.WebCookies

/**
 * 登录用例（应用层编排，不含 UI）。
 *
 * 流程被刻意拆成两段，因为中间**必须由用户完成滑块验证**：
 * ```
 *  1. submit()       本应用只把学号密码传给内嵌网页，由学校页面自己完成加密与提交；
 *                    绝不直接 POST 认证接口，也不识别/绕过验证码。
 *  2. onCookies()    WebView 判定已回到教务系统后，取 Cookie 交给网络层，
 *                    然后交给 [TimetableImportUseCase] 抓课表。
 * ```
 */
class LoginUseCase(
    private val store: StateStore,
    private val http: SchoolHttp,
    private val importer: TimetableImportUseCase,
    /** 会话失效发生在考试页时，滑块完成后续做考试导入而非课表 */
    private val examImporter: ExamImportUseCase,
) {

    /** 第一步：打开学校登录页 */
    fun submit() {
        val s = store.current
        if (!s.login.canSubmit) return
        store.saveSettings(s.settings.copy(lastStudentId = s.login.studentId))
        store.updateLogin {
            it.copy(
                phase = LoginPhase.Verify,
                webUrl = AhstuEndpoints.casLoginUrl(),
                hint = "正在打开学校登录页…",
                message = "",
            )
        }
    }

    /** 网页里的一行进度提示。只在"验证中"阶段接受，避免迟到的回调把表单提示改掉 */
    fun setHint(text: String) = store.updateLogin {
        if (it.phase == LoginPhase.Verify) it.copy(hint = text) else it
    }

    /**
     * WebView 的导航轨迹：整批替换而不是逐行追加 ——
     * 网页会连续跳转十几次，逐行提交状态等于让界面重组十几次。
     */
    fun onTrace(lines: List<String>) = store.replaceTrace(lines)

    /** 第二步：WebView 里已经完成登录，拿到 Cookie 后开始抓课表 */
    fun onCookies(cookies: List<WebCookies.Entry>) {
        if (cookies.isEmpty()) {
            store.updateLogin {
                it.copy(
                    phase = LoginPhase.Failed,
                    message = "没有拿到登录凭证。可能是登录没有真正完成，或学校页面还没跳回教务系统。",
                )
            }
            return
        }
        val byHost = WebCookies.byHost(cookies)
        http.importCookies(byHost)
        store.setSessionSource(WebCookies.describe(cookies) + " ← " + WebCookies.lastSource)
        // 立即落盘，换进程 / 重启后仍可继续更新课表
        store.saveCookies(byHost)
        // 会话失效可能发生在考试页：按 postLogin 决定登录后抓课表还是续做考试导入。
        // 两种路径都不需要用户再点一次按钮。
        if (store.current.login.postLogin == PostLoginAction.Exam) {
            val preview = store.current.examImport.previewRequested
            store.updateLogin {
                it.copy(phase = LoginPhase.Fetching, webUrl = "", hint = "正在读取考试安排…", message = "")
            }
            if (!examImporter.start(preview)) {
                store.updateLogin {
                    it.copy(phase = LoginPhase.Failed, message = "导入正在进行中", hint = "请等待当前这一次结束。")
                }
            }
        } else {
            store.updateLogin {
                it.copy(phase = LoginPhase.Fetching, webUrl = "", hint = "正在读取你的课表…", message = "")
            }
            if (!importer.start()) {
                store.updateLogin {
                    it.copy(phase = LoginPhase.Failed, message = "导入正在进行中", hint = "请等待当前这一次结束。")
                }
            }
        }
    }

    /** 失败后重试：只重抓，不重新登录；考试链路的失败面板也走这里 */
    fun retry() {
        val forExam = store.current.login.postLogin == PostLoginAction.Exam
        val running = if (forExam) examImporter.isRunning else importer.isRunning
        // 正在跑就别再置 Fetching：start() 发现已有任务会直接返回，
        // 界面就会停在"正在读取"而实际没有任何请求（B-06 的卡死来源）
        if (running) {
            store.updateLogin { it.copy(hint = if (forExam) "正在读取考试安排…" else "正在读取你的课表…") }
            return
        }
        store.updateLogin {
            it.copy(
                phase = LoginPhase.Fetching,
                message = "",
                hint = if (forExam) "正在读取考试安排…" else "正在读取你的课表…",
            )
        }
        val started = if (forExam) {
            examImporter.start(store.current.examImport.previewRequested)
        } else {
            importer.start()
        }
        if (!started) {
            // 极端竞态兜底：start() 没真的启动就回滚，绝不把界面留在 Fetching
            store.updateLogin {
                it.copy(phase = LoginPhase.Failed, message = "没能开始导入", hint = "请稍后重试，或重新登录。")
            }
        }
    }

    /** 离开登录流程：中断正在进行的抓取（课表与考试两条链路都停） */
    fun abort() {
        importer.cancel()
        examImporter.cancel()
    }
}