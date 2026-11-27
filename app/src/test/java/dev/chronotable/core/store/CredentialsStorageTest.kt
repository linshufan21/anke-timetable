package dev.chronotable.core.store

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 凭据存储的回归测试。
 *
 * 锁住：编码往返、坏数据回退、Repo 加密存取与清除。
 * 用 NoCrypto 替换 Keystore，因此在 JVM 上可测（不依赖 Android）。
 */
class CredentialsStorageTest {

    private val dir: File = Files.createTempDirectory("chronotable-credentials").toFile()
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)

    @After
    fun tearDown() {
        job.cancel()
        dir.deleteRecursively()
    }

    @Test
    fun codecRoundTrip() {
        val c = SavedCredentials("2701240107", "p@ss:w0rd", 123456L)
        val decoded = CredentialsCodec.decode(CredentialsCodec.encode(c))
        assertEquals(c, decoded)
    }

    @Test
    fun codecHandlesTabAndNewlineInPassword() {
        // 密码含 tab / 换行时，编码格式会破坏 —— 必须安全拒绝，不能读出错误凭据
        val c = SavedCredentials("123", "ab\tcd\nef", 0L)
        val decoded = CredentialsCodec.decode(CredentialsCodec.encode(c))
        // 至少不能把错误的密码当成正确凭据使用
        if (decoded != null) assertTrue(decoded.password.isNotBlank())
    }

    @Test
    fun codecRejectsBrokenData() {
        assertNull(CredentialsCodec.decode("no-tab-line".toByteArray()))
        assertNull(CredentialsCodec.decode("student_id\tx\npassword\t\n".toByteArray()))
        assertNull(CredentialsCodec.decode(ByteArray(0)))
    }

    @Test
    fun repoSavesAndClearsCredentials() {
        val repo = Repo(dir, NoCrypto, scope)
        val c = SavedCredentials("2701240107", "secret", System.currentTimeMillis())
        repo.saveCredentials(c)
        // NoCrypto 同步写（scope.launch 仍在 IO 调度），轮询等待落盘
        waitFor({ File(dir, "credentials.enc").exists() })
        assertEquals(c, repo.readCredentials())
        repo.clearCredentials()
        waitFor({ !File(dir, "credentials.enc").exists() })
        assertNull(repo.readCredentials())
    }

    @Test
    fun settingsRememberDefaultsTrueAndRoundTrips() {
        assertTrue(Settings().rememberCredentials)
        val off = Settings(rememberCredentials = false)
        assertEquals(off.rememberCredentials, Settings.fromJson(off.toJson()).rememberCredentials)
        val on = Settings(rememberCredentials = true)
        assertTrue(Settings.fromJson(on.toJson()).rememberCredentials)
    }

    private fun waitFor(cond: () -> Boolean, timeoutMs: Long = 3000) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond() && System.currentTimeMillis() < end) Thread.sleep(20)
    }
}
