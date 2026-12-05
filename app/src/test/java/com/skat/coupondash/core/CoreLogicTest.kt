package com.skat.coupondash.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class TriggerMathTest {

    private val eight = Window(8, 0, 0)

    @Test
    fun windowParseAcceptsTwoAndThreeParts() {
        assertEquals(Window(8, 0, 0), Window.parse("08:00"))
        assertEquals(Window(8, 0, 0), Window.parse("8:00"))
        assertEquals(Window(20, 30, 15), Window.parse("20:30:15"))
    }

    @Test
    fun windowParseRejectsGarbage() {
        assertNull(Window.parse("24:00"))
        assertNull(Window.parse("08:60"))
        assertNull(Window.parse("8-00"))
        assertNull(Window.parse(""))
        assertNull(Window.parse("08:00:00:00"))
    }

    @Test
    fun nextWindowIsTodayWhenStillAhead() {
        val now = LocalDateTime.of(2026, 12, 5, 7, 59, 0)
        assertEquals(LocalDateTime.of(2026, 12, 5, 8, 0, 0), TriggerMath.nextWindow(now, listOf(eight)))
    }

    @Test
    fun nextWindowRollsToTomorrowAfterTheWindow() {
        val now = LocalDateTime.of(2026, 12, 5, 8, 0, 1)
        assertEquals(LocalDateTime.of(2026, 12, 6, 8, 0, 0), TriggerMath.nextWindow(now, listOf(eight)))
    }

    @Test
    fun exactlyAtWindowRollsToTomorrowToAvoidDoubleFire() {
        val now = LocalDateTime.of(2026, 12, 5, 8, 0, 0)
        assertEquals(LocalDateTime.of(2026, 12, 6, 8, 0, 0), TriggerMath.nextWindow(now, listOf(eight)))
    }

    @Test
    fun multipleWindowsPickEarliestAhead() {
        val now = LocalDateTime.of(2026, 12, 5, 9, 0, 0)
        val windows = listOf(Window(20, 0, 0), Window(8, 0, 0), Window(10, 0, 0))
        assertEquals(LocalDateTime.of(2026, 12, 5, 10, 0, 0), TriggerMath.nextWindow(now, windows))
    }

    @Test
    fun noWindowsMeansNoPlan() {
        assertNull(TriggerMath.nextWindow(LocalDateTime.now(), emptyList()))
    }

    @Test
    fun fireDelaySubtractsLeadAndOffset() {
        val now = 1_000_000L
        val target = 1_060_000L
        // no lead, no offset -> 60s
        assertEquals(60_000L, TriggerMath.fireDelayMs(now, target, 0, 0))
        // 1.2s lead -> 58.8s
        assertEquals(58_800L, TriggerMath.fireDelayMs(now, target, 1_200, 0))
        // device clock 300ms fast (offset = server - local = -300): real 08:00 arrives when the
        // local clock already reads 08:00:00.300, so there is 300ms MORE to wait.
        assertEquals(59_100L, TriggerMath.fireDelayMs(now, target, 1_200, -300))
        // device clock 300ms slow: real 08:00 arrives at local 07:59:59.700 -> 300ms LESS to wait.
        assertEquals(58_500L, TriggerMath.fireDelayMs(now, target, 1_200, 300))
    }

    @Test
    fun shouldArmNowUsesWarmupInclusive() {
        assertTrue(TriggerMath.shouldArmNow(0, 240))
        assertTrue(TriggerMath.shouldArmNow(240_000, 240))
        assertFalse(TriggerMath.shouldArmNow(240_001, 240))
        assertFalse(TriggerMath.shouldArmNow(-1, 240))
    }

    @Test
    fun alarmPlannerArmsExactlyWarmupBeforeTarget() {
        val now = 1_000_000L
        val target = now + 600_000L // 10 min ahead
        assertEquals(target - 240_000L, ArmPlanner.alarmAt(now, target, 240))
    }

    @Test
    fun alarmPlannerDoesNotLoseATodayWindowOpenedLate() {
        // 07:58, target 08:00, warmup 240s: the ideal alarm (07:56) is already in the past.
        val now = 1_000_000L
        val target = now + 120_000L
        assertEquals(now + 1_000L, ArmPlanner.alarmAt(now, target, 240))
    }

    @Test
    fun alarmPlannerSkipsWindowsThatAlreadyPassed() {
        val now = 1_000_000L
        assertNull(ArmPlanner.alarmAt(now, now, 240))
        assertNull(ArmPlanner.alarmAt(now, now - 1, 240))
    }
}

class ClockMathTest {

    @Test
    fun emptySamplesYieldNull() {
        assertNull(ClockMath.estimate(emptyList()))
    }

    @Test
    fun picksFastestHalfAndMedianOffset() {
        val samples = listOf(
            TimeSample(serverEpochMs = 1_000_500, sendElapsedMs = 0, recvElapsedMs = 600),   // rtt 600, offset +200
            TimeSample(serverEpochMs = 1_000_120, sendElapsedMs = 0, recvElapsedMs = 40),    // rtt 40,  offset +100
            TimeSample(serverEpochMs = 1_000_140, sendElapsedMs = 0, recvElapsedMs = 40),    // rtt 40,  offset +120
            TimeSample(serverEpochMs = 1_000_000, sendElapsedMs = 0, recvElapsedMs = 800)    // rtt 800, offset -400
        )
        val est = ClockMath.estimate(samples)
        assertNotNull(est)
        // fastest half = the two 40ms samples -> absolute offsets 1_000_100 and 1_000_120 -> median
        assertEquals(1_000_120L, est!!.offsetMs)
        assertEquals(40L, est.bestRttMs)
        assertEquals(20L, est.spreadMs)
        assertTrue(est.confident)
    }

    @Test
    fun singleSampleIsNotConfident() {
        val est = ClockMath.estimate(listOf(TimeSample(5_000_000, 100, 160)))
        assertEquals(5_000_000L - 130L, est!!.offsetMs)
        assertFalse(est.confident)
    }

    @Test
    fun noisySamplesDropConfidence() {
        val samples = (0 until 5).map {
            TimeSample(1_000_000L + it * 500L, 0, 60)
        }
        val est = ClockMath.estimate(samples)!!
        assertTrue(est.spreadMs >= 120)
        assertFalse(est.confident)
    }
}

class StrategyCodecTest {

    private val good = """
        {
          "id": "jd",
          "name": "京东",
          "package": "com.jingdong.app.mall",
          "kind": "in_app",
          "order": 10,
          "enabledByDefault": true,
          "windows": ["08:00", "20:00"],
          "leadMs": 900,
          "warmupSeconds": 300,
          "launch": {"kind": "resume"},
          "prep": [{"matchAny": ["国家补贴"], "waitMs": 1500, "optional": true}],
          "claim": {
            "matchAny": ["立即领取", "领取"],
            "stopWhen": ["已领取"],
            "maxTaps": 10,
            "intervalMs": 200
          },
          "notes": "测试"
        }
    """.trimIndent()

    @Test
    fun decodesAValidStrategy() {
        val d = StrategyCodec.decode("assets:jd.json", good)
        assertTrue(d.errors.toString(), d.ok)
        val s = d.strategy!!
        assertEquals("jd", s.id)
        assertEquals(2, s.windows.size)
        assertEquals(Window(8, 0, 0), s.windows[0])
        assertEquals(900L, s.leadMs)
        assertEquals(300L, s.warmupSeconds)
        assertEquals(6, s.claim.tapAncestorMaxDepth)
        assertTrue(s.autoCapable)
    }

    @Test
    fun rejectsUnknownKindWithReadableReason() {
        val d = StrategyCodec.decode("assets:x.json", good.replace("\"in_app\"", "\"selenium\""))
        assertNull(d.strategy)
        assertTrue(d.errors.any { it.contains("kind 未知") })
    }

    @Test
    fun rejectsInAppWithoutClaimText() {
        val bad = good.replace("\"matchAny\": [\"立即领取\", \"领取\"]", "\"matchAny\": []")
        val d = StrategyCodec.decode("assets:x.json", bad)
        assertNull(d.strategy)
        assertTrue(d.errors.any { it.contains("claim.matchAny") })
    }

    @Test
    fun rejectsBadWindowList() {
        val d = StrategyCodec.decode("assets:x.json", good.replace("\"08:00\", \"20:00\"", "\"08:00\", \"25:00\""))
        assertNull(d.strategy)
        assertTrue(d.errors.any { it.contains("windows") })
    }

    @Test
    fun manualStrategyNeedsNoClaimText() {
        val manual = good
            .replace("\"in_app\"", "\"manual\"")
            .replace("\"matchAny\": [\"立即领取\", \"领取\"]", "\"matchAny\": []")
        val d = StrategyCodec.decode("assets:x.json", manual)
        assertTrue(d.errors.toString(), d.ok)
        assertFalse(d.strategy!!.autoCapable)
    }

    @Test
    fun deeplinkLaunchRequiresUrl() {
        val d = StrategyCodec.decode("assets:x.json", good.replace("{\"kind\": \"resume\"}", "{\"kind\": \"deeplink\"}"))
        assertNull(d.strategy)
        assertTrue(d.errors.any { it.contains("deeplink") })
    }

    @Test
    fun repoRejectsDuplicatesAndKeepsGoodOnes() {
        val other = good.replace("\"id\": \"jd\"", "\"id\": \"tb\"").replace("\"name\": \"京东\"", "\"name\": \"淘宝\"")
        val broken = good.replace("\"id\": \"jd\"", "\"id\": \"bad id\"")
        val report = StrategyRepo(listOf("jd.json" to good, "tb.json" to other, "broken.json" to broken)).load()
        assertEquals(2, report.strategies.size)
        assertEquals(1, report.errors.size)
        assertTrue(report.errors[0].contains("broken.json"))
        assertTrue(report.errors[0].contains("id 必须"))
    }

    @Test
    fun repoRejectsDuplicateIds() {
        val report = StrategyRepo(listOf("a.json" to good, "b.json" to good)).load()
        assertEquals(1, report.strategies.size)
        assertTrue(report.errors.any { it.contains("重复") })
    }
}

/**
 * Guards the real shipped strategy files, not a copy: a typo in assets/strategies breaks CI
 * instead of silently producing an app that never taps anything.
 */
class BundledStrategyTest {

    @Test
    fun everyBundledStrategyDecodesAndIsScheduledAtEight() {
        val dir = java.io.File("src/main/assets/strategies")
        assertTrue("assets/strategies not found at ${dir.absolutePath}", dir.isDirectory)
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.sortedBy { it.name }
            .orEmpty()
        assertTrue("no strategy files", files.isNotEmpty())

        val report = StrategyRepo(files.map { it.name to it.readText() }).load()
        assertEquals("rejected: ${report.errors}", 0, report.errors.size)
        assertEquals(files.size, report.strategies.size)

        val jd = report.strategies.firstOrNull { it.id == "jd" }
        assertNotNull("jd strategy missing", jd)
        assertTrue("jd must fire at 08:00", jd!!.windows.contains(Window(8, 0, 0)))
        assertTrue("jd must be auto-capable", jd.autoCapable)
        assertEquals("com.jingdong.app.mall", jd.packageName)

        for (s in report.strategies) {
            assertTrue("${s.id}: windows empty", s.windows.isNotEmpty())
            assertTrue("${s.id}: warmup out of range", s.warmupSeconds in 30L..1800L)
            assertTrue("${s.id}: lead out of range", s.leadMs in 0L..10_000L)
        }
    }
}
