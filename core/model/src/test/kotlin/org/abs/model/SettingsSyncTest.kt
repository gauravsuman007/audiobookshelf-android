package org.abs.model

import org.junit.Assert.*
import org.junit.Test

class SettingsSyncTest {
    @Test fun newestProgressWins() {
        val old = MediaProgress(lastUpdate = 1); val new = MediaProgress(lastUpdate = 2)
        assertTrue(serverProgressWins(old, new)); assertTrue(serverProgressWins(null, old))
        assertFalse(serverProgressWins(new, old)); assertFalse(serverProgressWins(new, new)); assertFalse(serverProgressWins(old, null))
    }
    @Test fun progressMath() {
        assertEquals(0.5, progressOf(5.0, 10.0), 0.0); assertEquals(0.0, progressOf(5.0, 0.0), 0.0); assertEquals(1.0, progressOf(20.0, 10.0), 0.0)
        assertTrue(isNearEnd(91.0, 100.0)); assertFalse(isNearEnd(80.0, 100.0)); assertFalse(isNearEnd(0.0, 0.0))
        assertEquals("a/e", progressKey("a", "e")); assertEquals("a", progressKey("a", null))
    }
    @Test fun failedSyncKeepsListenedTime() {
        val acc = ListenAccumulator()
        acc.add(14.0); assertFalse(acc.isDue); acc.add(1.0); acc.add(-4.0); assertTrue(acc.isDue)
        val taken = acc.take(); assertEquals(0.0, acc.pendingSec, 0.0); acc.restore(taken); assertEquals(15.0, acc.pendingSec, 0.0)
    }
    @Test fun headsetClicks() {
        assertEquals(listOf(ClickAction.PLAY_PAUSE, ClickAction.JUMP_FORWARD, ClickAction.JUMP_BACK, ClickAction.JUMP_BACK), (1..4).map(::clickAction))
    }
    @Test fun cellularPolicies() {
        assertEquals(NetworkDecision.OFFLINE, cellularDecision(false, false, CellularPolicy.ALWAYS))
        assertEquals(NetworkDecision.ALLOW, cellularDecision(true, false, CellularPolicy.NEVER))
        assertEquals(NetworkDecision.ASK, cellularDecision(true, true, CellularPolicy.ASK))
        assertEquals(NetworkDecision.DENY, cellularDecision(true, true, CellularPolicy.NEVER))
    }
    @Test fun autoGrouping() {
        assertNull(groupByInitial(listOf("a"), 1) { it })
        assertEquals(listOf("#", "A", "B"), groupByInitial(listOf("beta", "1984", "Alpha"), 2) { it }!!.keys.toList())
    }
    @Test fun seriesSequenceIsNumeric() {
        val s = listOf("10", null, "2", "1.5")
        assertEquals(listOf("1.5", "2", "10", null), sortBySequence(s, false) { it })
        assertEquals(listOf("10", "2", "1.5", null), sortBySequence(s, true) { it })
    }
    @Test fun fileNamesCannotTraverse() {
        listOf("../../etc/passwd", "..", "a/b\\c", "").forEach {
            val n = safeFileName(it); assertFalse(n.contains('/') || n.contains('\\')); assertFalse(n.startsWith(".")); assertTrue(n.isNotEmpty())
        }
    }
    @Test fun ebookFormats() {
        assertEquals(EbookKind.MOBI, ebookKind("book.AZW3")); assertEquals(EbookKind.EPUB, ebookKind("epub")); assertEquals(EbookKind.UNSUPPORTED, ebookKind("x.txt"))
    }
    @Test fun speedPerBookAndClamping() {
        val s = Settings().withSpeed("a", 1.52f)
        assertEquals(1.5f, s.speedFor("a")); assertEquals(1.5f, s.speedFor("other"))
        assertEquals(1f, Settings(perBookSpeed = false, bookSpeeds = mapOf("a" to 2f)).speedFor("a"))
        assertEquals(3f, clampSpeed(9f)); assertEquals(0.5f, clampSpeed(0f))
    }
    @Test fun sleepSettingsFollowUserSettings() {
        val s = Settings(sleepDisableFade = true, autoSleep = true, autoSleepRewindMin = 2).sleep()
        assertFalse(s.fadeOut); assertTrue(s.auto); assertEquals(120_000, s.autoRewindMs)
    }
}
