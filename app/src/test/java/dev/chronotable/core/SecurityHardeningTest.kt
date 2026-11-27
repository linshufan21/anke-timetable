package dev.chronotable.core

import dev.chronotable.core.store.CredentialsCodec
import dev.chronotable.core.store.SavedCredentials
import dev.chronotable.core.update.UpdateEndpoints
import dev.chronotable.core.update.UpdateSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

/**
 * 1.4.0 安全加固回归（对应 work5/_attack_01_ChronoTable/_attack/SECURITY_REPORT.md）。
 *
 * 能真跑的用真实算法测（RSA 验签、HMAC 向量、定长 padding、编解码往返）；
 * Android 框架相关（WebView / Keystore）无法在 JVM 单测里实例化，用源码契约断言锁定。
 */
class SecurityHardeningTest {

    @Test
    fun rsaDetachedSignatureIsRealSecondTrustRoot() {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val pub = Base64.getEncoder().encodeToString(kp.public.encoded)
        val raw = """{"versionCode":18,"versionName":"1.4.1","sha256":"abc"}""".toByteArray()
        val sig = Signature.getInstance("SHA256withRSA").apply {
            initSign(kp.private); update(raw)
        }.sign()
        val sigB64 = Base64.getEncoder().encodeToString(sig)

        assertTrue(UpdateSignature.verify(raw, sigB64, pub))
        assertFalse("清单被改一个字节必须验签失败", UpdateSignature.verify(raw + "x".toByteArray(), sigB64, pub))
        assertFalse("签名被换必须失败", UpdateSignature.verify(raw, Base64.getEncoder().encodeToString(sig.reversedArray()), pub))
        assertFalse("公钥不对必须失败", UpdateSignature.verify(raw, sigB64, Base64.getEncoder().encodeToString(
            KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().public.encoded)))
        assertFalse("坏 base64 不能抛异常到 UI", UpdateSignature.verify(raw, "!!!not-base64!!!", pub))
        assertFalse("缺公钥不能放行", UpdateSignature.verify(raw, sigB64, ""))
    }

    @Test
    fun endpointEncodingHidesPlaintextAndRoundTrips() {
        val url = "https://123.56.205.12:8443/update.json"
        val enc = UpdateEndpoints.encode(url)
        assertFalse(enc.contains(url))
        assertFalse(enc.contains("https"))
        assertEquals(url, UpdateEndpoints.decode(enc))
        assertEquals(UpdateEndpoints.decode(enc), UpdateEndpoints.decode(UpdateEndpoints.encode(url)))
    }

    @Test
    fun hmacProofMatchesServerVector() {
        // 与 Python hmac.new(secret, b"read|2026-11-26", sha256) 的独立向量一致
        assertEquals(
            "cdf1b330d426dea84c72d74fcef3f17717693413024d451d8f7832f22d90a552",
            UpdateEndpoints.hmacHex("secret", "read|2026-11-26"),
        )
        assertEquals(
            "6aebc5a97535ad73da80ddf82408e98de6256317f50a3261288bba51b89c9d7c",
            UpdateEndpoints.hmacHex("secret", "publish|1|n|abc"),
        )
        assertNotEquals(
            UpdateEndpoints.hmacHex("secret", "read|2026-11-26"),
            UpdateEndpoints.hmacHex("secret", "read|2026-11-27"),
        )
    }

    @Test
    fun credentialsPaddingRemovesLengthSideChannel() {
        val short = CredentialsCodec.encode(SavedCredentials("20260101", "p", 1L))
        val long = CredentialsCodec.encode(SavedCredentials("20260101", "a-very-long-password-here", 1L))
        assertEquals("不同长度密码的密文必须等长", short.size, long.size)
        assertTrue("padding 后长度应固定", short.size >= 256)
        assertEquals("p", CredentialsCodec.decode(short)?.password)
        assertEquals("a-very-long-password-here", CredentialsCodec.decode(long)?.password)
        // 升级兼容：以前落盘的无 padding 格式仍能读
        val legacy = "student_id\t20260101\npassword\told\nsaved_at\t1\n".toByteArray(Charsets.UTF_8)
        assertEquals("old", CredentialsCodec.decode(legacy)?.password)
    }

    /**
     * 1.4.2 契约：登录 WebView 彻底放行。
     * 用户明确要求撤掉全部校验；任何证书错误都继续加载，不判 host / 协议 / 错误码，
     * 不拦跳转、不拦注入。用源码契约锁死，防止后续「顺手加回一条白名单」又拦死登录。
     */
    @Test
    fun loginWebViewIsFullyOpen() {
        val security = readSource("app/src/main/java/dev/chronotable/ui/login/SchoolWebSecurity.kt")
        val shouldProceedBody = security.substringAfter("fun shouldProceed").substringBefore("\n    }")
        assertTrue("策略必须恒为放行", shouldProceedBody.contains("): Boolean = true"))
        assertFalse("不得再有任何 host 白名单类型", security.contains("SchoolHosts"))
        assertFalse("不得再按 SSL 错误码判定", security.contains("SslError.SSL_UNTRUSTED"))
        assertFalse("不得再有 cancel", security.contains("handler?.cancel()"))

        val web = readSource("app/src/main/java/dev/chronotable/ui/login/VerifyWebView.kt")
        assertTrue("SSL 提示保留，便于诊断", web.contains("onHint(SchoolWebSecurity.explain(error))"))
        assertTrue("必须无条件 proceed", web.contains("handler?.proceed()"))
        assertFalse("不得再有 allowed 分支", web.contains("if (allowed)"))
        assertFalse("不得再 cancel 任何证书错误", web.contains("handler?.cancel()"))
        assertFalse("不得再覆盖 shouldOverrideUrlLoading 拦跳转", web.contains("override fun shouldOverrideUrlLoading"))
        assertFalse("不得再使用校域白名单", web.contains("SchoolWebSecurity.isSchoolHost"))
        assertFalse("不得再有登录页 URL 判据", web.contains("private fun isLoginForm"))
        assertFalse("不得再有 JS 协议校验", web.contains("if (location.protocol"))
        assertFalse("不得再有 JS host 校验返回值", web.contains("return 'host-mismatch'"))
        assertTrue("Safe Browsing 必须关闭", web.contains("setSafeBrowsingEnabled(false)"))
        assertFalse("不得再用只填一次的门控", web.contains("autoFillDone"))
    }

    /** 1.4.1 的凭据密钥回退仍然有效：彻底放行不等于把自动登录弄坏 */
    @Test
    fun credentialsKeyRollbackIsStillIntact() {
        val crypto = readSource("app/src/main/java/dev/chronotable/data/KeystoreCrypto.kt")
        assertFalse("不得再要求解锁设备", crypto.contains("spec.setUnlockedDeviceRequired"))
        assertFalse("不得再让生物特征变更废掉凭据", crypto.contains("spec.setInvalidatedByBiometricEnrollment"))
        assertTrue("1.4.0 已落盘的受限密钥必须能被检出", crypto.contains("isRestricted(entry.secretKey)"))
        assertTrue("受限标志读取要兼容不同 SDK 的 API 标注", crypto.contains("getMethod(\"isUnlockedDeviceRequired\")"))
        assertTrue("必须提供无损轮换", crypto.contains("override fun rotateCredentialsKey"))
        val repo = readSource("app/src/main/java/dev/chronotable/core/store/Repo.kt")
        assertTrue("读到凭据时要触发轮换并写回", repo.contains("crypto.rotateCredentialsKey(plain)"))
    }

    @Test
    fun p0CredentialKeyAndP1BuildHardeningArePresent() {
        val crypto = readSource("app/src/main/java/dev/chronotable/data/KeystoreCrypto.kt")
        assertTrue("凭据仍用独立 alias，与会话 Cookie 隔离", crypto.contains("CREDENTIALS_ALIAS"))
        assertTrue("AES-GCM 仍由 Keystore 托管", crypto.contains("KeyProperties.KEY_ALGORITHM_AES"))
        val rules = readSource("app/proguard-rules.pro")
        assertTrue(rules.contains("-allowaccessmodification"))
        assertTrue(rules.contains("-obfuscationdictionary"))
        val main = readSource("app/src/main/java/dev/chronotable/MainActivity.kt")
        assertTrue(main.contains("AppIntegrity.isOfficial"))
        val integrity = readSource("app/src/main/java/dev/chronotable/core/security/AppIntegrity.kt")
        assertTrue(integrity.contains("CT_SIGNER_SHA256"))
    }

    @Test
    fun updateManagerVerifiesSignatureBeforeParsing() {
        val mgr = readSource("app/src/main/java/dev/chronotable/core/update/UpdateManager.kt")
        assertTrue(mgr.contains("UpdateSignature.verify(raw"))
        assertTrue("验签必须在 parse 之前", mgr.indexOf("UpdateSignature.verify(raw") < mgr.indexOf("UpdateManifest.parse("))
        assertTrue(mgr.contains("X-CT-Access"))
        assertTrue(mgr.contains("CT_SIGNER_SHA256"))
        assertFalse("不得保留可绕过验签的旧入口", mgr.contains("suspend fun fetchManifest("))
        val gradle = readSource("app/build.gradle.kts")
        assertTrue(gradle.contains("CT_UPDATE_PUBKEY"))
        assertTrue(gradle.contains("CT_ACCESS_ENC"))
        assertTrue(gradle.contains("CT_SIGNER_SHA256"))
    }

    @Test
    fun publishChannelUsesNoCloudCredentialsAndAuthorizesWrites() {
        val server = readSource("deploy/server.py")
        assertTrue(server.contains("X-CT-Publish"))
        assertTrue(server.contains("X-CT-Access"))
        assertTrue(server.contains("publish_ok"))
        assertTrue(server.contains("access_ok"))
        assertTrue("发布必须是原子替换", server.contains("os.replace(tmp, final)"))
        val push = readSource("tools/push-update.py")
        assertTrue(push.contains("rsa_sign"))
        assertTrue(push.contains("X-CT-Publish"))
        assertFalse("发布脚本不得含 AK 形态", Regex("""LTAI[A-Za-z0-9]{12,}""").containsMatchIn(push))
        assertFalse("发布脚本不得含私钥", push.contains("PRIVATE KEY"))
    }

    @Test
    fun noSecretsOrPrivateKeysInShippedSources() {
        val root = locate("app/src/main") ?: locate("src/main")
        assertTrue(root != null)
        val ak = Regex("""LTAI[A-Za-z0-9]{12,}""")
        root!!.walkTopDown().filter { it.isFile }.forEach { f ->
            val text = runCatching { f.readText() }.getOrDefault("")
            assertFalse("主线源码不得出现云 AK：${f.path}", ak.containsMatchIn(text))
            assertFalse("主线源码不得出现离线私钥：${f.path}", text.contains("BEGIN PRIVATE KEY"))
            assertFalse("主线源码不得出现 RSA 私钥：${f.path}", text.contains("BEGIN RSA PRIVATE KEY"))
        }
    }

    private fun locate(path: String): java.io.File? =
        listOf(path, path.removePrefix("app/"), "../$path", "../${path.removePrefix("app/")}")
            .map { java.io.File(it) }
            .firstOrNull { it.exists() }

    private fun readSource(path: String): String =
        locate(path)?.readText() ?: throw AssertionError("找不到源码文件：$path")
}
