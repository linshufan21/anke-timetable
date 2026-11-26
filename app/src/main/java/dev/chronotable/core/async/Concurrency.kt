package dev.chronotable.core.async

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * 应用级线程纪律 —— **全项目只有这里决定"什么跑在哪个线程上"**。
 *
 * 之前的问题：`StateStore` 自建了一个 3 线程池 + 一个等待线程，`Repo` 又自建了一个单线程池，
 * 三套线程互相等待，冷启动要两次跨线程往返，而且并发写同一个 JSON 文件没有互斥。
 *
 * 现在的规则只有两条：
 *  1. **IO 一律走 [AppDispatchers.io]**，不再自建线程池 —— 文件小、频率低，
 *     共享的弹性池比固定池更省线程，也天然不会"自己等自己"；
 *  2. **同一个文件的写操作串行**：见 [KeyedLock]。不同文件之间的写互不阻塞。
 */
object AppDispatchers {
    /** 磁盘 / 网络：任何可能阻塞的调用都必须切到这里 */
    val io: CoroutineDispatcher get() = Dispatchers.IO

    /** 纯计算（解析、索引构建）：耗时可观时切换，避免掉帧 */
    val compute: CoroutineDispatcher get() = Dispatchers.Default
}

/**
 * 按 key 串行的互斥器。
 *
 * 典型用法：三个文件各自一把锁，`saveSettings` 和 `saveCookies` 互不等待，
 * 但两个 `saveSettings` 一定先后执行（否则旧内容可能后落盘，把新内容覆盖掉）。
 */
class KeyedLock<K : Any> {

    private val locks = ConcurrentHashMap<K, Mutex>()

    fun mutexOf(key: K): Mutex = locks.computeIfAbsent(key) { Mutex() }

    suspend fun <T> withLock(key: K, block: suspend () -> T): T = mutexOf(key).withLock { block() }
}

/**
 * 应用级协程作用域：**只放与应用同生命周期的工作**（落盘、缓存预热）。
 *
 * 让"写盘"这种不该被界面销毁打断的事情不依赖 `viewModelScope`；
 * 又比 `GlobalScope` 干净：进程退出时 [close] 一次取消干净。
 */
object AppScope {
    private val supervisor = SupervisorJob()
    val scope: CoroutineScope = CoroutineScope(supervisor + Dispatchers.Default)

    /** 启动一个后台任务（立即返回） */
    fun launch(block: suspend CoroutineScope.() -> Unit): Job = scope.launch(block = block)

    fun close() = supervisor.cancel()
}

/**
 * 同一件事"同时只有一个在跑"。
 *
 * 场景：用户连点三次"刷新"。旧实现会同时跑三个网络任务 —— 三条诊断日志互相覆盖、
 * 三次落盘竞争文件顺序、晚完成的旧请求还会把界面状态写回去。现在：
 *
 * | 模式 | 运行中再次 [run] | 适用 |
 * |---|---|---|
 * | [Mode.DEDUPE] | 直接等正在跑的那一次，不重复执行 | 刷新课表、在线探测 |
 * | [Mode.RESTART] | 取消正在跑的，立刻用新参数跑一次 | 参数会变的后台任务 |
 *
 * 实现上用 [Deferred] 而不是 `Job`：
 *  - `Job.isActive` 在"代码跑完了、还没来得及清理"的窗口里仍可能为 true，
 *    只靠它判断会让排队者去 `join` 一个已经结束的任务，然后**又去执行一遍 block**；
 *  - [Deferred] 有明确"已完工"的语义（[Deferred.isCompleted]），不存在这个窗口。
 *
 * **不会挂死**：任务跑在传入的作用域上，作用域被取消时任务进入完成态，
 * 所有 `await()` 都会返回。
 */
class SingleFlight(private val mode: Mode = Mode.DEDUPE) {

    enum class Mode { DEDUPE, RESTART }

    private val mutex = Mutex()
    private var current: Deferred<Unit>? = null

    /** 界面据此显示"加载中"，不必再单独维护一份布尔状态 */
    val isRunning: Boolean get() = current?.isActive == true

    suspend fun run(rawScope: CoroutineScope, block: suspend () -> Unit) {
        // 在锁**内**只做决定，不做任何等待：await / cancel 都会挂起，
        // 或同步执行被取消任务的代码，放在锁内容易和 block 里的状态更新互相等待。
        var join: Deferred<Unit>? = null
        val mine = mutex.withLock {
            val existing = current
            when {
                existing == null || existing.isCompleted -> newTask(rawScope, block)
                mode == Mode.DEDUPE -> {
                    join = existing
                    null
                }
                else -> { // RESTART：旧任务让位，新任务立刻顶上（原子替换，不留空窗）
                    existing.cancel()
                    newTask(rawScope, block)
                }
            }
        }
        if (mine != null) {
            mine.await()
            return
        }
        join?.let {
            runCatching { it.await() }
        }
    }

    private fun newTask(rawScope: CoroutineScope, block: suspend () -> Unit): Deferred<Unit> =
        rawScope.async {
            // 异常要"被看见"但不能中断业务：吞掉，所有等待者都正常返回
            runCatching { block() }
            Unit
        }.also { current = it }
}