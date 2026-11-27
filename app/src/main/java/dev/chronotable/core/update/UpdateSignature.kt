package dev.chronotable.core.update

import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * 更新清单的**第二信任根**（攻击报告 P1-1）。
 *
 * 原来 sha256 与 apkUrl 都来自同一个 manifest，改 manifest = 全部失守。
 * 现在发布端用离线 RSA 私钥对 `update.json` 的原始字节做 detached 签名，
 * App 用内置公钥先验签、再解析。即便更新服务器整个被拿下，
 * 攻击者没有离线私钥也推不出能被接受的清单。
 *
 * 公钥本身是公开的，不需要保密；私钥只留在本机 `~/.chronotable/`，
 * 不进工程、不进 APK、不进脚本。纯 JVM 实现，可直接单测。
 */
object UpdateSignature {

    fun verify(manifestBytes: ByteArray, signatureBase64: String, publicKeyBase64: String): Boolean =
        runCatching {
            if (publicKeyBase64.isBlank() || signatureBase64.isBlank() || manifestBytes.isEmpty()) return false
            val key = KeyFactory.getInstance("RSA").generatePublic(
                X509EncodedKeySpec(Base64.getDecoder().decode(publicKeyBase64)),
            )
            Signature.getInstance("SHA256withRSA").apply {
                initVerify(key)
                update(manifestBytes)
            }.verify(Base64.getDecoder().decode(signatureBase64.trim()))
        }.getOrDefault(false)
}
