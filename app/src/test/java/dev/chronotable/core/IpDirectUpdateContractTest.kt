package dev.chronotable.core

import dev.chronotable.core.update.UpdatePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/**
 * 「无域名、纯公网 IP」内置更新的交付契约。
 *
 * 没有域名就签不到公开信任的证书，因此改用随包发布的**自签公钥证书** +
 * 服务器侧私钥，仍走 HTTPS。这里用真实证书解析（而不是只查字符串）确认
 * SAN 里确实带了该 IP，否则 Android 的主机名校验会直接拒绝连接。
 */
class IpDirectUpdateContractTest {

    private val host = "123.56.205.12"
    private val defaultUrl = "https://$host:8443/update.json"

    @Test
    fun defaultSourceIsPreconfiguredAndNeedsNoManualTyping() {
        val file = locate("tools/update-source.txt")
        assertTrue("必须存在默认更新源文件", file != null)
        val url = file!!.readText().trim()
        assertEquals(defaultUrl, url)
        assertTrue(UpdatePolicy.isAllowedUrl(url))
        assertFalse("地址里不得夹带任何云凭据", Regex("""LTAI[A-Za-z0-9]{12,}""").containsMatchIn(url))
        assertTrue("必须是 IP 直连而不是域名", java.net.URL(url).host == host)
    }

    @Test
    fun ipLiteralHttpsUrlPassesExistingPolicy() {
        // 现有策略只要求 scheme=https + host 非空，IP 字面量天然合法，
        // 无需为「没有域名」放宽任何一条安全规则。
        assertTrue(UpdatePolicy.isAllowedUrl(defaultUrl))
        assertTrue(UpdatePolicy.isAllowedUrl("https://$host/chronotable/a.apk"))
        assertFalse(UpdatePolicy.isAllowedUrl("http://$host:8443/chronotable/update.json"))
    }

    @Test
    fun shippedCertificateReallyContainsTheIpSan() {
        val pem = locate("app/src/main/res/raw/update_ca.pem")
            ?: locate("src/main/res/raw/update_ca.pem")
        assertTrue("APK 必须带上自签公钥证书", pem != null)
        val cert = pem!!.inputStream().use {
            CertificateFactory.getInstance("X509").generateCertificate(it) as X509Certificate
        }
        val sans = cert.subjectAlternativeNames.orEmpty()
        assertTrue(
            "证书 SAN 必须含 IP:$host，否则主机名校验会失败；实际=$sans",
            sans.any { it.size >= 2 && it[0] == 7 && it[1] == host },
        )
        assertTrue("证书须能作为 trust anchor", cert.basicConstraints >= 0)
        assertTrue("有效期至少覆盖数年", cert.notAfter.time - cert.notBefore.time > 365L * 24 * 3600 * 1000)
        assertFalse("公钥证书文件里绝不能含私钥", pem.readText().contains("PRIVATE KEY"))
    }

    @Test
    fun networkSecurityConfigKeepsCleartextBannedAndTrustsOnlySystemPlusOurCert() {
        val xml = readSource("app/src/main/res/xml/network_security_config.xml")
        assertTrue("默认仍必须全面禁止明文", xml.contains("cleartextTrafficPermitted=\"false\""))
        assertTrue(xml.contains("<certificates src=\"system\" />"))
        assertTrue(xml.contains("<certificates src=\"@raw/update_ca\" />"))
        val manifest = readSource("app/src/main/AndroidManifest.xml")
        assertTrue(manifest.contains("android:networkSecurityConfig=\"@xml/network_security_config\""))
        assertTrue(manifest.contains("android:usesCleartextTraffic=\"false\""))
    }

    /**
     * 1.4.3 回归：学校域名必须放行明文 HTTP。
     *
     * 本校 sso/jwxt/sfzt 实际是 `http://`（见 docs/eams-format.md）。1.4.0 把全局明文
     * 设成 false 后，登录页请求被网络策略静默拦掉 —— WebView 不回调 onReceivedError，
     * 表现为进度条停在 10% 的纯白页，误诊为 SSL 问题。这条用例锁死修复，防止再被「顺手收紧」。
     */
    @Test
    fun schoolDomainsMustAllowCleartextOrLoginGoesBlank() {
        val xml = readSource("app/src/main/res/xml/network_security_config.xml")
        assertTrue(
            "必须有放行明文的 domain-config",
            xml.contains("domain-config cleartextTrafficPermitted=\"true\""),
        )
        assertTrue("必须覆盖 ahstu.edu.cn 及其子域", xml.contains("<domain includeSubdomains=\"true\">ahstu.edu.cn</domain>"))
        // 放行只能给学校域名，不能退化成全局放行
        val baseBlock = xml.substringAfter("<base-config").substringBefore("</base-config>")
        assertTrue("base-config 不得放行明文", baseBlock.contains("cleartextTrafficPermitted=\"false\""))

        val web = readSource("app/src/main/java/dev/chronotable/ui/login/VerifyWebView.kt")
        assertTrue(
            "本校页面混用 http 子资源，必须允许混合内容，否则整页空白",
            web.contains("MIXED_CONTENT_ALWAYS_ALLOW"),
        )
    }

    @Test
    fun certificateIsKeptFromResourceShrinker() {
        val keep = readSource("app/src/main/res/raw/keep.xml")
        assertTrue("shrinkResources 会误删只被 XML 间接引用的证书", keep.contains("@raw/update_ca"))
    }

    @Test
    fun privateKeyNeverEntersAppSources() {
        val root = locate("app/src/main") ?: locate("src/main")
        assertTrue(root != null)
        root!!.walkTopDown().filter { it.isFile }.forEach { f ->
            val text = runCatching { f.readText() }.getOrDefault("")
            assertFalse("私钥不得出现在 APK 源码/资源中：${f.path}", text.contains("PRIVATE KEY"))
            assertFalse("不得出现云账号 AK：${f.path}", Regex("""LTAI[A-Za-z0-9]{12,}""").containsMatchIn(text))
        }
    }

    @Test
    fun existingDownloadGuardsAreUntouched() {
        val manager = readSource("app/src/main/java/dev/chronotable/core/update/UpdateManager.kt")
        assertTrue(manager.contains("UpdatePolicy.verify(bytes, m.sha256)"))
        assertTrue(manager.contains("isSameSigner(target)"))
        assertTrue(manager.contains("FileProvider.getUriForFile"))
        assertFalse(manager.contains("import dev.chronotable.core.net.SchoolHttp"))
    }

    private fun locate(path: String): java.io.File? =
        listOf(path, path.removePrefix("app/"), "../$path", "../${path.removePrefix("app/")}")
            .map { java.io.File(it) }
            .firstOrNull { it.exists() }

    private fun readSource(path: String): String =
        locate(path)?.readText() ?: throw AssertionError("找不到源码文件：$path")
}
