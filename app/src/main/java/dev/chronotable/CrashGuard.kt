package dev.chronotable

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 崩溃兜底（B-02）。
 *
 * ## 为什么需要
 *
 * 原先 `MainActivity` 外没有任何未捕获异常处理：任何一处 `WebView(ctx)` 构造失败
 * （`MissingWebViewPackageException`，华为鸿蒙 / 部分魔改 ROM 会禁用系统 WebView）、
 * 任何一处 Compose 测量期异常，都会直接闪退，且**用户和开发者都拿不到任何信息**。
 *
 * ## 做什么
 *
 *  1. `Application.onCreate` 里装一个 `Thread.setDefaultUncaughtExceptionHandler`；
 *  2. 异常先落到 `filesDir/logs/crash-<时间>.txt`（只保留最近 [MAX_FILES] 份，单份 ≤ [MAX_BYTES]）；
 *  3. 再交回系统原来的 handler —— **绝不吞异常**，进程该死还是死，
 *     只是死之前留下一份可以被"技术细节"面板读出来的证据。
 *
 * 日志里不写学号、密码、Cookie 值：只写设备型号、版本号与堆栈。
 */
object CrashGuard {

    private const val MAX_FILES = 3
    private const val MAX_BYTES = 32 * 1024
    private const val DIR = "logs"

    @Volatile
    private var installed = false

    fun install(app: Context) {
        if (installed) return
        installed = true
        val appContext = app.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { record(appContext, thread, error) }
            if (previous != null) {
                previous.uncaughtException(thread, error)
            } else {
                android.os.Process.killProcess(android.os.Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
    }

    /** 最近一次崩溃的路径（没有就返回 null），供诊断面板展示 */
    fun latestLog(context: Context): File? =
        logsDir(context).listFiles()?.filter { it.name.startsWith("crash-") }?.maxByOrNull { it.name }

    fun logsDir(context: Context): File = File(context.filesDir, DIR).apply { runCatching { mkdirs() } }

    private fun record(context: Context, thread: Thread, error: Throwable) = runCatching {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val dir = logsDir(context)
        val text = buildString {
            appendLine("time=$stamp")
            appendLine("thread=${thread.name}")
            appendLine("device=${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
            appendLine("sdk=${android.os.Build.VERSION.SDK_INT}")
            appendLine("app=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE})")
            appendLine("---")
            val sw = StringWriter()
            error.printStackTrace(PrintWriter(sw))
            append(sw.toString().take(MAX_BYTES))
        }
        File(dir, "crash-$stamp.txt").writeText(text)
        trim(dir)
    }

    private fun trim(dir: File) {
        val files = dir.listFiles()?.filter { it.name.startsWith("crash-") }?.sortedByDescending { it.name }.orEmpty()
        files.drop(MAX_FILES).forEach { runCatching { it.delete() } }
    }
}