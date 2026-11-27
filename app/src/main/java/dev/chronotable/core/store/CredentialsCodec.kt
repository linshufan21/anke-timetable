package dev.chronotable.core.store

/**
 * 用户凭据（账号 + 密码），加密后落盘到 `credentials.enc`。
 *
 * 安全约束：
 *  - 明文只在内存中短暂存在；本对象**不提供任何 toString/日志输出**覆盖，
 *    调用方也不得把它写进诊断面板或 CrashGuard。
 *  - 密码由调用方在登录成功后一次性写入，用户可随时撤销（clearCredentials）。
 */
data class SavedCredentials(
    val studentId: String,
    val password: String,
    val savedAt: Long = 0L,
)

/**
 * 凭据的序列化：纯文本键值行，与 session.enc 同构。
 * 不依赖 Android，可单测。真正的加密由 Repo 调用 Crypto 完成。
 */
object CredentialsCodec {

    /**
     * 编码成可加密的字节。明文 padding 到固定长度（攻击报告 P0-3）：
     * 原先密文大小 = 明文 + 28 字节，攻击者不用解密就能推断密码长度。
     * 用 NUL 填充，解码时裁掉；旧数据没有 padding 也能正常解析。
     */
    fun encode(c: SavedCredentials): ByteArray = buildString {
        append("student_id").append('\t').append(c.studentId).append('\n')
        append("password").append('\t').append(c.password).append('\n')
        append("saved_at").append('\t').append(c.savedAt).append('\n')
    }.padEnd(256, '\u0000').toByteArray(Charsets.UTF_8)

    /** 解析失败、缺字段、密码为空都返回 null —— 静默回退到手输，不打扰用户 */
    fun decode(raw: ByteArray): SavedCredentials? = runCatching {
        val map = HashMap<String, String>()
        String(raw, Charsets.UTF_8).trimEnd('\u0000').lineSequence().forEach { line ->
            val i = line.indexOf('\t')
            if (i <= 0) return@forEach
            map[line.substring(0, i)] = line.substring(i + 1)
        }
        val id = map["student_id"].orEmpty()
        val pwd = map["password"].orEmpty()
        if (id.isBlank() || pwd.isBlank()) return null
        SavedCredentials(
            studentId = id,
            password = pwd,
            savedAt = map["saved_at"]?.toLongOrNull() ?: 0L,
        )
    }.getOrNull()
}
