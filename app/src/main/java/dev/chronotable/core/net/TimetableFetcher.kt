package dev.chronotable.core.net

import dev.chronotable.core.SchoolCalendar
import dev.chronotable.core.model.BellSlot
import dev.chronotable.core.model.Campus
import dev.chronotable.core.model.Semester
import dev.chronotable.core.model.Timetable
import dev.chronotable.core.parse.AhstuParser
import dev.chronotable.core.parse.HtmlTableParser
import dev.chronotable.core.parse.SemesterInfo
import java.time.LocalDate

/** 学校接口地址集中定义，便于日后学校改版时一处修改 */
object AhstuEndpoints {
    const val EAMS = "https://jwxt.ahstu.edu.cn/eams"
    const val TABLE_ENTRY = "$EAMS/courseTableForStd.action"
    const val TABLE_DATA = "$EAMS/courseTableForStd!courseTable.action"
    const val SFZT = "https://sfzt.ahstu.edu.cn"
    const val CAS_LOGIN = "$SFZT/sso/login"

    /**
     * 学生考试安排页（用户提供、并经一次真人式 GET 确认存在的入口）。
     *
     * - 会话有效：返回 HTML 表格；
     * - 会话失效：302 到 `sfzt.ahstu.edu.cn/sso/login?service=…`（已实测），
     *   [SchoolHttp] 的 redirectsToLogin 会识别，走 [FetchError.NotLoggedIn]。
     *
     * ## 与课表同样的「入口页 → 数据页」两步法
     *
     * 课表先 GET `courseTableForStd.action` 拿 `ids` / `semester.id`，再请求数据页。
     * 考试页同理：先 GET [EXAM_ENTRY]（`stdExamTable.action`），从页面里读出
     * 「考试批次 / 考试类型」下拉与当前学期参数；再拼出 [EXAM_TABLE] 的请求。
     *
     * 用户实测：**期中考试批次没有信息，只有期末考试批次有数据**，页面上可切换。
     * 因此不能写死一个 `examBatch.id`；入口页给出的候选里优先选带「期末」字样的那一档。
     * 全程只请求页面明确给出的候选，绝不枚举/扫描 ID。
     */
    const val EXAM_ENTRY = "$EAMS/stdExamTable.action"
    const val EXAM_TABLE = "$EAMS/stdExamTable!examTable.action"
    const val DEFAULT_EXAM_BATCH_ID = "862"

    fun examTableUrl(batchId: String = DEFAULT_EXAM_BATCH_ID): String =
        "$EXAM_TABLE?examBatch.id=" + urlEncode(batchId)

    /**
     * 按入口页解析出的候选项拼 URL。
     *
     * **本校实测：`examBatch.id` 是必需参数。** 只传 `examType.id` 时 Struts action
     * 取不到考试批次，会直接返回 HTTP 500 —— 这正是 1.2.1 里点「期末考试 / 期中考试」
     * 报错、而默认抓取却能成功的原因。
     *
     * 因此无论用户切到哪个考试类型，都保留批次 ID；`examType.id` 只作为附加筛选条件，
     * 并且只有在教务页面明确给出该候选时才会出现（见 [dev.chronotable.core.net.ExamFetcher]）。
     */
    fun examTableUrl(batch: dev.chronotable.core.model.ExamBatch, semesterId: String = ""): String =
        buildString {
            append(EXAM_TABLE).append('?')
            append("examBatch.id=").append(
                urlEncode(if (batch.param == "examBatch.id") batch.id else DEFAULT_EXAM_BATCH_ID),
            )
            if (batch.param != "examBatch.id") append('&').append(batch.query())
            if (semesterId.isNotBlank()) append("&semester.id=").append(urlEncode(semesterId))
        }

    fun casLoginUrl(service: String = "$EAMS/login.action"): String =
        "$CAS_LOGIN?service=" + urlEncode(service)

    fun urlEncode(s: String): String =
        java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}

/** 抓取失败的原因，附「人话」说明与可执行的下一步 */
sealed class FetchError(val userTitle: String, val userAdvice: String) : Exception(userTitle) {

    class NotLoggedIn(detail: String) :
        FetchError("登录状态没有生效", "可能是验证码没有通过，或登录后又被退出了。请重新登录一次。$detail")

    class Network(detail: String) :
        FetchError("连不上学校服务器", "请检查手机网络（校园网 / 流量都行），或稍后再试。$detail")

    /** 无网络（连接前就判定，不需要等 12 秒超时） */
    class Offline :
        FetchError("当前没有网络", "请先打开移动数据或连接 Wi-Fi，然后再点重试。")

    class NoData(detail: String) :
        FetchError("页面里没有课表数据", "可能是这学期还没排课，或学校页面结构变了。$detail")

    /** 403 / 401：被 WAF 拦、会话被学校侧踢掉（H-04） */
    class Forbidden(code: Int) :
        FetchError(
            "学校服务器拒绝了这次访问",
            "HTTP $code。常见原因是登录已过期，或被校园网的安全网关拦截。" +
                "请重新登录一次；若仍然失败，用手机浏览器打开教务系统确认能否访问。",
        )

    /** 404：页面路径变了 / 该学期没有课表页（H-04） */
    class NotFound(code: Int) :
        FetchError(
            "没有找到课表页面",
            "HTTP $code。学校的教务系统地址可能已经变更，请稍后重试或反馈给我们。",
        )

    class Server(code: Int) :
        FetchError("学校服务器返回错误", "HTTP $code。通常是教务系统临时维护，请稍后重试。")

    /** 不属于上面任何一类的内部错误（H-04 + M-10）：明确告诉用户"这是我们的问题" */
    class Unknown(cause: Throwable) :
        FetchError(
            "导入时发生了内部错误",
            "这不是你的操作问题，请把「技术细节」里的内容反馈给我们。" +
                "（${cause::class.java.simpleName}: ${cause.message.orEmpty().take(80)}）",
        )
}

data class FetchResult(
    val timetable: Timetable,
    val semesterId: String,
    val diagnostics: List<String>,
    val warnings: List<String>,
)

/**
 * 课表抓取（只做浏览器会做的普通请求）：
 * 1. GET 课表入口页 → 若被重定向到统一身份认证，说明 Cookie 没生效；
 * 2. 从入口页取 `ids`（学生课表 id）与 `semester.id`；
 * 3. GET 课表数据页 → 提取课表脚本并解析。
 *
 * ## 并发
 *
 * 旧实现把诊断日志存在实例字段 `diag` 里：两个请求同时进来会互相 `clear()`，
 * 报错时贴出来的日志可能属于另一次请求。现在 [fetch] 把日志放在**局部变量**里，
 * 每次调用自带一份，实例本身完全无状态 —— 可以安全地被多处并发调用。
 */
class TimetableFetcher(
    private val http: SchoolHttp,
    /** 调试用：把原始课表脚本交出去落盘（release 不传） */
    private val rawSink: ((String) -> Unit)? = null,
    /** 网络是否可用（由平台注入，纯 Kotlin 层不依赖 Android）。null = 不预检 */
    private val onlineCheck: (() -> Boolean)? = null,
) {

    fun fetch(campus: Campus = Campus.FENGYANG): FetchResult {
        // 无网就别等了：旧实现要等到 12s 连接超时才给出"连不上"（H-03）
        if (onlineCheck != null && !onlineCheck()) throw FetchError.Offline()
        try {
            return fetchOnce(campus)
        } catch (e: FetchError.Network) {
            // 弱网降级：只对"网络类"错误重试一次（300ms 退避）。
            // 登录失效 / 服务器 5xx / 页面无数据 重试没有意义，只会多打一次学校服务器。
            if (onlineCheck != null && !onlineCheck()) throw FetchError.Offline()
            Thread.sleep(RETRY_BACKOFF_MS)
            return fetchOnce(campus)
        } catch (e: FetchError) {
            throw e
        } catch (e: java.io.IOException) {
            throw FetchError.Unknown(e)
        } catch (e: RuntimeException) {
            throw FetchError.Unknown(e)
        }
    }

    private fun fetchOnce(campus: Campus): FetchResult {
        val log = ArrayList<String>(12)

        // —— 1. 入口页
        val entry = try {
            http.get(AhstuEndpoints.TABLE_ENTRY, follow = false, referer = AhstuEndpoints.EAMS + "/")
        } catch (e: Exception) {
            throw FetchError.Network("入口页请求失败：${e.message}")
        }
        log += "入口页 HTTP ${entry.code}" + (entry.location?.let { " → $it" } ?: "")

        if (entry.redirectsToLogin) {
            val next = http.resolve(AhstuEndpoints.TABLE_ENTRY, entry.location.orEmpty())
            log += "被重定向到：${redact(next)}"
            throw FetchError.NotLoggedIn("（重定向到统一身份认证）")
        }
        if (entry.code >= 500) throw FetchError.Server(entry.code)
        when (entry.code) {
            401, 403 -> throw FetchError.Forbidden(entry.code)
            404 -> throw FetchError.NotFound(entry.code)
        }

        val entryHtml = if (entry.isRedirect) {
            val next = http.resolve(AhstuEndpoints.TABLE_ENTRY, entry.location ?: "")
            try {
                http.get(next, referer = AhstuEndpoints.TABLE_ENTRY).body
            } catch (e: Exception) {
                throw FetchError.Network("跟随重定向失败：${e.message}")
            }
        } else {
            entry.body
        }
        if (looksLikeLoginPage(entryHtml)) {
            log += "入口页内容像登录页（含「统一身份认证」字样）"
            throw FetchError.NotLoggedIn("（入口页返回了登录页）")
        }

        // —— 2. 解析参数
        val ids = IDS_RE.find(entryHtml)?.groupValues?.get(1)
        val semesterId = SEMESTER_JS_RE.find(entryHtml)?.groupValues?.get(1)
            ?: SEMESTER_VALUE_RE.findAll(entryHtml).lastOrNull()?.groupValues?.get(1)
        val firstMondayFromPage = SemesterInfo.firstMonday(entryHtml)
        log += "ids=${ids ?: "未找到"}, semester.id=${semesterId ?: "未找到"}, 页面开学日期=${firstMondayFromPage.ifBlank { "无" }}"

        // —— 3. 数据页
        val url = buildString {
            append(AhstuEndpoints.TABLE_DATA)
            append("?setting.kind=std&ignoreHead=1")
            semesterId?.let { append("&semester.id=").append(it) }
            ids?.let { append("&ids=").append(it) }
        }
        val page = try {
            http.get(url, follow = false, referer = AhstuEndpoints.TABLE_ENTRY)
        } catch (e: Exception) {
            throw FetchError.Network("课表页请求失败：${e.message}")
        }
        log += "课表页 HTTP ${page.code}, ${page.body.length} 字节"
        if (page.redirectsToLogin) throw FetchError.NotLoggedIn("（课表页重定向到登录）")
        if (page.code >= 500) throw FetchError.Server(page.code)
        // 4xx 以前会被当成 HTML 继续解析，最终以"这学期没排课"呈现给用户 ——
        // 用户看到的是错误结论，实际是"被拦截 / 地址变了"（H-04）
        when (page.code) {
            401, 403 -> throw FetchError.Forbidden(page.code)
            404 -> throw FetchError.NotFound(page.code)
        }
        if (page.body.isBlank()) throw FetchError.NoData("（响应为空）")

        val script = AhstuParser.extractScript(page.body)
            ?: throw FetchError.NoData("（没找到 div#ExportA 里的课表脚本）")
        rawSink?.invoke(script)
        log += "课表脚本 ${script.length} 字符"

        // —— 4. 解析：优先级 1 是网页表格（与用户肉眼看到的一致）
        val today = LocalDate.now()
        val semesterName = SemesterInfo.name(page.body)
        val fromTable = HtmlTableParser.parse(
            html = page.body,
            semesterName = semesterName,
            firstMonday = SemesterInfo.firstMonday(page.body),
            campus = campus,
        )
        if (fromTable.timetable != null) {
            log += "表格通道: ${fromTable.debug.entries.joinToString(", ") { "${it.key}=${it.value}" }}"
            val fm = fromTable.timetable.semester.startDate
                ?: SchoolCalendar.matchByName(fromTable.timetable.semester.name)?.firstMonday
                ?: SchoolCalendar.currentTerm(today)?.firstMonday
            return FetchResult(
                timetable = fromTable.timetable.copy(
                    semester = fromTable.timetable.semester.copy(
                        id = semesterId.orEmpty(),
                        firstMonday = fm?.toString().orEmpty(),
                    ),
                ),
                semesterId = semesterId.orEmpty(),
                diagnostics = log,
                warnings = fromTable.warnings,
            )
        }
        log += "表格通道未命中：${fromTable.warnings.joinToString("；").take(80)}"

        // —— 优先级 2：脚本通道（兜底）
        val parsed = AhstuParser.parse(script, semesterName, today)
        val raw = parsed.timetable ?: throw FetchError.NoData(
            "（" + parsed.debug.entries.joinToString("；") { "${it.key}=${it.value}" } + "）",
        )
        log += "解析出 ${raw.courses.size} 个时段 · ${parsed.debug.entries.joinToString(", ") { "${it.key}=${it.value}" }}"

        // —— 5. 学期与开学日期
        val term = SchoolCalendar.matchByName(raw.semester.name.ifBlank { semesterName })
            ?: SchoolCalendar.currentTerm(today)
        val firstMonday = localDateOrNull(firstMondayFromPage)
            ?: term?.firstMonday
            ?: raw.semester.startDate
        log += "学期=${term?.id ?: "未知"}, 第1周周一=${firstMonday ?: "未知"}"

        val timetable = raw.copy(
            semester = Semester(
                name = raw.semester.name.ifBlank { semesterName.ifBlank { term?.label ?: "" } },
                firstMonday = firstMonday?.toString().orEmpty(),
                id = semesterId.orEmpty(),
            ),
            slots = BellSlot.forCampus(campus),
            source = "教务系统",
        )
        return FetchResult(
            timetable = timetable,
            semesterId = semesterId.orEmpty(),
            diagnostics = log,
            warnings = parsed.warnings,
        )
    }

    /** 只探测在线状态，不产生任何副作用 */
    fun probe(): ProbeResult = try {
        val r = http.get(AhstuEndpoints.TABLE_ENTRY, follow = false)
        when {
            r.redirectsToLogin -> ProbeResult.Online(needLogin = true)
            r.code in 200..299 -> ProbeResult.Online(needLogin = false)
            else -> ProbeResult.Offline("HTTP ${r.code}")
        }
    } catch (e: Exception) {
        ProbeResult.Offline(e.message ?: "无法连接")
    }

    private fun looksLikeLoginPage(html: String): Boolean =
        (html.contains("统一身份认证") || html.contains("账号登录")) && !html.contains("TaskActivity")

    /**
     * 诊断日志用的 URL 脱敏（M-10）。
     *
     * 原先直接把重定向目标打进日志：`?code=xxx&ticket=yyy` 这类 OAuth 参数会原样落到
     * 诊断面板、剪贴板，日后若上报就是凭据泄漏。这里只保留 host + path。
     */
    private fun redact(url: String): String = runCatching {
        val u = java.net.URI(url)
        val host = u.host ?: return url.take(80)
        val path = u.path.orEmpty().take(60)
        if (u.query != null) "$host$path?…" else "$host$path"
    }.getOrDefault(url.take(80))

    private fun localDateOrNull(raw: String): LocalDate? =
        raw.takeIf { it.isNotBlank() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    private companion object {
        const val RETRY_BACKOFF_MS = 300L
        val IDS_RE = Regex("""addInput\s*\(\s*form\s*,\s*"ids"\s*,\s*"(\d+)"""")
        val SEMESTER_JS_RE = Regex("""semester\s*Id\s*[:=]\s*"?(\d+)""")
        val SEMESTER_VALUE_RE = Regex("""value\s*:\s*"(\d{4,})"""")
    }
}

sealed class ProbeResult {
    data class Online(val needLogin: Boolean) : ProbeResult()
    data class Offline(val detail: String) : ProbeResult()
}