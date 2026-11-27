package dev.chronotable.core.net

import dev.chronotable.core.model.Exam
import dev.chronotable.core.model.ExamBatch
import dev.chronotable.core.parse.ExamEamsParser

/**
 * 学生考试安排抓取 —— **与课表相同的「入口页 → 数据页」两步法**。
 *
 * 课表：GET `courseTableForStd.action` 拿 `ids` / `semester.id` → GET 数据页。
 * 考试：GET `stdExamTable.action` 拿「考试批次 / 类型」下拉与学期参数 → GET `stdExamTable!examTable.action?...`。
 *
 * 用户实测：**期中考试批次没有信息，只有期末考试有信息**，页面上可以切换显示内容。
 * 写死 `examBatch.id=862` 会正好落在没数据的那一档；现在从入口页解析候选，
 * 优先选择带「期末」字样的批次。入口页本身若已包含考试表格，则直接采用，
 * 少发一次请求（更接近真人、也降低对学校服务器的压力）。
 *
 * ## 安全约束（用户明确要求：模拟真人、不要导致 IP 被封禁）
 *  - 一次动作**最多 2 次 GET**（入口页 + 数据页），与课表抓取一致；
 *  - 不重试、不并发、不枚举/扫描任何 ID，只请求页面明确给出的候选；
 *  - 会话失效只识别 302 → 统一身份认证，交给登录向导，不反复探测；
 *  - 刷新在 UI 层有 30 秒节流，且不进页面自动刷新。
 */
class ExamFetcher(
    private val http: SchoolHttp,
    private val onlineCheck: (() -> Boolean)? = null,
    /** 调试用：把原始响应交给调用方落盘（release 不传） */
    private val rawSink: ((String, String) -> Unit)? = null,
) {

    /** 用户手动选定的批次（切换显示内容时设置）；null = 由入口页自动挑选期末 */
    @Volatile
    private var requestedBatch: ExamBatch? = null

    fun setRequestedBatch(batch: ExamBatch?) {
        requestedBatch = batch
    }

    data class Result(
        val exams: List<Exam>,
        val unparsed: List<String>,
        /** 页面上可切换的批次/类型候选（含名称），供界面手动切换 */
        val batches: List<ExamBatch>,
        /** 本次实际采用的批次 */
        val selectedBatch: ExamBatch?,
        val semesterId: String,
        val diagnostics: List<String>,
        val warnings: List<String>,
        /** 结构诊断（表格数、各表表头），真机排查页面结构时用 */
        val structure: List<String>,
    )

    /**
     * 最近一次抓取的**完整过程日志**。
     *
     * 1.2.1 的失败分支只把异常标题塞进诊断，结果诊断页里全是
     * 「异常: 学校服务器返回错误」，看不到 URL 与 HTTP 状态码，无法定位。
     * 成功或失败都在这里留一份，交给 ExamImportUseCase 展示。
     */
    @Volatile
    var lastDiagnostics: List<String> = emptyList()
        private set

    fun fetch(): Result {
        val log = ArrayList<String>(10)
        return try {
            val result = fetchInternal(log)
            lastDiagnostics = log.toList()
            result
        } catch (e: Throwable) {
            lastDiagnostics = log.toList()
            throw e
        }
    }

    private fun fetchInternal(log: MutableList<String>): Result {
        if (onlineCheck != null && !onlineCheck()) throw FetchError.Offline()

        // —— 1. 入口页：拿批次 / 学期参数（课表的 courseTableForStd.action 同理）
        // 少数 EAMS 部署没有独立入口页（404），此时退回直接用默认批次请求数据页，
        // 不让「入口页不存在」变成阻塞性失败。
        val entryHtml = runCatching { getPage(AhstuEndpoints.EXAM_ENTRY, log, "入口页") }
            .getOrElse { e ->
                if (e is FetchError.NotFound) {
                    log += "入口页不存在（404），改用默认批次直接请求数据页"
                    ""
                } else throw e
            }
        log += "入口页 ${entryHtml.length} 字节"
        rawSink?.invoke("exam_entry.html", entryHtml)
        if (looksLikeLoginPage(entryHtml)) throw FetchError.NotLoggedIn("（入口页返回了登录页内容）")

        val candidates = ExamEamsParser.parseBatches(entryHtml)
        log += "入口页候选批次 ${candidates.size} 个" +
            if (candidates.isNotEmpty()) "：" + candidates.joinToString(" / ") { "${it.id}${if (it.label.isBlank()) "" else "(${it.label})"}" } else ""

        // 入口页可能自身就带着当前批次的考试表格：先试着解析，能解析到就直接采用（少一次请求）
        val entryParsed = ExamEamsParser.parse(entryHtml)
        val semesterId = Regex("""semester\.id[=:]\s*["']?(\d+)""").find(entryHtml)?.groupValues?.get(1).orEmpty()
        // 每次 fetch 开始时锁定本次请求，避免并发/中途切换造成状态漂移。
        // 自愈：1.2.1 曾把平台通行的 examType.id=1..4 当作界面兜底选项直接请求，
        // 但本校接口只认 examBatch.id，导致点「期末考试」就 HTTP 500。
        // 凡页面候选里没出现过的 examType 参数，一律忽略并回退到真实批次。
        val manual = requestedBatch?.takeIf { b ->
            b.param == "examBatch.id" || candidates.any { it.param == b.param && it.id == b.id }
        }
        if (requestedBatch != null && manual == null) {
            log += "忽略页面未提供的批次参数 ${requestedBatch!!.param}=${requestedBatch!!.id}（避免 HTTP 500）"
        }
        val chosen = manual
            ?: candidates.firstOrNull { it.isFinal }
            ?: candidates.firstOrNull()
            ?: ExamBatch("examBatch.id", AhstuEndpoints.DEFAULT_EXAM_BATCH_ID, "")
        log += (if (manual != null) "手动选定批次 " else "自动选定批次 ") +
            "${chosen.id}${if (chosen.label.isBlank()) "" else "(${chosen.label})"}" +
            if (semesterId.isBlank()) "" else "，semester.id=$semesterId"

        // 只要入口页给出了可切换批次，就必须按选定批次再请求一次数据页：
        // 入口页默认显示的那档（如期中考试）可能恰好没有数据，不能拿来当结果。
        // 仅当页面根本没有批次切换、且入口页自己就带考试数据时，才跳过第二次请求。
        val needDataPage = candidates.isNotEmpty() || manual != null || entryParsed.exams.isEmpty()
        val parsed = if (needDataPage) {
            val dataUrl = AhstuEndpoints.examTableUrl(chosen, semesterId)
            val dataHtml = getPage(dataUrl, log, "数据页")
            log += "数据页 ${dataHtml.length} 字节"
            rawSink?.invoke("exam_data.html", dataHtml)
            val p = ExamEamsParser.parse(dataHtml)
            // 数据页里也可能带着更完整的批次下拉
            val more = ExamEamsParser.parseBatches(dataHtml)
            val merged = (candidates + more).distinctBy { it.param + "=" + it.id }
                .sortedWith(compareByDescending<ExamBatch> { it.isFinal }.thenBy { it.id })
            p.copy(
                warnings = p.warnings + if (merged.size > candidates.size) listOf("数据页补充了 ${merged.size - candidates.size} 个批次候选") else emptyList(),
            ) to merged
        } else {
            log += "入口页已含考试数据，跳过数据页请求"
            entryParsed to candidates
        }
        val result = parsed.first
        val allBatches = parsed.second

        log += "识别 ${result.exams.size} 场，未识别 ${result.unparsed.size} 行"
        val warnings = result.warnings.toMutableList()
        if (result.exams.isEmpty()) {
            warnings += "没有识别到考试安排，原有数据未改动"
            if (allBatches.size > 1) {
                warnings += "当前批次可能未发布（如期中考试），可在下方切换到其他批次"
            }
        }
        return Result(
            exams = result.exams,
            unparsed = result.unparsed,
            batches = allBatches,
            selectedBatch = chosen,
            semesterId = semesterId,
            diagnostics = log + result.diagnostics,
            warnings = warnings,
            structure = result.diagnostics,
        )
    }

    /** 单次 GET：统一处理登录跳转与错误码，响应体即返回（最多一次重定向跟随） */
    private fun getPage(url: String, log: MutableList<String>, label: String): String {
        val resp = try {
            http.get(url, follow = false, referer = AhstuEndpoints.EAMS + "/")
        } catch (e: Exception) {
            throw FetchError.Network("$label 请求失败：${e.message}")
        }
        log += "$label GET " + redact(url) + " → HTTP ${resp.code}" +
            (resp.location?.let { " → ${redact(it)}" } ?: "")
        if (resp.redirectsToLogin) {
            throw FetchError.NotLoggedIn("（$label 被重定向到统一身份认证，需重新登录一次）")
        }
        if (resp.code >= 500) throw FetchError.Server(resp.code)
        when (resp.code) {
            401, 403 -> throw FetchError.Forbidden(resp.code)
            404 -> throw FetchError.NotFound(resp.code)
        }
        return if (resp.isRedirect) {
            val next = http.resolve(url, resp.location.orEmpty())
            try {
                http.get(next, referer = url).body
            } catch (e: Exception) {
                throw FetchError.Network("$label 跟随重定向失败：${e.message}")
            }
        } else {
            resp.body
        }
    }

    private fun looksLikeLoginPage(html: String): Boolean =
        (html.contains("统一身份认证") || html.contains("账号登录")) &&
            !html.contains("stdExamTable") && !html.contains("examBatch")

    /** 诊断日志只留 host + path，query 一律打码（避免 service / ticket 外泄） */
    private fun redact(url: String): String = runCatching {
        val u = java.net.URI(url)
        val host = u.host ?: return url.take(80)
        val path = u.path.orEmpty().take(60)
        if (u.query != null) "$host$path?…" else "$host$path"
    }.getOrDefault(url.take(80))
}
