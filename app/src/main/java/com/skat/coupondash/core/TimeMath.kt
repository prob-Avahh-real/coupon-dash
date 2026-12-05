package com.skat.coupondash.core

import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/**
 * One clock sample taken from an HTTP `Date` header.
 *
 * [sendElapsedMs] / [recvElapsedMs] are `SystemClock.elapsedRealtime()` readings around the
 * request, so the round-trip is unaffected by wall-clock changes.
 */
data class TimeSample(
    val serverEpochMs: Long,
    val sendElapsedMs: Long,
    val recvElapsedMs: Long
) {
    val rttMs: Long get() = (recvElapsedMs - sendElapsedMs).coerceAtLeast(0)
    val offsetMs: Long get() = serverEpochMs - (sendElapsedMs + rttMs / 2)
}

data class ClockEstimate(
    val offsetMs: Long,
    val bestRttMs: Long,
    val spreadMs: Long,
    val samples: Int,
    val confident: Boolean
) {
    /** Human line for the UI — never hide a low-confidence sync. */
    fun describe(): String {
        val mark = if (confident) "可信" else "低置信"
        return "本机快 ${-offsetMs} ms · RTT ${bestRttMs}ms · 离散 ${spreadMs}ms · $samples 源 · $mark"
    }
}

object ClockMath {

    /**
     * Keeps only the fastest half of the samples (smallest RTT ⇒ tightest server-time bound),
     * then takes the median offset of that half. A single fast sample is enough to start;
     * [ClockEstimate.confident] stays false until at least three samples agree.
     */
    fun estimate(samples: List<TimeSample>): ClockEstimate? {
        if (samples.isEmpty()) return null
        val sorted = samples.sortedBy { it.rttMs }
        val keep = sorted.take((sorted.size + 1) / 2)
        val offsets = keep.map { it.offsetMs }.sorted()
        val median = offsets[offsets.size / 2]
        val spread = offsets.last() - offsets.first()
        val bestRtt = sorted.first().rttMs
        return ClockEstimate(
            offsetMs = median,
            bestRttMs = bestRtt,
            spreadMs = spread,
            samples = samples.size,
            confident = samples.size >= 3 && bestRtt <= 400 && spread <= 120
        )
    }
}

object TriggerMath {

    /** Earliest window strictly after [now]; scrolls to tomorrow when today's are gone. */
    fun nextWindow(now: LocalDateTime, windows: List<Window>): LocalDateTime? {
        if (windows.isEmpty()) return null
        val ordered = windows.sorted()
        for (w in ordered) {
            val candidate = LocalDateTime.of(now.toLocalDate(), java.time.LocalTime.of(w.hour, w.minute, w.second))
            if (candidate.isAfter(now)) return candidate
        }
        val w = ordered.first()
        return LocalDateTime.of(now.toLocalDate().plusDays(1), java.time.LocalTime.of(w.hour, w.minute, w.second))
    }

    /**
     * Milliseconds to wait before acting.
     *
     * [offsetMs] = serverClock − localClock. To act at real (server) time T, the local clock
     * must read T − offset, and we fire [leadMs] early on purpose.
     */
    fun fireDelayMs(nowLocalMs: Long, targetLocalEpochMs: Long, leadMs: Long, offsetMs: Long): Long {
        val localFireReading = targetLocalEpochMs - leadMs - offsetMs
        return localFireReading - nowLocalMs
    }

    fun millisUntil(now: LocalDateTime, target: LocalDateTime): Long =
        ChronoUnit.MILLIS.between(now, target)

    /** True when the window is close enough that arming now still makes sense. */
    fun shouldArmNow(delayMs: Long, warmupSeconds: Long): Boolean =
        delayMs in 0..(warmupSeconds * 1000)
}

/**
 * Turns a target time into the coarse alarm time that wakes the service.
 *
 * Kept pure so the "opened the app at 07:58 and silently lost today" class of bug is testable.
 */
object ArmPlanner {

    private const val MIN_LEAD_MS = 5_000L

    /** Returns the epoch millis to arm at, or null when this window has already passed. */
    fun alarmAt(nowMs: Long, targetEpochMs: Long, warmupSeconds: Long): Long? {
        if (targetEpochMs <= nowMs) return null
        val planned = targetEpochMs - warmupSeconds * 1000
        return if (planned <= nowMs + MIN_LEAD_MS) nowMs + 1_000 else planned
    }
}
