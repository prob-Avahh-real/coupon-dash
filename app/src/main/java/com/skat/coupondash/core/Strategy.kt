package com.skat.coupondash.core

/** A daily trigger time, local wall clock. */
data class Window(val hour: Int, val minute: Int, val second: Int) : Comparable<Window> {

    val label: String
        get() = if (second == 0) {
            "%02d:%02d".format(hour, minute)
        } else {
            "%02d:%02d:%02d".format(hour, minute, second)
        }

    fun isValid(): Boolean = hour in 0..23 && minute in 0..59 && second in 0..59

    private fun secondsOfDay(): Int = hour * 3600 + minute * 60 + second

    override fun compareTo(other: Window): Int = secondsOfDay().compareTo(other.secondsOfDay())

    companion object {
        /** Accepts "08:00", "8:00", "08:00:30". Returns null when malformed or out of range. */
        fun parse(raw: String): Window? {
            val parts = raw.trim().split(":")
            if (parts.size != 2 && parts.size != 3) return null
            val h = parts[0].toIntOrNull() ?: return null
            val m = parts[1].toIntOrNull() ?: return null
            val s = if (parts.size == 3) (parts[2].toIntOrNull() ?: return null) else 0
            val w = Window(h, m, s)
            return if (w.isValid() && raw.trim().matches(Regex("\\d{1,2}:\\d{2}(:\\d{2})?"))) w else null
        }
    }
}

enum class StrategyKind(val wire: String, val label: String) {
    /** In-app UI, tapped through the accessibility tree. */
    IN_APP("in_app", "自动点击"),
    /** Opens the app and alerts, but never taps (heavy risk control, face check, etc.). */
    MANUAL_ONLY("manual", "仅提醒"),
    /** Web page — this app cannot tap a browser; kept explicit instead of silently failing. */
    WEB("web", "网页（不支持自动点击）");

    companion object {
        fun of(raw: String?): StrategyKind? = entries.firstOrNull { it.wire == raw?.trim() }
    }
}

enum class LaunchKind(val wire: String) {
    /** Bring the app back to whatever screen it was left on — the reliable default. */
    RESUME("resume"),
    /** Fire an app scheme deeplink. */
    DEEPLINK("deeplink"),
    /** Resume, then type a keyword into the app's search box (needs the box focused). */
    SEARCH("search");

    companion object {
        fun of(raw: String?): LaunchKind? = entries.firstOrNull { it.wire == raw?.trim() }
    }
}

data class LaunchSpec(
    val kind: LaunchKind,
    val deeplink: String?,
    val searchKeyword: String?
)

/** One navigation tap performed before the claim window opens. */
data class PrepStep(
    val matchAny: List<String>,
    val waitMs: Long,
    val optional: Boolean,
    val tapAncestorMaxDepth: Int
)

/** The button we hammer once the window opens. */
data class ClaimSpec(
    val matchAny: List<String>,
    val stopWhen: List<String>,
    val maxTaps: Int,
    val intervalMs: Long,
    val tapAncestorMaxDepth: Int
)

data class Strategy(
    val id: String,
    val name: String,
    val packageName: String,
    val kind: StrategyKind,
    val order: Int,
    val enabledByDefault: Boolean,
    val windows: List<Window>,
    val leadMs: Long,
    val warmupSeconds: Long,
    val launch: LaunchSpec,
    val prep: List<PrepStep>,
    val claim: ClaimSpec,
    val notes: String,
    /** Where this strategy came from, for diagnostics: "assets:jd.json" or "import:jd.json". */
    val source: String = ""
) {
    val autoCapable: Boolean
        get() = kind == StrategyKind.IN_APP && claim.matchAny.isNotEmpty()
}

enum class RunStatus(val label: String) {
    SUCCESS("已领取"),
    ALREADY_CLAIMED("此前已领"),
    SOLD_OUT("已抢光"),
    BLOCKED("被拦截"),
    NOT_FOUND("未找到按钮"),
    UNCONFIRMED("未确认"),
    DRY_RUN("演练完成"),
    ABORTED("已中止"),
    ERROR("出错");

    companion object {
        fun of(raw: String?): RunStatus? = entries.firstOrNull { it.name == raw?.trim() }
    }
}

data class RunResult(
    val strategyId: String,
    val strategyName: String,
    val firedAtMs: Long,
    val status: RunStatus,
    val reason: String,
    val taps: Int,
    val clockOffsetMs: Long,
    val clockRttMs: Long
) {
    fun clockLabel(): String = "偏移 ${clockOffsetMs}ms / RTT ${clockRttMs}ms"
}

data class DecodedStrategy(val strategy: Strategy?, val errors: List<String>) {
    val ok: Boolean get() = strategy != null && errors.isEmpty()
}

object StrategyCodec {

    private val idPattern = Regex("[a-z0-9][a-z0-9_-]{1,31}")
    private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

    fun decode(source: String, text: String): DecodedStrategy {
        val root = try {
            MiniJson.parse(text)
        } catch (e: JsonParseException) {
            return DecodedStrategy(null, listOf("JSON 解析失败：${e.message}"))
        } catch (e: Exception) {
            return DecodedStrategy(null, listOf("JSON 解析失败：${e.javaClass.simpleName}"))
        }
        if (root !is Json.Obj) return DecodedStrategy(null, listOf("顶层必须是对象"))

        val errors = ArrayList<String>()

        val id = root.str("id")?.trim().orEmpty()
        if (!idPattern.matches(id)) errors.add("id 必须是 2-32 位小写字母/数字/下划线")

        val name = root.str("name")?.trim().orEmpty()
        if (name.isEmpty()) errors.add("name 不能为空")

        val pkg = root.str("package")?.trim().orEmpty()
        if (!packagePattern.matches(pkg)) errors.add("package 不是合法包名：'$pkg'")

        val kindRaw = root.str("kind")
        val kind = StrategyKind.of(kindRaw)
        if (kind == null) errors.add("kind 未知：'$kindRaw'（可选 in_app / manual / web）")

        val windowRaws = root.strList("windows")
        val windows = windowRaws.mapNotNull { Window.parse(it) }
        if (windowRaws.isEmpty()) errors.add("windows 不能为空，例如 [\"08:00\"]")
        if (windows.size != windowRaws.size) {
            errors.add("windows 含非法时间：${windowRaws.filter { Window.parse(it) == null }}")
        }

        val launchObj = root.obj("launch")
        val launchKind = LaunchKind.of(launchObj?.str("kind")) ?: LaunchKind.RESUME
        val deeplink = launchObj?.str("deeplink")?.takeIf { it.isNotBlank() }
        val searchKeyword = launchObj?.str("searchKeyword")?.takeIf { it.isNotBlank() }
        if (launchKind == LaunchKind.DEEPLINK && deeplink == null) {
            errors.add("launch.kind=deeplink 时必须提供 launch.deeplink")
        }
        if (launchKind == LaunchKind.SEARCH && searchKeyword == null) {
            errors.add("launch.kind=search 时必须提供 launch.searchKeyword")
        }

        val prep = ArrayList<PrepStep>()
        root.arr("prep").forEachIndexed { index, item ->
            val matchAny = item.strList("matchAny").filter { it.isNotBlank() }
            if (matchAny.isEmpty()) {
                errors.add("prep[$index].matchAny 不能为空")
                return@forEachIndexed
            }
            val waitMs = item.long("waitMs") ?: 1200L
            if (waitMs !in 0L..10_000L) errors.add("prep[$index].waitMs 必须在 0..10000")
            prep.add(
                PrepStep(
                    matchAny = matchAny,
                    waitMs = waitMs,
                    optional = item.bool("optional") ?: true,
                    tapAncestorMaxDepth = clampDepth(item.int("tapAncestorMaxDepth") ?: 6)
                )
            )
        }

        val claimObj = root.obj("claim")
        val matchAny = claimObj?.strList("matchAny")?.filter { it.isNotBlank() } ?: emptyList()
        val stopWhen = claimObj?.strList("stopWhen")?.filter { it.isNotBlank() } ?: emptyList()
        val maxTaps = claimObj?.int("maxTaps") ?: 12
        val intervalMs = claimObj?.long("intervalMs") ?: 180L
        val depth = clampDepth(claimObj?.int("tapAncestorMaxDepth") ?: 6)

        if (kind == StrategyKind.IN_APP && matchAny.isEmpty()) {
            errors.add("in_app 策略必须提供 claim.matchAny（否则永远点不到）")
        }
        if (maxTaps !in 1..200) errors.add("claim.maxTaps 必须在 1..200")
        if (intervalMs !in 50L..5000L) errors.add("claim.intervalMs 必须在 50..5000")

        val leadMs = root.long("leadMs") ?: 250L
        if (leadMs !in 0L..10_000L) errors.add("leadMs 必须在 0..10000")

        val warmupSeconds = root.long("warmupSeconds") ?: 240L
        if (warmupSeconds !in 30L..1800L) errors.add("warmupSeconds 必须在 30..1800")

        if (errors.isNotEmpty()) return DecodedStrategy(null, errors)

        val strategy = Strategy(
            id = id,
            name = name,
            packageName = pkg,
            kind = kind!!,
            order = root.int("order") ?: 100,
            enabledByDefault = root.bool("enabledByDefault") ?: false,
            windows = windows.sorted(),
            leadMs = leadMs,
            warmupSeconds = warmupSeconds,
            launch = LaunchSpec(launchKind, deeplink, searchKeyword),
            prep = prep,
            claim = ClaimSpec(matchAny, stopWhen, maxTaps, intervalMs, depth),
            notes = root.str("notes").orEmpty(),
            source = source
        )
        return DecodedStrategy(strategy, emptyList())
    }

    private fun clampDepth(raw: Int): Int = raw.coerceIn(0, 12)
}

/** Loads every strategy file, rejects bad ones with a reason instead of dropping them silently. */
class StrategyRepo(private val files: List<Pair<String, String>>) {

    data class LoadReport(
        val strategies: List<Strategy>,
        val errors: List<String>
    )

    fun load(): LoadReport {
        val accepted = ArrayList<Strategy>()
        val errors = ArrayList<String>()
        val seenIds = HashMap<String, String>()

        for ((name, text) in files) {
            val decoded = StrategyCodec.decode("assets:$name", text)
            val strategy = decoded.strategy
            if (strategy == null) {
                decoded.errors.forEach { errors.add("$name: $it") }
                continue
            }
            val previous = seenIds[strategy.id]
            if (previous != null) {
                errors.add("$name: id '${strategy.id}' 与 $previous 重复，已忽略")
                continue
            }
            seenIds[strategy.id] = name
            accepted.add(strategy)
        }
        accepted.sortWith(compareBy({ it.order }, { it.name }))
        return LoadReport(accepted, errors)
    }
}
