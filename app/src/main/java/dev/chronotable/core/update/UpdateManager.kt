package dev.chronotable.core.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import dev.chronotable.BuildConfig
import dev.chronotable.core.security.AppIntegrity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 应用内更新的 Android 层：GET 清单 → 流式下载 → 校验 → 交给系统安装器覆盖安装。
 *
 * 安全约束：
 *  - **独立的 HttpURLConnection，绝不复用 `SchoolHttp`**：后者带教务 Cookie jar，
 *    复用会把学校登录态发到第三方更新服务器；
 *  - 全程 HTTPS（[UpdatePolicy.isAllowedUrl]）；
 *  - 下载后校验 SHA-256、大小、包名与**签名证书**，任一不符即删文件拒绝安装；
 *  - APK 落到应用私有目录，通过 FileProvider 暴露 `content://` Uri，不用 `file://`；
 *  - 本类不含、也不需要任何云账号凭据。
 */
class UpdateManager(private val context: Context) {

    private fun open(url: String): HttpURLConnection {
        require(UpdatePolicy.isAllowedUrl(url)) { "更新地址必须是 HTTPS" }
        @Suppress("UsePropertyAccessSyntax")
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = CONNECT_TIMEOUT
        conn.readTimeout = READ_TIMEOUT
        conn.setRequestProperty("User-Agent", "ChronoTable-Update/1.0")
        // strict 模式下服务端只接受带凭证的请求；未开启时该头被忽略。
        // 凭证按 UTC 日期派生，不是长期密钥，也不含任何云账号信息。
        conn.setRequestProperty("X-CT-Access", UpdateEndpoints.accessProof())
        conn.instanceFollowRedirects = true
        return conn
    }

    private fun readBytes(url: String): ByteArray {
        val conn = open(url)
        try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 取清单并**先验签再解析**（攻击报告 P1-1）：RSA 公钥内置，
     * 离线私钥只在本机发布脚本里，更新服务器被拿下也推不出有效清单。
     */
    suspend fun fetchVerifiedManifest(): ManifestFetch = withContext(Dispatchers.IO) {
        val url = UpdateEndpoints.manifestUrl()
        if (url.isBlank()) return@withContext ManifestFetch(error = "未配置更新源")
        val raw = runCatching { readBytes(url) }.getOrElse {
            return@withContext ManifestFetch(error = "连不上更新服务器")
        }
        val sig = runCatching { readBytes(UpdateEndpoints.signatureUrl()) }.getOrElse {
            return@withContext ManifestFetch(error = "读取更新签名失败")
        }
        if (!UpdateSignature.verify(raw, String(sig, Charsets.UTF_8), BuildConfig.CT_UPDATE_PUBKEY)) {
            return@withContext ManifestFetch(error = "更新信息签名校验失败")
        }
        val m = UpdateManifest.parse(String(raw, Charsets.UTF_8))
            ?: return@withContext ManifestFetch(error = "更新信息格式有误")
        ManifestFetch(manifest = m)
    }

    /** 下载到私有目录；失败或校验不通过都会删掉临时文件并抛异常 */
    suspend fun download(m: UpdateManifest, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() } // 不留历史包
        val target = File(dir, "ChronoTable-${m.versionName}.apk")
        val conn = open(m.apkUrl)
        try {
            if (conn.responseCode !in 200..299) error("下载失败：HTTP ${conn.responseCode}")
            conn.inputStream.use { input ->
                target.outputStream().use { out ->
                    val buf = ByteArray(BUFFER)
                    var written = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        written += n
                        onProgress((written.toFloat() / m.size).coerceIn(0f, 1f))
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        val bytes = target.readBytes()
        if (bytes.size.toLong() != m.size || !UpdatePolicy.verify(bytes, m.sha256)) {
            target.delete()
            error("安装包校验失败，已删除")
        }
        if (!isSameSigner(target)) {
            target.delete()
            error("安装包签名与当前应用不一致，已删除")
        }
        target
    }

    /** 覆盖安装要求同一签名；提前比对，避免把用户交给一个必然失败的安装弹窗 */
    @Suppress("DEPRECATION")
    private fun isSameSigner(apk: File): Boolean {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val archive = pm.getPackageArchiveInfo(apk.path, flags) ?: return false
        if (archive.packageName != context.packageName) return false
        val current = runCatching { pm.getPackageInfo(context.packageName, flags) }.getOrNull() ?: return false
        val a = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archive.signingInfo?.apkContentsSigners
        } else {
            archive.signatures
        }
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            current.signingInfo?.apkContentsSigners
        } else {
            current.signatures
        }
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return false
        // 硬编码官方证书指纹（攻击报告 P3-2）：原来的「与自身签名比较」只挡换钥匙，
        // 挡不住用同一把钥匙签出来的冒名包；指纹公开不影响，因为别人签不出同样证书。
        val expected = BuildConfig.CT_SIGNER_SHA256
        if (expected.isNotBlank() &&
            expected !in a.map { AppIntegrity.sha256Hex(it.toByteArray()) }.toSet()
        ) return false
        return a.map { it.toCharsString() }.toSet() == b.map { it.toCharsString() }.toSet()
    }

    /** Android 8+ 需要用户授予「安装未知应用」；系统仍会再弹一次安装确认，无法静默 */
    fun canInstall(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
        context.packageManager.canRequestPackageInstalls()

    fun requestInstallPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                    .setData(Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    fun install(apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updateprovider", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    companion object {
        private const val CONNECT_TIMEOUT = 12_000
        private const val READ_TIMEOUT = 30_000
        private const val BUFFER = 16 * 1024
    }
}
