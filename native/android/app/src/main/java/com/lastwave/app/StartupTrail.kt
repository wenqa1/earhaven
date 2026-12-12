package com.lastwave.app

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.os.Trace
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Minimal launch-stage breadcrumbs and timing for startup diagnosis.
 *
 *  A cold-start crash that escapes every handler (native kill, graphics-layer
 *  failure, pre-provider fault) leaves no stack anywhere. These markers are
 *  flushed to disk at each startup stage, so the next launch — or a
 *  diagnostics export — shows exactly how far the dead process got.
 *  Retention is [com.lastwave.app.diagnostics.core.Retention.KEEP_LAUNCHES];
 *  every call is exception-proof.
 *
 *  Timing: every mark logs `stage=<name> deltaMs=<since previous>
 *  totalMs=<since process start>` to logcat under [TAG], and the same pair is
 *  appended to the on-disk trail. Durations are measured from
 *  [Process.getStartElapsedRealtime], so "total" is the true cold-start cost,
 *  not just time since [begin]. [timed]/[timedSuspend] additionally emit
 *  `android.os.Trace` slices (visible in Perfetto/systrace and harmless when
 *  tracing is off), and [begin] opens one async `startup:coldStart` slice that
 *  [finish] closes at the first drawn frame. Everything here is deliberately
 *  cheap: a handful of string logs per launch and, for long IO spans, two
 *  small appends on that IO thread. */
object StartupTrail {

    /** Single logcat tag for launch stages; filter with `adb logcat -s EarHavenStartup`. */
    const val TAG = "EarHavenStartup"

    private const val LOG_FILE_NAME = "lastwave_startup_trail.log"
    private const val TRACE_PREFIX = "startup:"
    private const val COLD_START_TRACE = "${TRACE_PREFIX}coldStart"
    private val MAX_LAUNCHES_KEPT = com.lastwave.app.diagnostics.core.Retention.KEEP_LAUNCHES

    @Volatile private var logFile: File? = null

    /** `elapsedRealtime()` at process creation; 0 until [begin] resolves it. */
    private val processStartElapsedMs = AtomicLong(0L)
    private val lastMarkElapsedMs = AtomicLong(0L)
    private val asyncCookie = AtomicInteger(0)

    @Volatile private var coldStartCookie = -1

    @Synchronized
    fun begin(context: Context) {
        val now = SystemClock.elapsedRealtime()
        // Older platforms (and a process that somehow missed a start stamp)
        // fall back to "now", which makes every duration relative to begin().
        val processStart = runCatching { Process.getStartElapsedRealtime() }.getOrDefault(0L)
        processStartElapsedMs.set(if (processStart in 1 until now) processStart else now)
        lastMarkElapsedMs.set(now)
        runCatching {
            val file = File(context.applicationInfo.dataDir, LOG_FILE_NAME).also { logFile = it }
            val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
            val previous = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull().orEmpty()
            val launches = previous.joinToString("\n").split("--- launch ").drop(1)
            val kept = launches.takeLast(MAX_LAUNCHES_KEPT - 1)
                .joinToString("") { "--- launch $it\n" }
            file.writeText("$kept--- launch $stamp pid=${Process.myPid()}\n")
        }
        coldStartCookie = asyncCookie.incrementAndGet()
        runCatching { Trace.beginAsyncSection(COLD_START_TRACE, coldStartCookie) }
        android.util.Log.i(
            TAG,
            "launch pid=${Process.myPid()} processAgeMs=${now - processStartElapsedMs.get()}",
        )
    }

    /** Records a startup breadcrumb, its duration since the previous mark, and
     *  its distance from process start. [detail] is appended verbatim when set. */
    fun mark(stage: String, detail: String? = null) {
        val now = SystemClock.elapsedRealtime()
        val previous = lastMarkElapsedMs.getAndSet(now)
        val total = totalSinceProcessStart(now)
        val delta = (now - previous).coerceAtLeast(0L)
        val suffix = detail?.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()
        // A zero-length balanced section marks the instant without needing a
        // later end call, so it cannot unbalance a surrounding slice.
        runCatching {
            Trace.beginSection(TRACE_PREFIX + stage)
            Trace.endSection()
        }
        android.util.Log.i(TAG, "stage=$stage deltaMs=$delta totalMs=$total$suffix")
        appendTrail(stage, "+${delta}ms t=${total}ms$suffix")
    }

    /** Times [block] as a `Trace` slice and logs one line when it returns.
     *  Use for synchronous startup work on any thread. */
    fun <T> timed(stage: String, block: () -> T): T {
        val start = SystemClock.elapsedRealtime()
        runCatching { Trace.beginSection(TRACE_PREFIX + stage) }
        try {
            return block()
        } finally {
            runCatching { Trace.endSection() }
            recordSpan(stage, start)
        }
    }

    /** Times a suspending span (cross-thread safe via async `Trace` slices).
     *  Logs the start too, so a scan that stalls or dies mid-way is visible. */
    suspend fun <T> timedSuspend(stage: String, block: suspend () -> T): T {
        val traceName = TRACE_PREFIX + stage
        val cookie = asyncCookie.incrementAndGet()
        val start = SystemClock.elapsedRealtime()
        runCatching { Trace.beginAsyncSection(traceName, cookie) }
        mark("$stage.start")
        try {
            return block()
        } finally {
            runCatching { Trace.endAsyncSection(traceName, cookie) }
            recordSpan(stage, start)
        }
    }

    /** Closes the launch: records [stage] (first drawn frame by default) and,
     *  once per [begin], ends the `startup:coldStart` async slice and records
     *  the total cold-start time.
     *
     *  An activity recreated in the same process (for example after a locale
     *  change calls `recreate()`) reaches its first pre-draw again. Only the
     *  first frame after [begin] completes the cold start, so a recreation
     *  adds no second `coldStart.complete` whose duration would include all
     *  elapsed process uptime. */
    fun finish(stage: String = "activity.firstFrame") {
        mark(stage)
        val cookie = coldStartCookie
        if (cookie < 0) return
        coldStartCookie = -1
        runCatching { Trace.endAsyncSection(COLD_START_TRACE, cookie) }
        val total = totalSinceProcessStart(SystemClock.elapsedRealtime())
        android.util.Log.i(TAG, "stage=coldStart.complete totalMs=$total")
        appendTrail("coldStart.complete", "t=${total}ms")
    }

    fun readTail(maxLines: Int = 60): String = runCatching {
        val file = logFile ?: return "(startup trail unavailable)"
        readTailLines(file, maxLines)
    }.getOrElse { "(startup trail unreadable: ${it.message})" }

    /** Context-based read for callers (diagnostics export) that never stored the file handle. */
    fun readTail(context: Context, maxLines: Int = 60): String = runCatching {
        readTailLines(File(context.applicationInfo.dataDir, LOG_FILE_NAME), maxLines)
    }.getOrElse { "(startup trail unreadable: ${it.message})" }

    private fun recordSpan(stage: String, start: Long) {
        val now = SystemClock.elapsedRealtime()
        lastMarkElapsedMs.set(now)
        val duration = (now - start).coerceAtLeast(0L)
        val total = totalSinceProcessStart(now)
        android.util.Log.i(TAG, "stage=$stage durationMs=$duration totalMs=$total")
        appendTrail(stage, "duration=${duration}ms t=${total}ms")
    }

    private fun totalSinceProcessStart(now: Long): Long {
        val origin = processStartElapsedMs.get()
        return if (origin <= 0L) 0L else (now - origin).coerceAtLeast(0L)
    }

    private fun appendTrail(stage: String, suffix: String) {
        runCatching {
            val file = logFile ?: return
            val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
            synchronized(this@StartupTrail) {
                file.appendText("$stamp $stage $suffix\n")
            }
        }
    }

    private fun readTailLines(file: File, maxLines: Int): String {
        if (!file.exists()) return "(no startup trail)"
        return file.readLines(Charsets.UTF_8).takeLast(maxLines)
            .joinToString("\n").ifBlank { "(empty startup trail)" }
    }
}
