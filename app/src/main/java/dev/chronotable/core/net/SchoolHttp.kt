package dev.chronotable.core.net

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.Charset
import java.util.zip.GZIPInputStream

/** 一次 HTTP 响应（字符串体，已按 charset 解码） */
data class HttpResponse(
    val code: Int,
    val body: String,
    val url: String,
    val location: String?,
    val setCookies: List<String>,
) {
    val isRedirect: Boolean get() = code in 300..399
    val redirectsToLogin: Boolean
        get() {
            val loc = location.orEmpty().lowercase()
            return isRedirect && (loc.contains("/sso/") || loc.contains("/auth/") || loc.contains("login"))
        }
}

/**
 * 学校站点专用的极简 HTTP 客户端。
 *
 * 关键约束（这几点决定了登录能不能成功）：
 *  1. **Cookie 按域隔离**：jwxt 的 Cookie 只发给 jwxt，sfzt 的只发给 sfzt；
 *  2. **同域重定向自动跟随**，跨域（跳到统一身份认证）则不跟随，交回业务层；
 *  3. 完全模拟浏览器：正常 UA、带 Referer、跟随 302 的 Set-Cookie；
 *  4. 串行、低频 —— 不给学校服务器制造任何异常流量。
 */
class SchoolHttp(
    private val userAgent: String = UA_ANDROID,
    /**
     * 超时是构造参数而不是可变字段（H-03）。
     *
     * 旧实现是 `@Volatile var`：任何调用方随手一改，全局所有请求的行为都跟着漂；
     * 而且 `@Volatile` 只保证可见性，不保证"两个字段被一起改"的原子性。
     */
    private val connectTimeout: Int = DEFAULT_CONNECT_TIMEOUT,
    private val readTimeout: Int = DEFAULT_READ_TIMEOUT,
) {

    /**
     * host -> (cookieName -> value)。
     *
     * 并发：抓取可能在 IO 线程、Cookie 导入在主线程，两边都会碰这个 jar，
     * 所以用并发容器 + 每个域一把锁，避免 `HashMap` 在并发 put 时损坏（会静默丢 Cookie，
     * 表现为"明明登录了却说没登录"）。
     */
    private val jar = java.util.concurrent.ConcurrentHashMap<String, MutableMap<String, String>>()

    private fun slotOf(host: String): MutableMap<String, String> =
        jar.computeIfAbsent(host) { java.util.Collections.synchronizedMap(LinkedHashMap()) }

    fun get(url: String, follow: Boolean = true, referer: String? = null): HttpResponse =
        request("GET", url, null, null, follow, referer)

    fun postForm(url: String, form: Map<String, String>, referer: String? = null): HttpResponse {
        val body = form.entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }
        return request("POST", url, body.toByteArray(), "application/x-www-form-urlencoded; charset=UTF-8", true, referer)
    }

    // ---------------------------------------------------------------- Cookie

    fun exportCookies(): Map<String, MutableMap<String, String>> =
        jar.entries.associate { (k, v) -> k to synchronized(v) { LinkedHashMap(v) } }

    fun importCookies(byHost: Map<String, Map<String, String>>) {
        jar.clear()
        byHost.forEach { (host, map) ->
            if (map.isNotEmpty()) jar[hostKey(host)] = java.util.Collections.synchronizedMap(LinkedHashMap(map))
        }
    }

    fun clearCookies() = jar.clear()

    private fun hostKey(host: String): String = normalizeHost(host)

    /** 只带与目标域匹配的 Cookie（含其上级域，例如 .ahstu.edu.cn） */
    private fun cookieHeaderFor(url: String): String? {
        val host = runCatching { URL(url).host.lowercase() }.getOrNull() ?: return null
        val out = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        // 精确域优先，其次上级域
        val candidates = jar.keys
            .filter { k -> host == k || host.endsWith(".$k") }
            .sortedByDescending { it.length }
        for (key in candidates) {
            jar[key]?.forEach { (n, v) ->
                if (seen.add(n)) out += "$n=$v"
            }
        }
        return out.takeIf { it.isNotEmpty() }?.joinToString("; ")
    }

    // ---------------------------------------------------------------- 请求

    private fun request(
        method: String,
        url: String,
        body: ByteArray?,
        contentType: String?,
        follow: Boolean,
        referer: String?,
    ): HttpResponse {
        var current = url
        var hops = 0
        var ref = referer
        while (true) {
            val resp = once(method, current, body, contentType, ref)
            absorb(current, resp.setCookies)
            if (!follow || !resp.isRedirect) return resp
            val loc = resp.location ?: return resp
            hops++
            if (hops > 8) return resp
            val next = resolve(current, loc)
            val hostA = runCatching { URL(current).host }.getOrNull()
            val hostB = runCatching { URL(next).host }.getOrNull()
            // 跨域：不自动跟随（统一身份认证在另一个域名，需要用户交互）
            if (hostA != hostB) return resp.copy(url = next)
            ref = current
            current = next
        }
    }

    private fun once(
        method: String,
        url: String,
        body: ByteArray?,
        contentType: String?,
        referer: String?,
    ): HttpResponse {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            requestMethod = method
            connectTimeout = connectTimeout
            readTimeout = readTimeout
            setRequestProperty("User-Agent", userAgent)
            setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
            setRequestProperty("Accept-Encoding", "gzip")
            setRequestProperty("Upgrade-Insecure-Requests", "1")
            if (referer != null) setRequestProperty("Referer", referer)
            cookieHeaderFor(url)?.let { setRequestProperty("Cookie", it) }
            if (contentType != null) setRequestProperty("Content-Type", contentType)
            if (body != null) {
                doOutput = true
                setFixedLengthStreamingMode(body.size)
            }
        }
        try {
            if (body != null) conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            // 重定向时也必须读掉 body，否则连接不会释放
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val bytes = stream?.let { raw ->
                val s = if (conn.contentEncoding?.contains("gzip") == true) GZIPInputStream(raw) else raw
                s.use {
                    val buf = ByteArrayOutputStream()
                    it.copyTo(buf)
                    buf.toByteArray()
                }
            } ?: ByteArray(0)
            val headers = conn.headerFields ?: emptyMap()
            fun all(name: String) = headers.entries
                .filter { it.key.equals(name, true) }
                .flatMap { it.value }
            return HttpResponse(
                code = code,
                body = decode(bytes, conn.contentType),
                url = url,
                location = all("Location").firstOrNull(),
                setCookies = all("Set-Cookie"),
            )
        } finally {
            conn.disconnect()
        }
    }

    fun resolve(base: String, location: String): String =
        runCatching { java.net.URI(base).resolve(location).toString() }.getOrDefault(location)

    /** 把 Set-Cookie 写进对应域的槽位 */
    private fun absorb(url: String, setCookies: List<String>) {
        val requestHost = runCatching { URL(url).host.lowercase() }.getOrNull() ?: return
        for (raw in setCookies) {
            val parts = raw.split(';')
            val first = parts.firstOrNull()?.trim().orEmpty()
            val eq = first.indexOf('=')
            if (eq <= 0) continue
            val name = first.substring(0, eq).trim()
            var value = first.substring(eq + 1).trim()
            var domain = requestHost
            var expired = false
            for (attr in parts.drop(1)) {
                val a = attr.trim()
                val lower = a.lowercase()
                when {
                    lower.startsWith("domain=") -> {
                        domain = normalizeHost(a.substringAfter('=').trim())
                    }
                    lower.startsWith("max-age=") -> {
                        val age = a.substringAfter('=').trim().toLongOrNull() ?: 0L
                        if (age <= 0) expired = true
                    }
                    lower.startsWith("expires=") -> {
                        // 粗略判断已过期（过去的时间）
                        if (lower.contains("1970") || lower.contains("1969")) expired = true
                    }
                }
            }
            if (value == "null") value = ""
            val key = hostKey(domain)
            val slot = slotOf(key)
            if (expired || value.isEmpty()) slot.remove(name) else slot[name] = value
        }
    }

    private fun decode(bytes: ByteArray, contentType: String?): String {
        if (bytes.isEmpty()) return ""
        val declared = contentType
            ?.let { Regex("charset=([^;\\s]+)", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
            ?.trim('"', ' ')
        val sniffed = Regex("charset\\s*=\\s*[\"']?([\\w-]+)", RegexOption.IGNORE_CASE)
            .find(String(bytes, 0, minOf(bytes.size, 2048), Charsets.ISO_8859_1))
            ?.groupValues?.get(1)
        val candidates = listOfNotNull(declared, sniffed, "UTF-8", "GBK").map { charsetOf(it) }.distinct()
        for (cs in candidates) {
            val text = runCatching { String(bytes, cs) }.getOrNull() ?: continue
            if (!text.contains('\uFFFD')) return text
        }
        return String(bytes, charsetOf("GBK"))
    }

    companion object {
        /** 与系统 WebView 一致的移动端 UA —— 教务系统对桌面 UA 有时会返回不同的页面 */
        val UA_ANDROID: String =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/131.0.0.0 Mobile Safari/537.36"

        const val DEFAULT_CONNECT_TIMEOUT = 12_000
        const val DEFAULT_READ_TIMEOUT = 20_000

        /**
         * **全工程唯一的域名规范化规则**（M-07）。
         *
         * 旧实现有两套：`WebCookies` 只 `removePrefix(".")`，`SchoolHttp.hostKey`
         * 额外 `removePrefix("www.")`。于是 `www.ahstu.edu.cn` 的 Cookie 在
         * `byHost` → `importCookies` → `exportCookies` 往返之后域信息会漂移。
         */
        fun normalizeHost(host: String): String =
            host.trim().lowercase().removePrefix(".").removePrefix("www.")

        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

        fun charsetOf(name: String): Charset = when (name.uppercase()) {
            "GB2312", "GBK", "GB18030" -> Charset.forName("GBK")
            else -> runCatching { Charset.forName(name) }.getOrDefault(Charsets.UTF_8)
        }
    }
}