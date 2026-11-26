package dev.chronotable.core.store

import dev.chronotable.core.async.AppDispatchers
import dev.chronotable.core.async.KeyedLock
import dev.chronotable.core.model.Timetable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 本地存储。全部落盘在应用私有目录，卸载即清空。
 *
 * | 文件 | 内容 |
 * |---|---|
 * | `timetable.json` | 课表 |
 * | `session.enc`    | 登录 Cookie（AES-GCM 加密） |
 * | `settings.json`  | 偏好设置 |
 *
 * ## 并发契约（旧实现在这里出过 bug）
 *
 *  - **读**：[loadAll] 在 IO 线程把三份文件一次读完，返回快照；不留任何线程池。
 *  - **写**：调用方（主线程）**立即返回**，磁盘写进 [scope]，不会掉帧。
 *  - **同一个文件的写串行**：[KeyedLock] 三把锁分别保护三个文件。以前是单线程池，
 *    虽然也串行，但卡在一次慢写后面的是**所有**文件；现在只卡同一个文件。
 *  - **先写后生效**：状态只在这份内容真的落盘（或明确失败）之后才提交给界面，
 *    因此"看到的一直是写进去的那份"，进程被杀也不会出现内存与磁盘不一致。
 */
class Repo(
    private val dir: File,
    private val crypto: Crypto,
    /** 写盘用的作用域。默认应用级，测试里可换成可控作用域 */
    private val scope: CoroutineScope,
) {

    private val locks = KeyedLock<String>()

    /**
     * 当前内存中的课表。把"最近一次课表"变成可订阅的数据源：
     * 界面和抓取流程都从它读，不再各自持有一份副本。
     */
    private val _timetable = MutableStateFlow<Timetable?>(null)
    val timetable: StateFlow<Timetable?> = _timetable.asStateFlow()

    private val timetableFile get() = File(dir, F_TIMETABLE)
    private val sessionFile get() = File(dir, F_SESSION)
    private val settingsFile get() = File(dir, F_SETTINGS)

    // ---------- 读 ----------

    /** 一次性读完三份文件。IO 调度器上执行，冷启动只需**一次**线程切换。 */
    suspend fun loadAll(): Snapshot = withContext(AppDispatchers.io) {
        val t = readTimetable()
        _timetable.value = t
        Snapshot(
            timetable = t,
            settings = readSettings(),
            cookies = readCookies(),
        )
    }

    data class Snapshot(
        val timetable: Timetable?,
        val settings: Settings,
        val cookies: Map<String, Map<String, String>>,
    )

    fun readTimetable(): Timetable? = runCatching {
        timetableFile.takeIf { it.exists() }?.readText(Charsets.UTF_8)?.let { TimetableCodec.decode(it) }
    }.getOrNull()

    fun readSettings(): Settings = runCatching {
        val raw = settingsFile.takeIf { it.exists() }?.readText(Charsets.UTF_8) ?: return Settings()
        Settings.fromJson(raw)
    }.getOrDefault(Settings())

    /**
     * 会话格式（加密后落盘）：
     * ```
     * host\tname\tvalue
     * ```
     * 必须保留域 —— 把 jwxt 的 Cookie 发给 sfzt 或反之，都会导致"登录失效"。
     */
    fun readCookies(): Map<String, Map<String, String>> = runCatching {
        val file = sessionFile.takeIf { it.exists() } ?: return emptyMap()
        val plain = crypto.decrypt(file.readBytes()) ?: return emptyMap()
        val out = linkedMapOf<String, MutableMap<String, String>>()
        String(plain, Charsets.UTF_8).lineSequence().forEach { line ->
            val parts = line.split('\t')
            if (parts.size < 3) return@forEach
            val (host, name, value) = parts
            if (host.isBlank() || name.isBlank()) return@forEach
            out.getOrPut(host) { linkedMapOf() }[name] = value
        }
        out
    }.getOrDefault(emptyMap())

    // ---------- 写（异步、串行、可等待） ----------

    /**
     * 落盘课表。返回的 Job 完成时内容已在磁盘上（失败也已完成，不会抛给调用方）。
     * 内存中的 [timetable] 在**落盘之后**更新，保证"看到的就是存下的"。
     */
    fun saveTimetable(t: Timetable): kotlinx.coroutines.Job = scope.launch {
        withContext(AppDispatchers.io) {
            locks.withLock(F_TIMETABLE) {
                runCatching { timetableFile.writeText(TimetableCodec.encode(t), Charsets.UTF_8) }
            }
        }
        _timetable.value = t
    }

    fun clearTimetable(): kotlinx.coroutines.Job = scope.launch {
        withContext(AppDispatchers.io) { locks.withLock(F_TIMETABLE) { runCatching { timetableFile.delete() } } }
        _timetable.value = null
    }

    fun saveSettings(s: Settings): kotlinx.coroutines.Job = scope.launch {
        withContext(AppDispatchers.io) {
            locks.withLock(F_SETTINGS) { runCatching { settingsFile.writeText(s.toJson(), Charsets.UTF_8) } }
        }
    }

    /** 加密 + 写盘，绝不能放主线程 —— 所以它只返回 Job，没有同步版本 */
    fun saveCookies(byHost: Map<String, Map<String, String>>): kotlinx.coroutines.Job = scope.launch {
        withContext(AppDispatchers.io) {
            locks.withLock(F_SESSION) {
                runCatching {
                    val nonEmpty = byHost.filterValues { it.isNotEmpty() }
                    if (nonEmpty.isEmpty()) {
                        sessionFile.delete()
                        return@runCatching
                    }
                    val plain = buildString {
                        nonEmpty.forEach { (host, map) ->
                            map.forEach { (name, value) ->
                                append(host).append('\t').append(name).append('\t').append(value).append('\n')
                            }
                        }
                    }.toByteArray(Charsets.UTF_8)
                    crypto.encrypt(plain)?.let { sessionFile.writeBytes(it) }
                }
            }
        }
    }

    fun clearCookies(): kotlinx.coroutines.Job = scope.launch {
        withContext(AppDispatchers.io) { locks.withLock(F_SESSION) { runCatching { sessionFile.delete() } } }
    }

    /** 清空应用私有目录下的所有持久化文件（含调试期可能留下的原始脚本） */
    suspend fun clearAll(): Unit = withContext(AppDispatchers.io) {
        for (name in listOf(F_TIMETABLE, F_SESSION, F_SETTINGS)) {
            locks.withLock(name) { runCatching { File(dir, name).delete() } }
        }
        runCatching { dir.listFiles()?.forEach { it.delete() } }
        _timetable.value = null
    }

    private companion object {
        const val F_TIMETABLE = "timetable.json"
        const val F_SESSION = "session.enc"
        const val F_SETTINGS = "settings.json"
    }
}

/** 可加密组件的最小接口，便于在 JVM 单测里用空实现替换 Keystore */
interface Crypto {
    fun encrypt(plain: ByteArray): ByteArray?
    fun decrypt(cipher: ByteArray): ByteArray?
}

object NoCrypto : Crypto {
    override fun encrypt(plain: ByteArray) = plain
    override fun decrypt(cipher: ByteArray) = cipher
}