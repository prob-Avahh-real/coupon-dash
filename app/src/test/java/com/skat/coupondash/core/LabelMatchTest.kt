package com.skat.coupondash.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LabelMatchTest {

    @Test
    fun normalizeStripsAsciiFullWidthAndNbsp() {
        assertEquals("立即领取", LabelMatch.normalize(" 立 即\u3000领取 "))
        assertEquals("AB", LabelMatch.normalize("A\u00A0B"))
    }

    @Test
    fun firstHitIgnoresSpacingInsideLabels() {
        val labels = listOf("¥ 1999", "立 即 领 取", "国家补贴")
        assertEquals("立即领取", LabelMatch.firstHit(labels, listOf("立即领取")))
        assertEquals("国家补贴", LabelMatch.firstHit(labels, listOf("补贴专区", "国家补贴")))
        assertNull(LabelMatch.firstHit(labels, listOf("已领取")))
    }

    @Test
    fun firstHitReturnsNullForEmptyKeywords() {
        assertNull(LabelMatch.firstHit(listOf("立即领取"), emptyList()))
        assertNull(LabelMatch.firstHit(listOf("立即领取"), listOf("  ")))
    }

    @Test
    fun soldOutBeatsSuccessWhenPhraseContainsBoth() {
        // "今日已领完" contains "已领" — the naive check would report SUCCESS.
        assertEquals(RunStatus.SOLD_OUT, LabelMatch.classifyStop("今日已领完"))
        assertEquals(RunStatus.SOLD_OUT, LabelMatch.classifyStop("本场已抢光"))
        assertEquals(RunStatus.SOLD_OUT, LabelMatch.classifyStop("明天再来"))
        assertEquals(RunStatus.SOLD_OUT, LabelMatch.classifyStop("额度已发完"))
    }

    @Test
    fun quotaExhaustedIsNotSoldOut() {
        assertEquals(RunStatus.ALREADY_CLAIMED, LabelMatch.classifyStop("已达上限"))
        assertEquals(RunStatus.ALREADY_CLAIMED, LabelMatch.classifyStop("您已参与本次活动"))
        assertEquals(RunStatus.ALREADY_CLAIMED, LabelMatch.classifyStop("该资格已享受"))
    }

    @Test
    fun successPhrases() {
        assertEquals(RunStatus.SUCCESS, LabelMatch.classifyStop("已领取"))
        assertEquals(RunStatus.SUCCESS, LabelMatch.classifyStop("领取成功"))
        assertEquals(RunStatus.SUCCESS, LabelMatch.classifyStop("恭喜，领取成功"))
    }

    @Test
    fun unknownPhraseStaysUnconfirmed() {
        assertEquals(RunStatus.UNCONFIRMED, LabelMatch.classifyStop("活动太火爆了"))
        assertEquals(RunStatus.UNCONFIRMED, LabelMatch.classifyStop(""))
    }
}
