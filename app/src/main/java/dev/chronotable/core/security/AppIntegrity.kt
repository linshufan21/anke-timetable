package dev.chronotable.core.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dev.chronotable.BuildConfig
import java.security.MessageDigest

/**
 * 启动时的签名自检（攻击报告 P1-3）。
 *
 * 与「下载包和自身签名比较」不同，这里比对的是发版时写死的官方证书指纹，
 * 能挡住改包名 / 换钥匙重打包后直接分发的低水平攻击。
 *
 * 如实说明：这是纯 Java 层判断，改一条 smali `if` 就能绕过，
 * 价值是挡自动化工具，不是强防护。真正强防护需要 native 层完整性校验。
 * debug 构建用调试签名，跳过检查以免开发时无法启动。
 */
object AppIntegrity {

    fun signerSha256(context: Context): String? = runCatching {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        }
        val info = pm.getPackageInfo(context.packageName, flags)
        val signers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners
        } else {
            @Suppress("DEPRECATION") info.signatures
        }
        val cert = signers?.firstOrNull()?.toByteArray() ?: return@runCatching null
        MessageDigest.getInstance("SHA-256").digest(cert)
            .joinToString("") { b -> "%02x".format(b.toInt() and 0xff) }
    }.getOrNull()

    fun isOfficial(context: Context): Boolean {
        if (BuildConfig.DEBUG) return true
        val expected = BuildConfig.CT_SIGNER_SHA256
        if (expected.isBlank()) return true // 未注入指纹的构建不阻断
        return signerSha256(context).equals(expected, ignoreCase = true)
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { b -> "%02x".format(b.toInt() and 0xff) }
}
