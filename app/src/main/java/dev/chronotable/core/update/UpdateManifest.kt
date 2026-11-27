package dev.chronotable.core.update

import org.json.JSONObject
import java.net.URL
import java.security.MessageDigest

/**
 * 应用内更新的**清单模型与安全策略**（纯 Kotlin，可 JVM 单测）。
 *
 * 链路：本机发布脚本用阿里云 AK 把 `APK + update.json` 传到服务器 →
 * 手机端只 GET 一个公开只读的 HTTPS 地址 → 校验 → 下载 → 覆盖安装。
 * **AK 绝不进入本文件、不进入 APK**：客户端不需要任何凭据，只需要公开 URL。
 */
data class UpdateManifest(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val size: Long,
    val notes: String,
) {
    companion object {
        /** 宽松解析 + 严格校验分离：坏清单返回 null，不抛异常到 UI */
        fun parse(raw: String): UpdateManifest? = runCatching {
            val o = JSONObject(raw)
            UpdateManifest(
                versionCode = o.optInt("versionCode", -1),
                versionName = o.optString("versionName", ""),
                apkUrl = o.optString("apkUrl", ""),
                sha256 = o.optString("sha256", "").trim(),
                size = o.optLong("size", -1L),
                notes = o.optString("notes", ""),
            )
        }.getOrNull()
    }
}

/**
 * 清单获取结果：把「网络失败 / 验签失败 / 格式错误 / 成功」分开，
 * UI 才能给出一句准确的话，而不是笼统的「读取更新信息失败」。
 */
data class ManifestFetch(
    val manifest: UpdateManifest? = null,
    val error: String? = null,
)

object UpdatePolicy {

    private val SHA256_RE = Regex("""[0-9a-fA-F]{64}""")

    /**
     * 只允许 HTTPS。项目的 `usesCleartextTraffic=false` 会让 http 请求直接失败，
     * 而且明文清单可被中间人替换成任意 APK —— 这里在业务层再挡一道。
     */
    fun isAllowedUrl(url: String): Boolean = runCatching {
        val u = URL(url)
        u.protocol.equals("https", ignoreCase = true) && u.host.isNotBlank()
    }.getOrDefault(false)

    fun hasNewVersion(currentCode: Int, m: UpdateManifest): Boolean = m.versionCode > currentCode

    /** 清单必须自证完整才允许下载：版本递增 + HTTPS + 合法 SHA-256 + 正数大小 */
    fun isValid(m: UpdateManifest?, currentCode: Int): Boolean =
        m != null && hasNewVersion(currentCode, m) &&
            isAllowedUrl(m.apkUrl) && SHA256_RE.matches(m.sha256) && m.size > 0

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return buildString(digest.size * 2) {
            digest.forEach { b ->
                val v = b.toInt() and 0xff
                append(HEX[v ushr 4]); append(HEX[v and 0x0f])
            }
        }
    }

    /** 下载完成后逐字节校验，防投毒 / 传输损坏；不一致就不安装 */
    fun verify(bytes: ByteArray, expected: String): Boolean =
        SHA256_RE.matches(expected) && sha256Hex(bytes).equals(expected, ignoreCase = true)

    private const val HEX = "0123456789abcdef"
}
