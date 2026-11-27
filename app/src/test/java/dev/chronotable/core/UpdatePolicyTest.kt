package dev.chronotable.core

import dev.chronotable.core.update.UpdateManifest
import dev.chronotable.core.update.UpdatePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 应用内更新的清单解析与安全策略（纯 JVM，不依赖 Android）。 */
class UpdatePolicyTest {

    private val json = """
        {"versionCode":15,"versionName":"1.3.0",
         "apkUrl":"https://example.com/chronotable/ChronoTable-1.3.0.apk",
         "sha256":"ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
         "size":1672225,"notes":"新增内置更新"}
    """.trimIndent()

    @Test
    fun parsesManifest() {
        val m = UpdateManifest.parse(json)!!
        assertEquals(15, m.versionCode)
        assertEquals("1.3.0", m.versionName)
        assertEquals(1672225L, m.size)
        assertEquals("新增内置更新", m.notes)
        assertTrue(UpdatePolicy.isValid(m, 14))
    }

    @Test
    fun brokenJsonDoesNotThrow() {
        assertNull(UpdateManifest.parse("not json"))
        assertNull(UpdateManifest.parse(""))
        // 字段缺失也不能被当成有效清单
        val partial = UpdateManifest.parse("""{"versionCode":15}""")
        assertNotNull(partial)
        assertFalse(UpdatePolicy.isValid(partial, 14))
    }

    @Test
    fun onlyHttpsUrlsAreAllowed() {
        assertTrue(UpdatePolicy.isAllowedUrl("https://example.com/update.json"))
        for (bad in listOf(
            "http://example.com/update.json",
            "ftp://example.com/a.apk",
            "javascript:alert(1)",
            "https://",
            "",
        )) {
            assertFalse("必须拒绝 $bad", UpdatePolicy.isAllowedUrl(bad))
        }
    }

    @Test
    fun onlyStrictlyNewerVersionIsAnUpdate() {
        val m = UpdateManifest.parse(json)!!
        assertTrue(UpdatePolicy.hasNewVersion(14, m))
        assertFalse(UpdatePolicy.hasNewVersion(15, m))
        assertFalse(UpdatePolicy.hasNewVersion(16, m))
    }

    @Test
    fun rejectsTamperedOrIncompleteManifests() {
        fun check(raw: String) = UpdatePolicy.isValid(UpdateManifest.parse(raw), 14)
        val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        fun manifest(url: String, digest: String, size: Long) =
            """{"versionCode":15,"versionName":"1.3.0","apkUrl":"$url","sha256":"$digest","size":$size}"""
        assertFalse("http 的 APK 地址", check(json.replace("https://", "http://")))
        assertFalse("缺少 sha256", check(manifest("https://example.com/a.apk", "", 1)))
        assertFalse("sha256 长度不对", check(manifest("https://example.com/a.apk", "abc", 1)))
        assertFalse("size 必须为正", check(manifest("https://example.com/a.apk", hash, 0)))
        assertTrue("完整清单应通过", check(manifest("https://example.com/a.apk", hash, 1)))
    }

    @Test
    fun sha256UsesStandardVectorAndRejectsTampering() {
        val bytes = "abc".toByteArray()
        val expected = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertEquals(expected, UpdatePolicy.sha256Hex(bytes))
        assertTrue(UpdatePolicy.verify(bytes, expected))
        assertTrue(UpdatePolicy.verify(bytes, expected.uppercase()))
        assertFalse("内容被改一个字节就必须失败", UpdatePolicy.verify("abd".toByteArray(), expected))
        assertFalse("期望值不是合法哈希就失败", UpdatePolicy.verify(bytes, "nope"))
    }
}
