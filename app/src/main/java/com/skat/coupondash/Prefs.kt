package com.skat.coupondash

import android.content.Context
import com.skat.coupondash.core.RunResult
import com.skat.coupondash.core.RunStatus
import com.skat.coupondash.core.Window
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class Prefs(context: Context) {

    private val app = context.applicationContext
    private val sp = app.getSharedPreferences("coupon_dash", Context.MODE_PRIVATE)

    var windows: List<Window>
        get() {
            val raw = sp.getString(KEY_WINDOWS, DEFAULT_WINDOW) ?: DEFAULT_WINDOW
            val parsed = raw.split(',').mapNotNull { Window.parse(it) }
            return parsed.ifEmpty { listOf(Window(8, 0, 0)) }
        }
        set(value) {
            sp.edit().putString(KEY_WINDOWS, value.joinToString(",") { it.label }).apply()
        }

    fun isEnabled(strategyId: String, default: Boolean): Boolean =
        sp.getBoolean("enabled_$strategyId", default)

    fun setEnabled(strategyId: String, enabled: Boolean) {
        sp.edit().putBoolean("enabled_$strategyId", enabled).apply()
    }

    var lastClockLine: String
        get() = sp.getString(KEY_CLOCK, "") ?: ""
        set(value) { sp.edit().putString(KEY_CLOCK, value).apply() }

    private val logFile: File
        get() = File(app.filesDir, "runs.jsonl")

    fun appendRun(result: RunResult) {
        val line = RunLog.encode(result)
        synchronized(this) {
            logFile.appendText(line + "\n")
        }
    }

    fun tailRuns(limit: Int): List<RunResult> {
        val f = logFile
        if (!f.exists()) return emptyList()
        val lines = synchronized(this) { f.readLines() }
        return lines.takeLast(limit * 2).mapNotNull { RunLog.decode(it) }.takeLast(limit).reversed()
    }

    fun logFile(): File = logFile

    fun hasAnyRun(): Boolean = logFile.exists() && logFile.length() > 0

    companion object {
        private const val KEY_WINDOWS = "windows"
        private const val KEY_CLOCK = "clock_last"
        private const val DEFAULT_WINDOW = "08:00"
    }
}

/** Line-oriented run log: one JSON object per attempt, append-only, never rewritten. */
object RunLog {

    fun encode(r: RunResult): String = buildString {
        append('{')
        append("\"id\":\"").append(esc(r.strategyId)).append("\",")
        append("\"name\":\"").append(esc(r.strategyName)).append("\",")
        append("\"at\":").append(r.firedAtMs).append(',')
        append("\"status\":\"").append(r.status.name).append("\",")
        append("\"reason\":\"").append(esc(r.reason)).append("\",")
        append("\"taps\":").append(r.taps).append(',')
        append("\"clockOffsetMs\":").append(r.clockOffsetMs).append(',')
        append("\"clockRttMs\":").append(r.clockRttMs)
        append('}')
    }

    fun decode(line: String): RunResult? {
        if (line.isBlank()) return null
        return try {
            val j = com.skat.coupondash.core.MiniJson.parse(line)
            val status = RunStatus.of(j.str("status")) ?: return null
            RunResult(
                strategyId = j.str("id").orEmpty(),
                strategyName = j.str("name").orEmpty(),
                firedAtMs = j.long("at") ?: 0L,
                status = status,
                reason = j.str("reason").orEmpty(),
                taps = j.int("taps") ?: 0,
                clockOffsetMs = j.long("clockOffsetMs") ?: 0L,
                clockRttMs = j.long("clockRttMs") ?: 0L
            )
        } catch (e: Exception) {
            null
        }
    }

    fun pretty(r: RunResult): String {
        val time = SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA).format(Date(r.firedAtMs))
        return "$time  ${r.strategyName}  ${r.status.label} · ${r.reason}"
    }

    private fun esc(s: String): String = buildString {
        for (c in s) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
            }
        }
    }
}
