package dev.chronotable.core.model

/**
 * 教务考试页里一个「可切换的显示内容」。
 *
 * 用户实测：期中考试批次没有信息，只有期末考试批次有数据；页面上可以切换。
 * 不同 EAMS 部署用不同参数表达这个切换：
 *  - 本校用户提供的是 `examBatch.id=862`；
 *  - 平台通行做法还有 `examType.id=1`（1 期末 / 2 期中 / 3 补考 / 4 缓考）。
 *
 * 这里把候选统一成「参数名 + 值 + 显示名」，由入口页解析得到，
 * 绝不猜测或遍历 ID（避免给学校服务器制造异常流量、导致 IP 被封禁）。
 */
data class ExamBatch(
    /** 参数名：`examBatch.id` / `examType.id` */
    val param: String,
    /** 参数值，如 "862" */
    val id: String,
    /** 页面上的显示名，如 "2025-2026-1 期末考试" */
    val label: String,
) {
    /** 是否像「期末考试」——自动导入时优先选它 */
    val isFinal: Boolean get() = label.contains("期末") || (label.isBlank() && id == "1")

    /** 查询串片段（已编码） */
    fun query(): String = "$param=" + java.net.URLEncoder.encode(id, "UTF-8").replace("+", "%20")

    companion object {
        /**
         * 入口页没解析出批次下拉时的兜底选项。
         * 依据 EAMS 平台公开的 `examType.id` 语义（1 期末 / 2 期中 / 3 补考 / 4 缓考），
         * 是固定的四个已知值，**不是枚举/扫描未知 ID**；只有用户主动点选才会请求。
         */
        fun fallbackTypes(): List<ExamBatch> = listOf(
            ExamBatch("examType.id", "1", "期末考试"),
            ExamBatch("examType.id", "2", "期中考试"),
            ExamBatch("examType.id", "3", "补考"),
            ExamBatch("examType.id", "4", "缓考"),
        )
    }
}
