package dev.chronotable.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 应用内更新的安全契约（源码级）。
 *
 * 项目没有 compose-ui-test / instrumentation 测试，网络与安装行为无法在 JVM 单测里真跑，
 * 因此把「凭据不外泄、权限最小、下载必校验、不自动请求」这些硬约束用源码断言锁住。
 */
class UpdateSecurityContractTest {

    @Test
    fun noCloudAccessKeyAnywhereInMainSources() {
        // 阿里云长期 AK 的形态；只匹配形态，不在测试里写任何真实值
        val ak = Regex("""LTAI[A-Za-z0-9]{12,}""")
        val secret = Regex("""(accessKeySecret|accessKeyId)\s*[=:]\s*["']?[A-Za-z0-9]{16,}""", RegexOption.IGNORE_CASE)
        val root = java.io.File("app/src/main").let { if (it.exists()) it else java.io.File("src/main") }
        val files = root.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "xml", "json", "properties") }
        for (f in files) {
            val text = f.readText()
            assertFalse("主线源码不得出现云账号 AK：${f.path}", ak.containsMatchIn(text))
            assertFalse("主线源码不得出现 AK/SK 赋值：${f.path}", secret.containsMatchIn(text))
        }
    }

    @Test
    fun manifestUrlIsInjectedEncodedAtBuildTimeNotHardcoded() {
        val gradle = readSource("app/build.gradle.kts")
        assertTrue(gradle.contains("System.getenv(\"CHRONOTABLE_UPDATE_URL\")"))
        assertTrue(gradle.contains("buildConfigField(\"String\", \"CT_ENDPOINT_ENC\""))
        assertTrue(gradle.contains("fun obfuscate("))
        assertFalse("明文 URL 不得写死在构建脚本里", gradle.contains("\"https://"))
        assertFalse("1.4.0 起不再把明文 URL 注入 BuildConfig", gradle.contains("UPDATE_MANIFEST_URL"))
    }

    @Test
    fun updateClientNeverReusesSchoolSession() {
        val manager = readSource("app/src/main/java/dev/chronotable/core/update/UpdateManager.kt")
        // 只查代码特征；注释里解释「为什么不复用」不应被当成违规
        assertFalse("不得 import SchoolHttp", manager.contains("import dev.chronotable.core.net.SchoolHttp"))
        assertFalse("不得实例化 SchoolHttp", Regex("""SchoolHttp\s*\(""").containsMatchIn(manager))
        assertFalse("不得显式携带 Cookie 请求头", manager.contains("setRequestProperty(\"Cookie\""))
        assertTrue(manager.contains("UpdatePolicy.isAllowedUrl"))
        assertTrue(manager.contains("FileProvider.getUriForFile"))
    }

    @Test
    fun downloadIsVerifiedBeforeInstall() {
        val manager = readSource("app/src/main/java/dev/chronotable/core/update/UpdateManager.kt")
        assertTrue(manager.contains("UpdatePolicy.verify(bytes, m.sha256)"))
        assertTrue(manager.contains("isSameSigner(target)"))
        assertTrue(manager.contains("target.delete()"))
        assertTrue(manager.contains("canRequestPackageInstalls"))
    }

    @Test
    fun manifestDeclaresInstallPermissionAndPrivateFileProvider() {
        val manifest = readSource("app/src/main/AndroidManifest.xml")
        assertTrue(manifest.contains("android.permission.REQUEST_INSTALL_PACKAGES"))
        assertTrue(manifest.contains("androidx.core.content.FileProvider"))
        assertTrue(manifest.contains("android:exported=\"false\""))
        assertTrue(manifest.contains("android:grantUriPermissions=\"true\""))
        val paths = readSource("app/src/main/res/xml/file_paths.xml")
        assertTrue(paths.contains("external-files-path"))
        assertTrue(paths.contains("updates/"))
    }

    @Test
    fun updateCheckIsManualOnlyAndSourceIsHidden() {
        val section = readSource("app/src/main/java/dev/chronotable/ui/screens/UpdateSection.kt")
        assertFalse("进设置页不得自动请求服务器", section.contains("LaunchedEffect(Unit)"))
        assertTrue(section.contains("fun check()"))
        assertTrue(section.contains("fetchVerifiedManifest()"))
        assertFalse("更新源不可查看", section.contains("\"更新源\""))
        assertFalse("更新源不可编辑", section.contains("BasicTextField"))
        assertFalse("更新源不再写 SharedPreferences", section.contains("SharedPreferences"))
        assertFalse("不再要求用户点下载按钮", section.contains("\"下载并安装\""))
        assertTrue("检查到新版本应自动下载安装", section.contains("downloadAndInstall(m)"))
    }

    private fun readSource(path: String): String {
        for (candidate in listOf(path, path.removePrefix("app/"))) {
            val f = java.io.File(candidate)
            if (f.exists()) return f.readText()
        }
        throw AssertionError("找不到源码文件：$path（请在模块根目录运行测试）")
    }
}
