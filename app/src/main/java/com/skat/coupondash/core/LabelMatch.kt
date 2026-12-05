package com.skat.coupondash.core

/**
 * Text matching rules shared by the accessibility layer and the result classifier.
 *
 * Kept in `core` on purpose: "did we match the right button" and "did that phrase mean success"
 * are the two decisions most likely to be wrong, and they are pure logic — testable without a
 * phone.
 */
object LabelMatch {

    /** Removes every kind of whitespace, including the full-width/nbsp variants Chinese UIs use. */
    private val WS = Regex("[\\s\\u00A0\\u3000]+")

    fun normalize(s: String): String = s.replace(WS, "")

    /**
     * Returns the first keyword that occurs in any label (normalized, case-sensitive — Chinese has
     * no case, and lowercasing would fold product names unexpectedly).
     */
    fun firstHit(labels: Iterable<String>, keywords: List<String>): String? {
        val ks = keywords.map { normalize(it) }.filter { it.isNotEmpty() }
        if (ks.isEmpty()) return null
        for (label in labels) {
            val n = normalize(label)
            if (n.isEmpty()) continue
            for (k in ks) {
                if (n.contains(k)) return k
            }
        }
        return null
    }

    /**
     * Maps a stop phrase to an outcome.
     *
     * Order matters: "今日已领完" contains "已领" and must be SOLD_OUT, not SUCCESS. Check the
     * negative phrases first, then the "already used my quota" family, then success.
     */
    fun classifyStop(hit: String): RunStatus {
        val h = normalize(hit)
        return when {
            h.contains("抢光") || h.contains("领完") || h.contains("无库存") ||
                h.contains("已结束") || h.contains("明天再来") || h.contains("已发完") -> RunStatus.SOLD_OUT
            h.contains("上限") || h.contains("已参与") || h.contains("已享受") ||
                h.contains("已用") -> RunStatus.ALREADY_CLAIMED
            h.contains("已领") || h.contains("成功") || h.contains("恭喜") -> RunStatus.SUCCESS
            else -> RunStatus.UNCONFIRMED
        }
    }
}
