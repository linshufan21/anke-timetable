package dev.chronotable.core.store

import org.json.JSONObject

/** 用户偏好。字段少、变化慢，直接 JSON。 */
data class Settings(
    /**
     * 用户手动校准的「第 1 周周一」（ISO yyyy-MM-dd）—— **开学日期的唯一权威来源**。
     *
     * 只在 [firstMondayTermId] 与当前学期一致时生效；换了学期自动作废，
     * 细节见 [dev.chronotable.core.domain.ScheduleDomain.resolveFirstMonday]。
     */
    val firstMondayOverride: String = "",
    /**
     * 写 [firstMondayOverride] 时所在的学期 id（`Timetable.semester.id`）。
     *
     * 旧版本没有这个字段，读出来是空串：此时视为"来源学期未知"，
     * 只有当课表自身也没有学期 id 时才认为 override 仍然有效（见 resolveFirstMonday）。
     */
    val firstMondayTermId: String = "",
    /** 打开应用是否自动定位到当前周 */
    val followToday: Boolean = true,
    /** 是否显示周末两列 */
    val showWeekend: Boolean = true,
    /** 记过的学号（仅用于免重复输入，密码永不落盘） */
    val lastStudentId: String = "",
    /** 校区：决定每节课的作息时间（"FENGYANG" / "CHUZHOU"） */
    val campus: String = "FENGYANG",
    /**
     * 是否记住账号密码（AES-GCM 加密落盘，独立密钥）。
     * 默认开启：登录一次后，会话失效时自动回填账号密码，用户只需完成滑块。
     * 用户可随时在设置页关闭（同时删除已存凭据）。
     */
    val rememberCredentials: Boolean = true,
    /** 设置文件的 schema 版本，便于日后迁移 */
    val schema: Int = SCHEMA,
) {
    fun toJson(): String = JSONObject().apply {
        put("schema", schema)
        put("firstMonday", firstMondayOverride)
        put("firstMondayTermId", firstMondayTermId)
        put("followToday", followToday)
        put("showWeekend", showWeekend)
        put("studentId", lastStudentId)
        put("campus", campus)
        put("rememberCredentials", rememberCredentials)
    }.toString()

    companion object {
        const val SCHEMA = 1

        fun fromJson(raw: String): Settings = runCatching {
            val o = JSONObject(raw)
            Settings(
                firstMondayOverride = o.optString("firstMonday"),
                firstMondayTermId = o.optString("firstMondayTermId"),
                followToday = o.optBoolean("followToday", true),
                showWeekend = o.optBoolean("showWeekend", true),
                lastStudentId = o.optString("studentId"),
                campus = o.optString("campus", "FENGYANG"),
                rememberCredentials = if (o.has("rememberCredentials")) o.optBoolean("rememberCredentials", true) else true,
                schema = o.optInt("schema", 0),
            )
        }.getOrDefault(Settings())
    }
}