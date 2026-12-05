package com.skat.coupondash

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.skat.coupondash.core.RunResult
import com.skat.coupondash.core.Strategy
import com.skat.coupondash.core.Window

class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var scroll: ScrollView
    private lateinit var content: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        scroll = ScrollView(this).apply {
            setBackgroundColor(BG)
            isFillViewport = true
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(26), dp(18), dp(40))
        }
        scroll.addView(content)
        setContentView(scroll)
        Notifier.ensureChannels(this)
        askNotificationPermission()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    // -------------------------------------------------------------------- ui

    private fun render() {
        val keepY = scroll.scrollY
        content.removeAllViews()
        val repo = StrategyAssets.load(this)

        add(header())
        add(statusCard(), 18)
        add(timeCard(repo.strategies), 14)
        add(platformCard(repo), 14)
        add(logCard(), 14)
        add(footer(), 18)

        val enabledCount = repo.strategies.count { prefs.isEnabled(it.id, it.enabledByDefault) }
        if (enabledCount > 0) {
            AlarmScheduler(this).rescheduleAll(repo.strategies)
        }
        scroll.post { scroll.scrollTo(0, keepY) }
    }

    private fun header(): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(TextView(this).apply {
            text = "手快"
            textSize = 31f
            setTextColor(INK)
            typeface = Typeface.DEFAULT_BOLD
        })
        box.addView(TextView(this).apply {
            text = "准点才叫手快。到点替你点，结果告诉你。"
            textSize = 13f
            setTextColor(MUTED)
            setPadding(0, dp(4), 0, 0)
        })
        return box
    }

    private fun statusCard(): View {
        val card = card()
        card.addView(sectionTitle("环境自检"))

        val a11y = ClickService.isEnabled(this)
        card.addView(
            statusRow(
                "无障碍服务", a11y,
                if (a11y) "已开启" else "未开启 · 点此授权",
                actionIf(!a11y) {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    toast("找到「手快 · 准点点击」并开启")
                }
            )
        )

        val exact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(android.app.AlarmManager::class.java)?.canScheduleExactAlarms() ?: false
        } else true
        card.addView(
            statusRow(
                "精确闹钟", exact,
                if (exact) "已允许" else "未允许 · 点此开启",
                actionIf(!exact) { openExactAlarmSettings() }
            )
        )

        val pm = getSystemService(PowerManager::class.java)
        val ignoring = pm?.isIgnoringBatteryOptimizations(packageName) ?: false
        card.addView(
            statusRow(
                "后台电池", ignoring,
                if (ignoring) "已忽略优化" else "未设置 · 点此设置",
                actionIf(!ignoring) { openBatterySettings() }
            )
        )

        val notif = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        card.addView(
            statusRow(
                "通知", notif,
                if (notif) "已允许" else "被关闭 · 点此开启",
                actionIf(!notif) { askNotificationPermission() }
            )
        )

        val clockKnown = prefs.lastClockLine.isNotBlank()
        val clock = prefs.lastClockLine.ifBlank { "未校准 · 点此立即校准（开抢前也会自动校准）" }
        card.addView(
            statusRow("时钟", clockKnown, clock, { calibrateNow() })
        )
        return card
    }

    private fun actionIf(condition: Boolean, block: () -> Unit): (() -> Unit)? =
        if (condition) block else null

    private fun timeCard(strategies: List<Strategy>): View {
        val card = card()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        left.addView(sectionTitle("每日开抢时间"))
        left.addView(TextView(this).apply {
            text = prefs.windows.joinToString("、") { it.label }
            textSize = 24f
            setTextColor(ACCENT)
            typeface = Typeface.DEFAULT_BOLD
        })
        left.addView(TextView(this).apply {
            text = AlarmScheduler(this@MainActivity).nextArmedText(strategies)
            textSize = 11f
            setTextColor(MUTED)
            setPadding(0, dp(3), 0, 0)
        })
        left.addView(TextView(this).apply {
            text = "对所有平台生效；同一时刻多个平台会依次执行（间隔 2 秒）"
            textSize = 10f
            setTextColor(MUTED)
            setPadding(0, dp(2), 0, 0)
        })
        row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(link("修改") { editWindows() })
        card.addView(row)
        return card
    }

    private fun platformCard(repo: StrategyAssets.Repo): View {
        val card = card()
        card.addView(sectionTitle("平台"))
        if (repo.strategies.isEmpty()) {
            card.addView(bodyText("没有加载到策略文件，检查 assets/strategies"))
        }
        val recent = prefs.tailRuns(30)
        for (s in repo.strategies) {
            card.addView(platformRow(s, recent.firstOrNull { it.strategyId == s.id }))
        }
        if (repo.errors.isNotEmpty()) {
            card.addView(TextView(this).apply {
                text = "策略文件问题：\n" + repo.errors.joinToString("\n")
                textSize = 10f
                setTextColor(BAD)
                setPadding(0, dp(8), 0, 0)
            })
        }
        return card
    }

    private fun platformRow(s: Strategy, last: RunResult?): View {
        val enabled = prefs.isEnabled(s.id, s.enabledByDefault)
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, dp(6))
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        left.addView(TextView(this).apply {
            text = s.name
            textSize = 16f
            setTextColor(INK)
            typeface = Typeface.DEFAULT_BOLD
        })
        val detail = buildString {
            append(s.kind.label)
            append(" · ").append(s.claim.maxTaps).append(" 次 × ").append(s.claim.intervalMs).append("ms")
            if (s.kind != com.skat.coupondash.core.StrategyKind.IN_APP) append(" · 不自动点")
        }
        left.addView(TextView(this).apply {
            text = detail
            textSize = 10f
            setTextColor(MUTED)
        })
        if (last != null) {
            left.addView(TextView(this).apply {
                text = RunLog.pretty(last)
                textSize = 10f
                setTextColor(if (last.status == com.skat.coupondash.core.RunStatus.SUCCESS) OK else MUTED)
            })
        }
        row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        row.addView(link("演练") {
            ArmService.start(this, s.id, dryRun = true)
            toast("${s.name} 演练中，4 秒后出结果")
        })
        val sw = Switch(this).apply {
            isChecked = enabled
            setOnCheckedChangeListener { _, checked ->
                prefs.setEnabled(s.id, checked)
                AlarmScheduler(this@MainActivity)
                    .rescheduleAll(StrategyAssets.load(this@MainActivity).strategies)
                // Rebuilding the list removes this Switch while it is still delivering its
                // callback; post the re-render on the stable container so the view tree is
                // already settled when it runs.
                content.post { render() }
            }
        }
        row.addView(sw)
        wrap.addView(row)
        return wrap
    }

    private fun logCard(): View {
        val card = card()
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(sectionTitle("最近记录"), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (prefs.hasAnyRun()) {
            head.addView(link("分享") { shareLog() })
        }
        card.addView(head)

        val runs = prefs.tailRuns(6)
        if (runs.isEmpty()) {
            card.addView(bodyText("还没有运行记录。先点某个平台的「演练」看一眼它能不能找到按钮。"))
        } else {
            for (r in runs) {
                card.addView(TextView(this).apply {
                    text = RunLog.pretty(r)
                    textSize = 11f
                    setTextColor(if (r.status == com.skat.coupondash.core.RunStatus.SUCCESS) OK else INK)
                    setPadding(0, dp(5), 0, dp(5))
                })
            }
        }
        return card
    }

    private fun footer(): View {
        return TextView(this).apply {
            text = "只在开抢前几分钟工作：读屏幕文字、点匹配的按钮。不联网上传画面，不多账号，不处理验证码。" +
                "手机锁屏时无障碍点不到目标 App，开抢前请保持解锁。"
            textSize = 10f
            setTextColor(MUTED)
            setLineSpacing(dp(3).toFloat(), 1f)
        }
    }

    // ----------------------------------------------------------- interactions

    private fun editWindows() {
        val input = EditText(this).apply {
            setText(prefs.windows.joinToString(",") { it.label })
            hint = "08:00,20:00"
            setTextColor(INK)
        }
        AlertDialog.Builder(this)
            .setTitle("每日开抢时间")
            .setMessage("用逗号分隔，24 小时制。08:00 表示每天上午 8 点整点开抢。")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                val raw = input.text.toString()
                val parsed = raw.split(',', '，').mapNotNull { Window.parse(it.trim()) }
                if (parsed.isEmpty()) {
                    toast("没有可用时间，保持原设置")
                    return@setPositiveButton
                }
                prefs.windows = parsed.distinct().sorted()
                AlarmScheduler(this).rescheduleAll(StrategyAssets.load(this).strategies)
                render()
                toast("已保存 ${parsed.joinToString("、") { it.label }}")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun calibrateNow() {
        toast("校准中…")
        Thread {
            val est = runCatching { ClockSource.measure() }.getOrNull()
            runOnUiThread {
                prefs.lastClockLine = est?.describe() ?: "校准失败（时间源全部不可达）"
                render()
                toast(if (est == null) "校准失败" else "偏移 ${est.offsetMs}ms，RTT ${est.bestRttMs}ms")
            }
        }.start()
    }

    private fun shareLog() {
        val text = prefs.tailRuns(200).joinToString("\n") { RunLog.pretty(it) }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching { startActivity(Intent.createChooser(intent, "分享运行记录")) }
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            runCatching {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
            }
        }
    }

    private fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val ok = runCatching {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))
                )
            }.isSuccess
            if (ok) return
        }
        runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
        toast("在系统设置里允许「闹钟和提醒」")
    }

    private fun openBatterySettings() {
        val ok = runCatching {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            )
        }.isSuccess
        if (!ok) {
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }

    // ------------------------------------------------------------------ atoms

    private fun add(v: View, top: Int = 0) {
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(top)
        content.addView(v, lp)
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(CARD)
            setStroke(dp(1), LINE)
        }
    }

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 11f
        setTextColor(MUTED)
        letterSpacing = 0.08f
        setPadding(0, 0, 0, dp(3))
    }

    private fun bodyText(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 12f
        setTextColor(MUTED)
        setLineSpacing(dp(3).toFloat(), 1f)
    }

    private fun statusRow(label: String, ok: Boolean, detail: String, action: (() -> Unit)?): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7), 0, dp(7))
        }
        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (ok) OK else BAD)
            }
        }
        row.addView(dot, LinearLayout.LayoutParams(dp(7), dp(7)).apply { rightMargin = dp(9) })
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = label
            textSize = 14f
            setTextColor(INK)
        })
        texts.addView(TextView(this).apply {
            text = detail
            textSize = 10f
            setTextColor(if (ok) MUTED else BAD)
        })
        row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (action != null) {
            row.addView(link("处理") { action.invoke() })
            row.setOnClickListener { action.invoke() }
        }
        return row
    }

    private fun link(text: String, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        textSize = 12f
        setTextColor(ACCENT)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(10), dp(6), dp(10), dp(6))
        background = GradientDrawable().apply {
            cornerRadius = dp(9).toFloat()
            setColor(ACCENT_SOFT)
        }
        setOnClickListener { onClick() }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private val BG = Color.parseColor("#FFF9F4")
        private val CARD = Color.WHITE
        private val LINE = Color.parseColor("#F1E3D6")
        private val INK = Color.parseColor("#211A14")
        private val MUTED = Color.parseColor("#7C6E62")
        private val ACCENT = Color.parseColor("#E04A16")
        private val ACCENT_SOFT = Color.parseColor("#FEEDE3")
        private val OK = Color.parseColor("#2E7D32")
        private val BAD = Color.parseColor("#C62828")
    }
}
