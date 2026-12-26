package com.vibeify.app

import android.content.Context
import java.io.File
import java.util.concurrent.Executors

/**
 * Local-only error monitoring and usage counters. No paid service, no
 * network, nothing leaves the phone: events are appended to a capped
 * file in filesDir (diagnostics.log, trimmed to the last ~32 KB) that
 * can be inspected while debugging. Event names are fixed labels only -
 * never song titles, search text, emails or other personal data.
 *
 * The uncaught-exception handler records the crash, then delegates to
 * the previous handler so Android still shows its normal crash flow;
 * it never swallows a crash or keeps a broken process alive.
 */
object Diagnostics {
    private const val MAX_BYTES = 64 * 1024
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "vibeify-diagnostics").apply { isDaemon = true }
    }
    @Volatile private var logFile: File? = null
    @Volatile private var installed = false

    fun install(ctx: Context) {
        if (installed) return
        installed = true
        try {
            logFile = File(ctx.filesDir, "diagnostics.log")
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                // Synchronous best-effort write: the process is about to die,
                // so the background executor may never run.
                try {
                    // Class + top frames only (no user data), so the
                    // exact startup failure can be read from the phone
                    // instead of guessed at after the fact.
                    val frames = error.stackTrace.take(8)
                        .joinToString(" | ") {
                            "${it.className}.${it.methodName}:${it.lineNumber}" }
                    logFile?.appendText(
                        "${System.currentTimeMillis()} crash " +
                            "${error.javaClass.name} ${error.message} $frames\n")
                } catch (e: Throwable) { }
                previous?.uncaughtException(thread, error)
            }
            event("app_start_v${BuildConfig.VERSION_CODE}")
        } catch (e: Throwable) { }
    }

    /** Record a fixed-label event, e.g. "play", "api_search_failed_429". */
    fun event(name: String) {
        val file = logFile ?: return
        // Labels only: strip anything that is not a safe label character.
        val safe = name.replace(Regex("[^A-Za-z0-9_.-]"), "_").take(80)
        if (safe.isBlank()) return
        try {
            io.execute {
                try {
                    file.appendText("${System.currentTimeMillis()} $safe\n")
                    if (file.length() > MAX_BYTES) {
                        val tail = file.readText().takeLast(MAX_BYTES / 2)
                        file.writeText(tail.substringAfter('\n', tail))
                    }
                } catch (e: Throwable) { }
            }
        } catch (e: Throwable) { }
    }
}
