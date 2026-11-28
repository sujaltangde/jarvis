package com.jarvis.assistant.util

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import com.jarvis.assistant.BuildConfig
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local-only crash diagnostics (nothing is uploaded):
 *  - Java crashes: stack trace written to files/last_crash.txt by an uncaught-exception handler.
 *  - Native crashes / ANRs: read back from Android's ApplicationExitInfo (Android 11+).
 *  - Breadcrumbs: the risky stage that was running (wake word init, model load...), so a crash
 *    during wake-word start can switch the wake word off and the app stays usable.
 */
object CrashReporter {
    private const val TAG = "CrashReporter"
    private const val FILE = "last_crash.txt"
    private const val PREFS = "jarvis_crash"
    private const val KEY_STAGE = "stage"
    private const val KEY_LAST_EXIT_TS = "last_exit_ts"
    private const val KEY_WAKE_LOOP = "wake_loop_running"

    const val STAGE_SERVICE = "service_start"
    const val STAGE_KWS_INIT = "wake_word_init"
    const val STAGE_MODEL_LOAD = "model_load"

    /** [wakeRelated]: the crash happened while the wake word was starting or running. */
    data class Report(val text: String, val stage: String?, val wakeRelated: Boolean)

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val sw = StringWriter()
                error.printStackTrace(PrintWriter(sw))
                File(app.filesDir, FILE).writeText(
                    header(app) + "Java crash in thread \"${thread.name}\"\n" +
                        "Stage: ${currentStage(app) ?: "-"}\n\n" + sw.toString().take(12_000),
                )
            } catch (t: Throwable) {
                Log.e(TAG, "could not write crash file", t)
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Marks a risky stage as running (synchronous write so it survives a native crash). */
    fun enter(context: Context, stage: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_STAGE, stage).commit()
    }

    fun leave(context: Context, stage: String) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getString(KEY_STAGE, null) == stage) p.edit().remove(KEY_STAGE).commit()
    }

    /** Marks the wake-word audio loop as running / stopped (survives a native crash). */
    fun wakeLoop(context: Context, running: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_WAKE_LOOP, running).commit()
    }

    private fun currentStage(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_STAGE, null)

    /**
     * Call once at startup. Returns a report if the previous run crashed (and clears it).
     */
    fun takeReport(context: Context): Report? {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val staleStage = prefs.getString(KEY_STAGE, null)
        val wakeLoopWasRunning = prefs.getBoolean(KEY_WAKE_LOOP, false)
        prefs.edit().remove(KEY_STAGE).remove(KEY_WAKE_LOOP).commit()

        val sb = StringBuilder()
        val javaFile = File(app.filesDir, FILE)
        if (javaFile.isFile) {
            sb.append(runCatching { javaFile.readText() }.getOrDefault("")).append("\n")
            javaFile.delete()
        }
        var crashedNatively = false
        if (Build.VERSION.SDK_INT >= 30) {
            val exit = lastExitCrash(app, prefs.getLong(KEY_LAST_EXIT_TS, 0L))
            if (exit != null) {
                prefs.edit().putLong(KEY_LAST_EXIT_TS, exit.timestamp).apply()
                crashedNatively = exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE ||
                    exit.reason == ApplicationExitInfo.REASON_ANR
                if (sb.isEmpty()) sb.append(header(app))
                sb.append("Android exit reason: ").append(reasonName(exit.reason))
                    .append(" (status ").append(exit.status).append(")\n")
                    .append("When: ").append(fmt(exit.timestamp)).append("\n")
                    .append("Stage: ").append(staleStage ?: "-").append("\n")
                    .append("Description: ").append(exit.description ?: "-").append("\n")
                if (exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
                    nativeHints(exit)?.let { sb.append("\nNative details:\n").append(it).append('\n') }
                }
                if (exit.reason == ApplicationExitInfo.REASON_ANR) {
                    runCatching {
                        exit.traceInputStream?.bufferedReader()?.use { r ->
                            sb.append("\nANR trace (first lines):\n")
                            r.lineSequence().take(60).forEach { sb.append(it).append('\n') }
                        }
                    }
                }
            }
        }
        if (sb.isEmpty() && staleStage != null && crashedNatively) sb.append(header(app)).append("Stage: $staleStage\n")
        if (sb.isEmpty()) return null
        val llmStage = staleStage == STAGE_MODEL_LOAD || staleStage == "llm_generate"
        val wakeRelated = staleStage == STAGE_SERVICE || staleStage == STAGE_KWS_INIT ||
            (!llmStage && wakeLoopWasRunning && crashedNatively)
        if (wakeLoopWasRunning) sb.append("Wake word was running: yes\n")
        return Report(sb.toString().trim(), staleStage, wakeRelated)
    }

    /** Pulls readable lines (abort message, thread, library) out of the tombstone (Android 12+). */
    private fun nativeHints(exit: ApplicationExitInfo): String? {
        val bytes = runCatching { exit.traceInputStream?.use { it.readBytes() } }.getOrNull() ?: return null
        val out = LinkedHashSet<String>()
        val cur = StringBuilder()
        fun flush() {
            val s = cur.toString().trim()
            if (s.length >= 12 && HINT_WORDS.any { s.contains(it, ignoreCase = true) }) out += s.take(400)
            cur.setLength(0)
        }
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            if (c in 0x20..0x7E) cur.append(c.toChar()) else flush()
        }
        flush()
        return out.take(12).joinToString("\n").ifEmpty { null }
    }

    private val HINT_WORDS = listOf("abort", "terminating", "exception", "signal", "jarvis", "sherpa", "llama", "fault")

    private fun lastExitCrash(context: Context, lastSeen: Long): ApplicationExitInfo? {
        if (Build.VERSION.SDK_INT < 30) return null
        val am = context.getSystemService(ActivityManager::class.java)
        val infos = runCatching { am.getHistoricalProcessExitReasons(context.packageName, 0, 5) }.getOrNull() ?: return null
        val latest = infos.maxByOrNull { it.timestamp } ?: return null
        if (latest.timestamp <= lastSeen) return null
        val crashReasons = setOf(
            ApplicationExitInfo.REASON_CRASH,
            ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR,
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
        )
        return if (latest.reason in crashReasons) latest else null
    }

    private fun reasonName(r: Int): String = when (r) {
        ApplicationExitInfo.REASON_CRASH -> "Java crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
        ApplicationExitInfo.REASON_ANR -> "app not responding (ANR)"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "initialization failure"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
        else -> "reason $r"
    }

    private fun header(context: Context): String =
        "Jarvis ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · ${Build.MANUFACTURER} ${Build.MODEL} · " +
            "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${fmt(System.currentTimeMillis())}\n"

    private fun fmt(ts: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date(ts))
}
