package com.skat.coupondash

import android.app.KeyguardManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import com.skat.coupondash.core.ClaimSpec
import com.skat.coupondash.core.ClockEstimate
import com.skat.coupondash.core.LabelMatch
import com.skat.coupondash.core.LaunchKind
import com.skat.coupondash.core.PrepStep
import com.skat.coupondash.core.RunResult
import com.skat.coupondash.core.RunStatus
import com.skat.coupondash.core.Strategy
import com.skat.coupondash.core.StrategyKind
import com.skat.coupondash.core.TriggerMath
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * One attempt at a time, one process-level state machine:
 *
 *   T−warmup            wake, wake-lock, calibrate clock, cold-start the target app
 *   T−60s               replay the strategy's prep taps (navigate to the coupon page)
 *   T−lead (≈T−0.25s)   rescan + tap loop until a stop phrase appears or maxTaps is hit
 *   T+~3s               classify, notify, log, hand over to the next queued platform
 *
 * Several strategies can share one 08:00 window. Android gives us a single Service instance and a
 * single screen, so they are queued and run back-to-back (~2s apart) rather than fighting over the
 * foreground. The service never assumes success: without a confirmation phrase → UNCONFIRMED.
 */
class ArmService : Service() {

    private data class Task(val strategyId: String, val dryRun: Boolean)

    private val handler = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Task>()
    private var running = false
    private var token = 0
    private var finishedToken = -1
    private var estimate: ClockEstimate? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var screenLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra(EXTRA_ID) ?: run {
            stopSelf()
            return START_NOT_STICKY
        }
        val dryRun = intent.getBooleanExtra(EXTRA_DRY, false)

        if (running) {
            queue.addLast(Task(id, dryRun))
            Notifier.update(this, "手快 · 已排队", "当前任务结束后依次执行（${queue.size} 个）")
            return START_NOT_STICKY
        }

        try {
            startForeground(Notifier.NOTIF_ONGOING, Notifier.ongoing(this, "手快", "准备中"))
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        launchTask(Task(id, dryRun))
        return START_NOT_STICKY
    }

    // ---------------------------------------------------------------- task pump

    private fun launchTask(task: Task) {
        val my = ++token
        val repo = StrategyAssets.load(this)
        val strategy = repo.strategies.firstOrNull { it.id == task.strategyId }
        if (strategy == null) {
            Notifier.result(this, "手快 · 策略缺失", "找不到策略 ${task.strategyId}，未执行", urgent = true)
            endTask(my)
            return
        }

        acquireWake(strategy)
        Notifier.update(this, "手快 · ${strategy.name}", "校准时钟…")

        Thread {
            val est = runCatching { ClockSource.measure() }.getOrNull()
            handler.post {
                if (my != token) return@post
                estimate = est
                Prefs(this).lastClockLine =
                    est?.describe() ?: "未校准（全部时间源失败），按本机时间执行"
                if (task.dryRun) runDry(strategy) else plan(strategy)
            }
        }.start()
    }

    /** Releases this attempt and starts the next queued one, or stops the service. */
    private fun endTask(my: Int) {
        if (my != token) return
        handler.removeCallbacksAndMessages(null)
        releaseWake()
        estimate = null

        val next = queue.removeFirstOrNull()
        if (next == null) {
            running = false
            Notifier.clearOngoing(this)
            stopForeground(true)
            stopSelf()
            return
        }

        try {
            startForeground(Notifier.NOTIF_ONGOING, Notifier.ongoing(this, "手快", "下一个：${next.strategyId}"))
        } catch (_: Exception) {
            running = false
            stopSelf()
            return
        }
        // Small gap so the previous target app settles and the notification stays readable.
        handler.postDelayed({ launchTask(next) }, 2_000L)
    }

    // ---------------------------------------------------------------- planning

    private fun plan(strategy: Strategy) {
        val offset = estimate?.offsetMs ?: 0L
        val nowLocal = System.currentTimeMillis()
        val windows = Prefs(this).windows
        val next = TriggerMath.nextWindow(LocalDateTime.now(), windows)
        if (next == null) {
            finish(strategy, RunStatus.ERROR, "没有可用的每日时间窗", 0)
            return
        }
        val targetEpoch = next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val delay = TriggerMath.fireDelayMs(nowLocal, targetEpoch, strategy.leadMs, offset)

        if (delay > strategy.warmupSeconds * 1000 + 20_000) {
            finish(strategy, RunStatus.ABORTED, "被提前唤醒（还剩 ${delay / 1000}s），已重新排程", 0)
            return
        }
        if (delay < -20_000) {
            finish(strategy, RunStatus.ABORTED, "唤醒迟了 ${-delay / 1000}s，已跳过本次", 0)
            return
        }

        if (strategy.kind != StrategyKind.IN_APP) {
            launchApp(strategy)
            val why = if (strategy.kind == StrategyKind.MANUAL_ONLY) {
                "仅提醒模式：已拉起 ${strategy.name}，请在 ${next.toLocalTime()} 手动领取"
            } else {
                "网页平台无法自动点击：请手动领取"
            }
            finish(strategy, RunStatus.ABORTED, why, 0)
            return
        }

        if (!ClickService.isEnabled(this)) {
            Notifier.result(this, "手快 · 无障碍未开启", "无法自动点击。请打手快 → 无障碍服务 后重试", urgent = true)
            finish(strategy, RunStatus.BLOCKED, "无障碍服务未开启", 0)
            return
        }

        if (!isPackageInstalled(strategy.packageName)) {
            finish(strategy, RunStatus.ABORTED, "未安装 ${strategy.name}（${strategy.packageName}）", 0)
            return
        }

        val launched = launchApp(strategy)
        Notifier.update(
            this, "手快 · ${strategy.name}",
            "预热完成，${(delay / 1000).coerceAtLeast(0)}s 后开抢" + if (launched) "" else "（拉起失败）"
        )

        handler.postDelayed({ runPrep(strategy, 0) }, (delay - 60_000).coerceAtLeast(1_500L))
        handler.postDelayed({ rapidPhase(strategy) }, delay.coerceAtLeast(0))
        handler.postDelayed({
            finish(strategy, RunStatus.UNCONFIRMED, "流程超时，未得到确认文案", 0)
        }, delay.coerceAtLeast(0) + 30_000)
    }

    private fun runPrep(strategy: Strategy, index: Int) {
        if (finishedToken == token) return
        if (index >= strategy.prep.size) {
            Notifier.update(this, "手快 · ${strategy.name}", "已到券页面，等待开抢")
            return
        }
        val step: PrepStep = strategy.prep[index]
        val wait = if (index == 0) 2_500L else step.waitMs
        handler.postDelayed({
            if (finishedToken == token) return@postDelayed
            wakeScreenBriefly()
            val svc = ClickService.instance()
            if (svc == null) {
                finish(strategy, RunStatus.BLOCKED, "无障碍服务在预导航时断开", 0)
                return@postDelayed
            }
            val out = svc.tapByKeywords(step.matchAny, step.tapAncestorMaxDepth)
            if (!out.tapped) {
                if (step.optional) {
                    Notifier.update(this, "手快 · ${strategy.name}", "预导航跳过：${out.reason}")
                    runPrep(strategy, index + 1)
                } else {
                    finish(strategy, RunStatus.NOT_FOUND, "预导航失败：${out.reason}", 0)
                }
                return@postDelayed
            }
            runPrep(strategy, index + 1)
        }, wait)
    }

    private fun rapidPhase(strategy: Strategy) {
        if (finishedToken == token) return
        wakeScreenBriefly()
        val svc = ClickService.instance()
        if (svc == null || !svc.isReady()) {
            finish(strategy, RunStatus.BLOCKED, "无障碍服务不可用或当前窗口不可读", 0)
            return
        }
        val km = getSystemService(KeyguardManager::class.java)
        if (km != null && km.isKeyguardLocked) {
            Notifier.result(
                this, "手快 · ${strategy.name} 需要解锁",
                "开抢时手机仍锁屏，无障碍点不到目标 App。请在开抢前解锁，或关闭锁屏密码。",
                urgent = true
            )
            finish(strategy, RunStatus.BLOCKED, "开抢时处于锁屏状态", 0)
            return
        }

        val claim: ClaimSpec = strategy.claim
        var taps = 0
        val deadline = SystemClock.elapsedRealtime() + 25_000

        val step = object : Runnable {
            override fun run() {
                if (finishedToken == token) return
                val stop = svc.findAny(claim.stopWhen)
                if (stop != null) {
                    finish(strategy, LabelMatch.classifyStop(stop), "页面出现「$stop」", taps)
                    return
                }
                if (taps >= claim.maxTaps) {
                    finish(strategy, RunStatus.UNCONFIRMED, "已点击 $taps 次，未见确认文案", taps)
                    return
                }
                if (SystemClock.elapsedRealtime() > deadline) {
                    finish(strategy, RunStatus.UNCONFIRMED, "点击窗口超时（$taps 次）", taps)
                    return
                }
                val out = svc.tapByKeywords(claim.matchAny, claim.tapAncestorMaxDepth)
                if (out.tapped) {
                    taps++
                    Notifier.update(this@ArmService, "手快 · ${strategy.name}", "已点 $taps/${claim.maxTaps} 次")
                }
                handler.postDelayed(this, claim.intervalMs)
            }
        }
        handler.post(step)
    }

    // ------------------------------------------------------------------ dry run

    private fun runDry(strategy: Strategy) {
        val clock = estimate?.describe() ?: "未校准，按本机时间"
        if (!ClickService.isEnabled(this)) {
            finish(strategy, RunStatus.DRY_RUN, "演练：时钟 $clock；无障碍未开启，只能验证拉起与排程", 0)
            return
        }
        if (!isPackageInstalled(strategy.packageName)) {
            finish(strategy, RunStatus.DRY_RUN, "演练：未安装 ${strategy.packageName}", 0)
            return
        }
        launchApp(strategy)
        handler.postDelayed({
            if (finishedToken == token) return@postDelayed
            wakeScreenBriefly()
            val svc = ClickService.instance()
            if (svc == null) {
                finish(strategy, RunStatus.DRY_RUN, "演练：无障碍未连接，无法读取界面", 0)
                return@postDelayed
            }
            val hitStop = svc.findAny(strategy.claim.stopWhen)
            val labels = svc.screenLabels(18)
            val claimHit = svc.findAny(strategy.claim.matchAny)
            val detail = buildString {
                append("演练：时钟 ").append(clock).append("；")
                append(
                    if (claimHit != null) "找到按钮「$claimHit」"
                    else "未找到按钮（试 ${strategy.claim.matchAny.joinToString("/")}）"
                )
                if (hitStop != null) append("；页面已显示「$hitStop」")
                if (labels.isNotEmpty()) append("；当前屏：").append(labels.joinToString(" | "))
            }
            finish(strategy, RunStatus.DRY_RUN, detail, 0)
        }, 4_000)
    }

    // ----------------------------------------------------------------- helpers

    private fun launchApp(strategy: Strategy): Boolean {
        val pm = packageManager
        val base = when (strategy.launch.kind) {
            LaunchKind.DEEPLINK -> strategy.launch.deeplink?.let {
                Intent(Intent.ACTION_VIEW, Uri.parse(it)).apply {
                    setPackage(strategy.packageName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            else -> null
        }
        val fallback = pm.getLaunchIntentForPackage(strategy.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        val intent = base?.takeIf { pm.resolveActivity(it, 0) != null } ?: fallback ?: return false
        return runCatching { startActivity(intent) }.isSuccess
    }

    private fun isPackageInstalled(pkg: String): Boolean = runCatching {
        packageManager.getPackageInfo(pkg, 0)
        true
    }.getOrDefault(false)

    private fun acquireWake(strategy: Strategy) {
        val pm = getSystemService(PowerManager::class.java) ?: return
        val timeout = (strategy.warmupSeconds + 120) * 1000L
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "coupondash:cpu").apply {
            setReferenceCounted(false)
            acquire(timeout)
        }
        @Suppress("DEPRECATION")
        screenLock = pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
            "coupondash:screen"
        ).apply {
            setReferenceCounted(false)
            // Keep the screen on for the whole warm-up: a locked/dark screen is the #1 reason a
            // tap silently lands nowhere. One morning per day, a few minutes of screen time.
            acquire(timeout + 60_000L)
        }
    }

    private fun wakeScreenBriefly() {
        val pm = getSystemService(PowerManager::class.java) ?: return
        if (screenLock?.isHeld == true) return
        @Suppress("DEPRECATION")
        val lock = pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
            "coupondash:screen"
        )
        lock.setReferenceCounted(false)
        lock.acquire(45_000L)
        screenLock = lock
    }

    private fun releaseWake() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        runCatching { screenLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
        screenLock = null
    }

    private fun finish(strategy: Strategy, status: RunStatus, reason: String, taps: Int) {
        if (finishedToken == token) return
        finishedToken = token
        handler.removeCallbacksAndMessages(null)
        val est = estimate
        val result = RunResult(
            strategyId = strategy.id,
            strategyName = strategy.name,
            firedAtMs = System.currentTimeMillis(),
            status = status,
            reason = reason,
            taps = taps,
            clockOffsetMs = est?.offsetMs ?: 0L,
            clockRttMs = est?.bestRttMs ?: 0L
        )
        Prefs(this).appendRun(result)
        Notifier.result(
            this,
            "手快 · ${strategy.name} · ${status.label}",
            reason,
            urgent = status != RunStatus.SUCCESS && status != RunStatus.DRY_RUN
        )
        AlarmScheduler(this).rescheduleAll(StrategyAssets.load(this).strategies)
        endTask(token)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        queue.clear()
        running = false
        releaseWake()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ID = "strategy_id"
        const val EXTRA_DRY = "dry_run"

        fun start(context: Context, strategyId: String, dryRun: Boolean) {
            val intent = Intent(context, ArmService::class.java).apply {
                putExtra(EXTRA_ID, strategyId)
                putExtra(EXTRA_DRY, dryRun)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
