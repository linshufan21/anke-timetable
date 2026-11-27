package dev.chronotable.core

import dev.chronotable.core.net.SchoolReachability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket

/**
 * 可达性预检的回归测试。
 *
 * 背景（真机）：学校服务器 443 被丢弃时，WebView 的 `onPageStarted` /
 * `onReceivedError` 都不回调，界面纯白无提示，用户无法判断是 App 坏了还是学校挂了。
 * 这个预检就是为了在打开网页前给出确定结论。
 *
 * 这里用**本机真实 socket** 验证，不依赖外网，也不碰学校服务器。
 */
class SchoolReachabilityTest {

    @Test
    fun reachablePortIsDetected() {
        // 起一个本地监听端口，模拟"服务器活着"
        ServerSocket(0).use { server ->
            val port = server.localPort
            // 后台接受一次连接，避免 backlog 未满时报错
            val accepter = Thread {
                runCatching { server.accept().close() }
            }.apply { isDaemon = true; start() }

            val r = SchoolReachability.probe("http://127.0.0.1:$port/", timeoutMs = 3_000)
            assertTrue("本地监听端口必须判定为可达，实际=$r", r is SchoolReachability.Result.Reachable)
            r as SchoolReachability.Result.Reachable
            assertEquals("127.0.0.1", r.host)
            assertEquals(port, r.port)
            assertTrue("握手耗时应为非负", r.elapsedMs >= 0)
            accepter.join(1_000)
        }
    }

    @Test
    fun closedPortIsReportedUnreachableNotHang() {
        // 拿一个刚关闭的端口号：没人监听
        val port = ServerSocket(0).use { it.localPort }
        val started = System.currentTimeMillis()
        val r = SchoolReachability.probe("https://127.0.0.1:$port/sso/login", timeoutMs = 2_000)
        val cost = System.currentTimeMillis() - started

        assertTrue("关闭的端口必须判定为不可达，实际=$r", r is SchoolReachability.Result.Unreachable)
        r as SchoolReachability.Result.Unreachable
        assertEquals(port, r.port)
        assertTrue("失败原因不能是空串", r.detail.isNotBlank())
        assertTrue("必须在超时上限附近返回，不能挂住；实际 ${cost}ms", cost < 6_000)
    }

    @Test
    fun schemeDecidesDefaultPort() {
        // 不实际连接，只验证端口推断：用一个必然不可达的保留地址，看结果里的 port
        val https = SchoolReachability.probe("https://192.0.2.1/sso/login", timeoutMs = 300)
        assertTrue(https is SchoolReachability.Result.Unreachable)
        assertEquals("https 默认端口", 443, (https as SchoolReachability.Result.Unreachable).port)

        val http = SchoolReachability.probe("http://192.0.2.1/", timeoutMs = 300)
        assertTrue(http is SchoolReachability.Result.Unreachable)
        assertEquals("http 默认端口", 80, (http as SchoolReachability.Result.Unreachable).port)
    }

    @Test
    fun blankOrInvalidUrlIsSkippedSoWebViewStillTries() {
        assertTrue(SchoolReachability.probe("") is SchoolReachability.Result.Skipped)
        assertTrue(SchoolReachability.probe("not a url") is SchoolReachability.Result.Skipped)
    }
}