package org.abs.model

import org.junit.Assert.*
import org.junit.Test

class SleepTimerTest {
    private class FakePlayer : SleepPlayer {
        override var positionMs = 0L
        override var durationMs = 3_600_000L
        override var isPlaying = true
        override var speed = 1f
        var vol = 1f
        var chimes = 0
        var vibrations = 0
        var rewound = 0L
        var chapterEnd: Long? = 600_000
        var nextEnd: Long? = 1_200_000
        override fun setVolume(volume: Float) { vol = volume }
        override fun pause() { isPlaying = false }
        override fun play() { isPlaying = true }
        override fun seekBack(ms: Long) { rewound += ms }
        override fun chapterEndMs() = chapterEnd
        override fun nextChapterEndMs() = nextEnd
        override fun chime() { chimes++ }
        override fun vibrate() { vibrations++ }
    }

    private val p = FakePlayer()
    private var settings = SleepSettings()
    private var now = 1_000L
    private var minute = 12 * 60
    private val timer = SleepTimer(p, { settings }, { now }, { minute })

    private fun tick(n: Int) = repeat(n) { timer.tick() }

    @Test fun pausesWhenTimeRunsOut() {
        timer.start("a", 90_000)
        tick(89)
        assertTrue(p.isPlaying)
        tick(1)
        assertFalse(p.isPlaying)
        assertFalse(timer.isRunning)
        assertEquals(1f, p.vol)
    }

    @Test fun doesNotCountWhilePaused() {
        timer.start("a", 90_000)
        p.isPlaying = false
        tick(200)
        assertEquals(90, timer.remainingSeconds())
    }

    @Test fun fadesInLastMinuteUnlessDisabled() {
        timer.start("a", 90_000)
        tick(60)
        assertEquals(0.55f, p.vol, 0.001f)
        settings = settings.copy(fadeOut = false)
        tick(1)
        assertEquals(1f, p.vol)
    }

    @Test fun chimesOnceAtThirtySeconds() {
        settings = settings.copy(chime = true)
        timer.start("a", 90_000)
        tick(90)
        assertEquals(1, p.chimes)
    }

    @Test fun endOfChapterScalesBySpeed() {
        p.speed = 2f
        assertTrue(timer.startEndOfChapter("a"))
        assertEquals(300, timer.remainingSeconds())
    }

    @Test fun endOfChapterSkipsToNextWhenNearlyDone() {
        p.positionMs = 595_000
        timer.startEndOfChapter("a")
        assertEquals(605, timer.remainingSeconds())
    }

    @Test fun endOfChapterFailsWithoutChapter() {
        p.chapterEnd = null
        assertFalse(timer.startEndOfChapter("a"))
        assertFalse(timer.isRunning)
    }

    @Test fun adjustClampsBothWays() {
        timer.start("a", 60_000)
        timer.adjust(-300_000)
        assertEquals(1, timer.remainingSeconds())
        timer.adjust(100_000_000)
        assertEquals(3600, timer.remainingSeconds())
    }

    @Test fun shakeRestartsRunningTimerAfterThreeSeconds() {
        timer.start("a", 60_000)
        tick(2)
        timer.onShake()
        assertEquals(58, timer.remainingSeconds())
        tick(10)
        timer.onShake()
        assertEquals(60, timer.remainingSeconds())
        assertEquals(1, p.vibrations)
    }

    @Test fun shakeCanBeDisabled() {
        settings = settings.copy(shakeToReset = false)
        timer.start("a", 60_000)
        tick(10)
        timer.onShake()
        assertEquals(50, timer.remainingSeconds())
    }

    @Test fun playWithinGraceRestartsButNotAfter() {
        timer.start("a", 5_000)
        tick(5)
        now += 60_000
        timer.onPlay("a")
        assertTrue(timer.isRunning)
        tick(5)
        now += SleepTimer.GRACE_MS + 1
        timer.onPlay("a")
        assertFalse(timer.isRunning)
    }

    @Test fun autoTimerStartsOnlyInsideWindowAndRewindsOnLaterStarts() {
        settings = settings.copy(auto = true, autoRewind = true, defaultLengthMs = 5_000)
        timer.onPlay("a")
        assertFalse(timer.isRunning)
        minute = 23 * 60
        timer.onPlay("a")
        assertTrue(timer.isAuto)
        assertEquals(0, p.rewound)
        tick(5)
        timer.onPlay("a")
        assertEquals(300_000, p.rewound)
    }

    @Test fun cancellingAutoTimerDisablesItUntilWindowEnds() {
        settings = settings.copy(auto = true)
        minute = 60
        timer.onPlay("a")
        timer.cancel()
        timer.onPlay("a")
        assertFalse(timer.isRunning)
        minute = 12 * 60
        timer.onPlay("a")
        minute = 23 * 60
        timer.onPlay("a")
        assertTrue(timer.isRunning)
    }

    @Test fun windowWrapsMidnight() {
        assertTrue(SleepTimer.inWindow(0, 1320, 360))
        assertTrue(SleepTimer.inWindow(1320, 1320, 360))
        assertFalse(SleepTimer.inWindow(360, 1320, 360))
    }
}
