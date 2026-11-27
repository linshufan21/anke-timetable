package dev.chronotable.core.update

import dev.chronotable.BuildConfig
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 更新端点的运行时还原。
 *
 * **这不是加密，只是防字符串扫描**：客户端必然要能还原地址，
 * 任何逆向者最终也能拿到。构建期把端点与访问凭证做 XOR+Base64 注入，
 * 是为了让 `strings` / jadx 不能一把扫出明文；真正的安全边界是
 * [UpdateSignature] 的离线 RSA 验签 —— 端点泄露也推不了恶意清单。
 *
 * APK 里**没有**、也永远不该有：云 AK/SK、离线签名私钥、用户密码或会话。
 */
object UpdateEndpoints {

    private const val MASK = 0x5A

    fun decode(encoded: String): String {
        if (encoded.isBlank()) return ""
        val raw = Base64.getDecoder().decode(encoded)
        val out = ByteArray(raw.size) { i -> (raw[i].toInt() xor MASK).toByte() }
        return String(out, Charsets.UTF_8)
    }

    /** 与 Gradle 的 obfuscate() 对应，供回归测试做往返校验 */
    fun encode(plain: String): String {
        val src = plain.toByteArray(Charsets.UTF_8)
        val out = ByteArray(src.size) { i -> (src[i].toInt() xor MASK).toByte() }
        return Base64.getEncoder().encodeToString(out)
    }

    fun manifestUrl(): String = decode(BuildConfig.CT_ENDPOINT_ENC)
    fun signatureUrl(): String = decode(BuildConfig.CT_SIGNATURE_ENC)

    fun utcDay(): String = LocalDate.now(ZoneOffset.UTC).toString()

    /** 服务端 strict 模式要求；未开启时该头被忽略，不影响旧客户端 */
    fun accessProof(day: String = utcDay()): String =
        hmacHex(decode(BuildConfig.CT_ACCESS_ENC), "read|$day")

    fun hmacHex(secret: String, message: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(message.toByteArray(Charsets.UTF_8))
            .joinToString("") { b -> "%02x".format(b.toInt() and 0xff) }
    }
}
