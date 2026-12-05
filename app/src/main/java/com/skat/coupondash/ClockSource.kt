package com.skat.coupondash

import android.os.SystemClock
import com.skat.coupondash.core.ClockEstimate
import com.skat.coupondash.core.ClockMath
import com.skat.coupondash.core.TimeSample
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Wall-clock calibration from HTTP `Date` headers.
 *
 * Why not NTP: port 123 is blocked on most phone networks and on this carrier; every target app's
 * own CDN answers HTTPS, so its Date header is a usable (if coarser) reference. Round-trip time is
 * measured with elapsedRealtime so a mid-flight system-clock jump cannot corrupt the sample.
 */
object ClockSource {

    private val SOURCES = listOf(
        "https://www.jd.com",
        "https://www.baidu.com",
        "https://www.taobao.com"
    )

    private val RFC1123: SimpleDateFormat
        get() = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
        }

    /** Blocking; call from a worker thread. Returns null when every source failed. */
    fun measure(budgetMs: Long = 3500): ClockEstimate? {
        val deadline = SystemClock.elapsedRealtime() + budgetMs
        val samples = ArrayList<TimeSample>()
        for (url in SOURCES) {
            if (SystemClock.elapsedRealtime() > deadline) break
            repeat(2) {
                if (SystemClock.elapsedRealtime() > deadline) return@repeat
                sampleOne(url)?.let { samples.add(it) }
            }
            if (samples.size >= 6) return ClockMath.estimate(samples)
        }
        return ClockMath.estimate(samples)
    }

    private fun sampleOne(url: String): TimeSample? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                connectTimeout = 1200
                readTimeout = 1200
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "CouponDash/0.1 (clock sync)")
                setRequestProperty("Cache-Control", "no-cache")
            }
            val send = SystemClock.elapsedRealtime()
            val code = conn.responseCode
            val header = conn.headerFields.entries
                .firstOrNull { it.key.equals("Date", ignoreCase = true) }
                ?.value?.firstOrNull()
            val recv = SystemClock.elapsedRealtime()
            if (code !in 200..399 || header == null) return null
            val epoch = synchronized(RFC1123) { RFC1123.parse(header)?.time } ?: return null
            TimeSample(serverEpochMs = epoch, sendElapsedMs = send, recvElapsedMs = recv)
        } catch (e: Exception) {
            null
        } finally {
            try { conn?.disconnect() } catch (_: IOException) { }
        }
    }
}
