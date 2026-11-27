package dev.chronotable.core.async

import dev.chronotable.core.model.Course
import dev.chronotable.core.model.Semester
import dev.chronotable.core.model.Timetable
import dev.chronotable.core.store.NoCrypto
import dev.chronotable.core.store.Repo
import dev.chronotable.core.store.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/**
 * 并发契约的回归测试。
 *
 * 这一组测试存在的意义：本轮重构前的代码在下面每一条上都是**错的**
 * （自建线程池、无互斥写同一文件、抓取实例持有可变诊断、bootstrap 覆盖导航状态）。
 *
 * 所有测试都套了 `withTimeout`：一旦有人把逻辑写成"互相等待"，
 * 这里是**失败**而不是把整个测试进程挂住。
 */
class ConcurrencyTest {

    private val dir: File = Files.createTempDirectory("chronotable-repo").toFile()
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.IO)

    @After
    fun tearDown() {
        job.cancel()
        dir.deleteRecursively()
    }

    @Test
    fun keyedLockSerializesSameKey() = runBlocking {
        withTimeout(10_000) {
            val keyed = KeyedLock<String>()
            val aOrder = ArrayList<Int>()
            val bOrder = ArrayList<Int>()
            val counter = AtomicInteger()

            val a = scope.async {
                repeat(20) {
                    keyed.withLock("A") {
                        aOrder += counter.getAndIncrement()
                        delay(1)
                    }
                }
            }
            val b = scope.async {
                repeat(20) {
                    keyed.withLock("B") {
                        bOrder += counter.getAndIncrement()
                        delay(1)
                    }
                }
            }
            listOf(a, b).awaitAll()

            // 同一把锁的临界区不能交错
            assertEquals(aOrder.sorted(), aOrder)
            assertEquals(bOrder.sorted(), bOrder)
            assertEquals(40, aOrder.size + bOrder.size)
        }
    }

    @Test
    fun singleFlightDedupesConcurrentRuns() = runBlocking {
        withTimeout(10_000) {
            val flight = SingleFlight(SingleFlight.Mode.DEDUPE)
            val runs = AtomicInteger()
            val gate = CompletableDeferred<Unit>()

            val workers = (1..8).map {
                scope.async {
                    // 用 workers 自己的 Job 跑：block 内部 await 外层 Job 会死锁（经典的 worker 陷阱）
                    flight.run(scope) {
                        runs.incrementAndGet()
                        gate.await()
                    }
                }
            }
            delay(100)
            // 第一个还卡在 gate 上，后来的都在等它，不应该再执行 block
            assertEquals(1, runs.get())
            gate.complete(Unit)
            workers.awaitAll()
            assertEquals(1, runs.get())

            // 结束之后可以再跑
            flight.run(scope) { runs.incrementAndGet() }
            assertEquals(2, runs.get())
        }
    }

    /**
     * 确定性版本的"并发去重"：先起一个，等它真的开始跑了，再起第二个。
     * 上一条测试依赖调度顺序（可能第一个还没开始跑就被后一个顶替），这一条不依赖。
     */
    @Test
    fun singleFlightDedupesAfterFirstStarted() = runBlocking {
        withTimeout(10_000) {
            val flight = SingleFlight(SingleFlight.Mode.DEDUPE)
            val runs = AtomicInteger()
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()

            val first = scope.async {
                flight.run(this) {
                    runs.incrementAndGet()
                    started.complete(Unit)
                    release.await()
                }
            }
            started.await() // 第一个已经进入 block
            val second = scope.async {
                flight.run(this) {
                    runs.incrementAndGet()
                }
            }
            delay(100)
            assertEquals("第二个调用必须等第一个，不能再跑一次", 1, runs.get())
            release.complete(Unit)
            listOf(first, second).awaitAll()
            assertEquals(1, runs.get())
        }
    }

    @Test
    fun singleFlightRestartReplacesRunning() = runBlocking {
        withTimeout(10_000) {
            val flight = SingleFlight(SingleFlight.Mode.RESTART)
            val started = AtomicInteger()
            val first = scope.launch {
                flight.run(this) {
                    started.incrementAndGet()
                    delay(30_000) // 会被后来者取消
                }
            }
            delay(100)
            flight.run(scope) { started.incrementAndGet() }
            assertEquals(2, started.get())
            first.cancel()
        }
    }

    /** 作用域被取消后，排队等待的人必须能返回（旧写法会在这里永久挂住） */
    @Test
    fun singleFlightDoesNotHangWhenScopeCancelled() = runBlocking {
        withTimeout(5_000) {
            val inner = Job()
            val innerScope = CoroutineScope(inner + Dispatchers.IO)
            val flight = SingleFlight(SingleFlight.Mode.DEDUPE)
            val waiter = scope.async {
                flight.run(innerScope) { delay(30_000) }
            }
            delay(100)
            inner.cancel()
            // 等待者收到取消信号是正常的；关键是**不能挂住**
            runCatching { waiter.await() }
            assertTrue(waiter.isCompleted)
            assertTrue(!flight.isRunning)
        }
    }

    @Test
    fun repoWritesAreSerializedAndLatestWins() = runBlocking {
        withTimeout(20_000) {
            val repo = Repo(dir, NoCrypto, scope)
            // 注意：saveSettings() 本身返回 Job。`async { saveSettings(...) }` 得到的是
            // Deferred<Job>，awaitAll() 只等到「Job 已被创建」，并不等于写盘完成 ——
            // 这里曾经因此偶发失败（final 被更早的 id-N 覆盖）。必须显式 join 每个 Job。
            (1..30).map { i ->
                scope.async { repo.saveSettings(Settings(lastStudentId = "id-$i")) }
            }.awaitAll().forEach { it.join() }
            repo.saveSettings(Settings(lastStudentId = "final")).join()
            assertEquals("final", repo.readSettings().lastStudentId)
        }
    }

    @Test
    fun repoRoundTripKeepsIndexConsistent() = runBlocking {
        withTimeout(10_000) {
            val t = Timetable(
                semester = Semester(name = "S", firstMonday = "2026-08-31"),
                courses = listOf(
                    Course(1, "A", weekday = 0, startSlot = 1, endSlot = 2, weeks = listOf(1, 2)),
                    Course(2, "B", weekday = 2, startSlot = 3, endSlot = 4, weeks = listOf(2)),
                ),
            )
            val repo = Repo(dir, NoCrypto, scope)
            repo.saveTimetable(t).join()
            val back = Repo(dir, NoCrypto, scope).readTimetable()!!
            assertEquals(t.courses, back.courses)
            assertEquals(listOf("A", "B"), back.coursesIn(2).map { it.name })
            assertEquals(listOf("A"), back.coursesIn(1).map { it.name })
            assertTrue(back.coursesIn(9).isEmpty())
        }
    }

    @Test
    fun emptyWeekListMeansEveryWeek() = runBlocking {
        withTimeout(10_000) {
            val t = Timetable(
                courses = listOf(
                    Course(1, "Every", weekday = 0, startSlot = 1, endSlot = 1, weeks = emptyList()),
                    Course(2, "Odd", weekday = 0, startSlot = 3, endSlot = 3, weeks = listOf(1, 3)),
                ),
            )
            assertEquals(listOf("Every", "Odd"), t.coursesIn(3).map { it.name })
            assertEquals(listOf("Every"), t.coursesIn(4).map { it.name })
        }
    }

    @Test
    fun clearRemovesEverything() = runBlocking {
        withTimeout(10_000) {
            val repo = Repo(dir, NoCrypto, scope)
            repo.saveSettings(Settings(lastStudentId = "x")).join()
            repo.saveTimetable(
                Timetable(courses = listOf(Course(1, "A", weekday = 0, startSlot = 1, endSlot = 1, weeks = listOf(1)))),
            ).join()
            repo.clearAll()
            assertEquals(Settings(), repo.readSettings())
            assertNull(repo.readTimetable())
        }
    }
}