package com.skat.coupondash

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import com.skat.coupondash.core.ArmPlanner
import com.skat.coupondash.core.Strategy
import com.skat.coupondash.core.TriggerMath
import java.time.LocalDateTime
import java.time.ZoneId
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Arms one exact alarm per (strategy, daily window) at `window − warmupSeconds`.
 *
 * The alarm is deliberately a *coarse* wake-up: it starts the foreground service early, and the
 * service does the millisecond-accurate waiting. Doze can shift an exact alarm by seconds, which
 * is irrelevant at T−4min but fatal at T−0.2s.
 */
class AlarmScheduler(private val ctx: Context) {

    fun rescheduleAll(strategies: List<Strategy>) {
        val prefs = Prefs(ctx)
        val windows = prefs.windows
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val exactAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        val now = System.currentTimeMillis()

        for (strategy in strategies) {
            for ((index, window) in windows.withIndex()) {
                val pi = pendingIntent(strategy.id, index)
                am.cancel(pi)
                if (!prefs.isEnabled(strategy.id, strategy.enabledByDefault)) continue

                val next = TriggerMath.nextWindow(LocalDateTime.now(), listOf(window)) ?: continue
                val targetEpoch = next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

                // `targetEpoch <= now` cannot normally happen (nextWindow is strictly ahead), but
                // keep the guard: a system clock jump between the two calls must not arm a stale
                // alarm. Already inside the warm-up window (opened at 07:58) arms immediately.
                val triggerAt = ArmPlanner.alarmAt(now, targetEpoch, strategy.warmupSeconds) ?: continue

                if (exactAllowed) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                }
            }
        }
    }

    fun nextArmedText(strategies: List<Strategy>): String {
        val prefs = Prefs(ctx)
        val windows = prefs.windows
        val enabled = strategies.filter { prefs.isEnabled(it.id, it.enabledByDefault) }
        if (enabled.isEmpty()) return "未启用任何平台"
        if (windows.isEmpty()) return "未设置时间"
        val now = LocalDateTime.now()
        var best: LocalDateTime? = null
        for (w in windows) {
            val n = TriggerMath.nextWindow(now, listOf(w)) ?: continue
            if (best == null || n.isBefore(best)) best = n
        }
        val target = best ?: return "无可用时间"
        val warmup = enabled.minOf { it.warmupSeconds }
        val armAt = target.minusSeconds(warmup)
        val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA)
        return "下次 ${fmt.format(Date(target.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()))}" +
            " 开抢 · ${fmt.format(Date(armAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()))} 唤醒" +
            " · ${enabled.size} 个平台"
    }

    private fun pendingIntent(strategyId: String, windowIndex: Int): PendingIntent {
        val intent = Intent(ctx, AlarmReceiver::class.java).apply {
            action = AlarmReceiver.ACTION_ARM
            data = Uri.parse("coupondash://arm/$strategyId/$windowIndex")
            putExtra(ArmService.EXTRA_ID, strategyId)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        return PendingIntent.getBroadcast(ctx, strategyId.hashCode() * 31 + windowIndex, intent, flags)
    }
}

class AlarmReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_ARM) return
        val id = intent.getStringExtra(ArmService.EXTRA_ID) ?: return
        ArmService.start(context, id, dryRun = false)
    }

    companion object {
        const val ACTION_ARM = "com.skat.coupondash.action.ARM"
    }
}

class BootReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> {
                val repo = StrategyAssets.load(context)
                AlarmScheduler(context).rescheduleAll(repo.strategies)
            }
        }
    }
}

/** Reads bundled strategy files once per process. */
object StrategyAssets {

    data class Repo(val strategies: List<Strategy>, val errors: List<String>)

    @Volatile
    private var cached: Repo? = null

    fun load(context: Context): Repo {
        cached?.let { return it }
        val assets = context.assets.list("strategies").orEmpty().filter { it.endsWith(".json") }.sorted()
        val files = assets.mapNotNull { name ->
            runCatching { name to context.assets.open("strategies/$name").bufferedReader().use { it.readText() } }
                .getOrNull()
        }
        val report = com.skat.coupondash.core.StrategyRepo(files).load()
        val repo = Repo(report.strategies, report.errors)
        cached = repo
        return repo
    }

    fun reload(context: Context): Repo {
        cached = null
        return load(context)
    }
}
