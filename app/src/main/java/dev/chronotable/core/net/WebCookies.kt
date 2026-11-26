package dev.chronotable.core.net

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.webkit.CookieManager
import java.io.File

/**
 * 从 WebView 取出登录后的 Cookie，**保留域名作用域**。
 *
 * ## 为什么不能只用 CookieManager.getCookie()
 *
 * 这是本项目踩过最深的坑。`CookieManager.getCookie(url)` 在 WebView 里并不可靠：
 * 它读的是一份与网络栈分离的副本，页面跳转后常常**还没同步完**，于是返回
 * 空字符串或残缺的结果。实测：Cookie 数据库里明明有 4 条
 * （sfzt 的 `JSESSIONID`/`CASTGC` + jwxt 的 `GSESSIONID`/`JSESSIONID`），
 * 但 `getCookie("https://jwxt...")` 只返回 1 条 —— 拿这条残缺会话去请求课表，
 * 教务系统当然认为未登录，于是表现为「登录失效」。
 *
 * ## 现在的做法
 *
 * 1. 先调 `flush()` 把内存里的 Cookie 刷进磁盘；
 * 2. **直接只读打开** WebView 的 `Cookies` SQLite 库，按 `host_key` 精确分组；
 * 3. 库读不出来（厂商定制、加密）时，退回 `getCookie`，并多试几个 URL 形态兜底。
 *
 * 只读打开、不写入、不修改系统任何数据。
 */
object WebCookies {

    /** 需要参与会话的域名 */
    val SCHOOL_HOSTS = listOf(
        "jwxt.ahstu.edu.cn",
        "sfzt.ahstu.edu.cn",
        "www.ahstu.edu.cn",
        "ahstu.edu.cn",
    )

    data class Entry(val name: String, val value: String, val domain: String)

    /**
     * 上一次采集走的是哪条路径，用于诊断。
     *
     * `@Volatile`：写入在 IO 线程（`snapshot` 被 `executor` 调用），
     * 读取在主线程（`LoginUseCase.onCookies`），没有它就没有可见性保证（M-06 / M-07）。
     */
    @Volatile
    var lastSource: String = "未采集"
        private set

    /**
     * @param context 用来定位 app_webview 目录；传 null 则只用 CookieManager
     */
    fun snapshot(context: Context? = null): List<Entry> {
        runCatching { CookieManager.getInstance().flush() }

        var dbFailure = ""
        context?.let { ctx ->
            try {
                readDatabase(ctx)?.takeIf { it.isNotEmpty() }?.let {
                    lastSource = "数据库(${it.size} 条)"
                    return it
                }
            } catch (t: Throwable) {
                // 不吞错：记下"为什么没走成数据库"，失败面板里能直接看到
                // （各家 ROM 的 Chromium 表结构不同，典型是 no such column: encrypted_value）
                dbFailure = "DB失败(${t.javaClass.simpleName}: ${t.message.orEmpty().take(60)})"
            }
        }
        return fromCookieManager().also {
            lastSource = if (dbFailure.isBlank()) "CookieManager(${it.size} 条)" else "$dbFailure，改用CookieManager(${it.size} 条)"
        }
    }

    // ---------------------------------------------------------------- 数据库

    private fun readDatabase(context: Context): List<Entry>? {
        val dbFile = findCookieDb(context) ?: return null
        // 复制一份再读，避免锁住 WebView 正在用的库
        val copy = File(context.cacheDir, "cookies_ro.db")
        return runCatching {
            dbFile.copyTo(copy, overwrite = true)
            File(dbFile.parentFile, "Cookies-journal").takeIf { it.exists() }
                ?.copyTo(File(copy.parentFile, "cookies_ro.db-journal"), overwrite = true)

            val db = SQLiteDatabase.openDatabase(copy.path, null, SQLiteDatabase.OPEN_READONLY)
            db.use { d ->
                val out = mutableListOf<Entry>()
                d.rawQuery(
                    "SELECT host_key, name, value, encrypted_value FROM cookies",
                    null,
                ).use { c ->
                    while (c.moveToNext()) {
                        val host = SchoolHttp.normalizeHost(c.getString(0).orEmpty())
                        val name = c.getString(1).orEmpty()
                        var value = c.getString(2).orEmpty()
                        if (value.isBlank()) {
                            // 值被加密（部分机型）—— 解不了就跳过，后面用 CookieManager 兜底
                            value = ""
                        }
                        if (name.isBlank() || value.isBlank()) continue
                        if (SCHOOL_HOSTS.none { host == it || host.endsWith(".$it") }) continue
                        out += Entry(name, value, host)
                    }
                }
                out.distinctBy { it.domain + "\u0000" + it.name }
            }
        }.also { runCatching { copy.delete() } }.getOrNull()
    }

    private fun findCookieDb(context: Context): File? {
        val candidates = mutableListOf<File>()
        // 常规路径
        candidates += File(context.dataDir, "app_webview/Default/Cookies")
        candidates += File(context.dataDir, "app_webview/Cookies")
        // 部分 ROM / 多进程 WebView
        runCatching {
            File(context.dataDir, "app_webview").listFiles()?.forEach { f ->
                if (f.isDirectory) {
                    candidates += File(f, "Cookies")
                }
            }
        }
        candidates += File(context.dataDir, "app_webview_0/Default/Cookies")
        return candidates.firstOrNull { it.exists() && it.length() > 0 }
    }

    // ---------------------------------------------------------------- 兜底

    /**
     * `getCookie` 兜底：对每个域名试多种 URL 形态。
     * 有些实现只有在「带路径」的完整 URL 上才返回对应 Cookie。
     */
    private fun fromCookieManager(): List<Entry> {
        val cm = CookieManager.getInstance()
        val out = LinkedHashMap<String, Entry>()
        for (host in SCHOOL_HOSTS) {
            val urls = listOf(
                "https://$host/",
                "https://$host/eams/",
                "https://$host/sso/",
                "http://$host/",
            )
            for (u in urls) {
                val raw = runCatching { cm.getCookie(u) }.getOrNull().orEmpty()
                if (raw.isBlank()) continue
                raw.split(';').forEach { part ->
                    val i = part.indexOf('=')
                    if (i <= 0) return@forEach
                    val name = part.substring(0, i).trim()
                    val value = part.substring(i + 1).trim()
                    if (name.isEmpty() || value.isEmpty()) return@forEach
                    out[host + "\u0000" + name] = Entry(name, value, host)
                }
            }
        }
        return out.values.toList()
    }

    // ---------------------------------------------------------------- 工具

    fun byHost(entries: List<Entry>): Map<String, Map<String, String>> =
        entries.groupBy { SchoolHttp.normalizeHost(it.domain) }.mapValues { (_, list) -> list.associate { it.name to it.value } }

    fun hasSessionLike(entries: List<Entry>): Boolean = entries.any {
        it.name.contains("SESSION", true) ||
            it.name.equals("CASTGC", true) ||
            it.name.startsWith("MOD_", true) ||
            it.name.contains("TGC", true)
    }

    /** 诊断摘要：只给名字与长度，绝不输出值 */
    fun describe(entries: List<Entry>): String =
        if (entries.isEmpty()) "无 Cookie"
        else entries.joinToString(", ") { "${it.name}@${it.domain}(${it.value.length})" }

    fun clear() {
        val cm = CookieManager.getInstance()
        SCHOOL_HOSTS.forEach { host -> runCatching { cm.setCookie("https://$host", "") } }
        runCatching { cm.flush() }
    }
}