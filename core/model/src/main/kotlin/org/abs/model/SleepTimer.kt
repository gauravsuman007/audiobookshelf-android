package org.abs.model

import kotlin.math.roundToInt

data class SleepSettings(
    val fadeOut: Boolean = true,
    val chime: Boolean = false,
    val shakeToReset: Boolean = true,
    val vibrateOnReset: Boolean = true,
    val auto: Boolean = false,
    val autoStartMinute: Int = 22 * 60,
    val autoEndMinute: Int = 6 * 60,
    val autoRewind: Boolean = false,
    val autoRewindMs: Long = 300_000,
    val defaultLengthMs: Long = 900_000,
)

/** What the engine needs from the player. */
interface SleepPlayer {
    val positionMs: Long
    val durationMs: Long
    val isPlaying: Boolean
    val speed: Float
    fun setVolume(volume: Float)
    fun pause()
    fun play()
    fun seekBack(ms: Long)
    /** End of the current chapter (or track), and of the one after it. */
    fun chapterEndMs(): Long?
    fun nextChapterEndMs(): Long?
    fun chime()
    fun vibrate()
}

/** Port of the old app's SleepTimerManager. Call [tick] once a second. Single-threaded. */
class SleepTimer(
    private val player: SleepPlayer,
    private val settings: () -> SleepSettings,
    private val now: () -> Long,
    private val minuteOfDay: () -> Int,
) {
    var isRunning = false; private set
    var isAuto = false; private set
    private var length = 0L // 0 means "end of chapter"
    private var endPosition = 0L
    private var elapsed = 0L
    private var finishedAt = 0L
    private var autoDisabled = false
    private var sessionId = ""

    val isEndOfChapter: Boolean get() = isRunning && endPosition > 0

    /** Seconds left in wall-clock terms, or 0 when idle. */
    fun remainingSeconds(): Int = when {
        !isRunning -> 0
        endPosition == 0L -> ((length - elapsed) / 1000.0).roundToInt()
        else -> (((endPosition - player.positionMs) / 1000) / player.speed.toDouble()).roundToInt()
    }

    fun start(session: String, lengthMs: Long): Boolean {
        sessionId = session
        isAuto = false
        return set(lengthMs)
    }

    fun startEndOfChapter(session: String): Boolean = start(session, 0)

    private fun set(lengthMs: Long): Boolean {
        finishedAt = 0
        elapsed = 0
        player.setVolume(1f)
        var end = 0L
        if (lengthMs == 0L) {
            var chapterEnd = player.chapterEndMs() ?: return false
            // Nearly over (often after an auto-rewind): aim for the following chapter.
            if (chapterEnd - player.positionMs < 10_000) {
                val next = player.nextChapterEndMs() ?: return false
                if (next == chapterEnd) return false
                chapterEnd = next
            }
            end = minOf(chapterEnd, player.durationMs)
        }
        length = lengthMs
        endPosition = end
        isRunning = true
        return true
    }

    fun cancel() {
        if (isAuto) autoDisabled = true
        clear()
    }

    private fun clear() {
        isRunning = false
        endPosition = 0
        player.setVolume(1f)
    }

    fun tick() {
        if (!isRunning || !player.isPlaying) return
        elapsed += 1000
        val left = remainingSeconds()
        val s = settings()
        if (left == 30 && elapsed > 1 && s.chime) player.chime()
        when {
            left <= 0 -> {
                player.pause()
                clear()
                finishedAt = now()
            }
            left <= 60 && s.fadeOut -> player.setVolume(1f - (1 - left / 60f) * 0.9f)
            else -> player.setVolume(1f)
        }
    }

    fun adjust(deltaMs: Long) {
        if (!isRunning) return
        if (endPosition == 0L) {
            length = if (deltaMs >= 0) minOf(length + deltaMs, player.durationMs - player.positionMs)
            else maxOf(length + deltaMs, 1000)
        } else {
            val scaled = endPosition + (deltaMs * player.speed).toLong()
            endPosition = if (deltaMs >= 0) minOf(scaled, player.durationMs)
            else maxOf(scaled, player.positionMs + 1000)
        }
        player.setVolume(1f)
    }

    fun onShake() {
        if (!((isRunning && player.isPlaying) || finishedAt > 0)) return
        if (settings().shakeToReset) reset()
    }

    private fun reset() {
        if (isRunning) {
            if (length != 0L && elapsed <= 3000) return
        } else {
            if (finishedAt <= 0) return
            // Grace window is two minutes; a length of 1 s means the user subtracted it away.
            if (now() - finishedAt > GRACE_MS || length == 1000L) {
                finishedAt = 0
                return
            }
            rewindForAuto()
        }
        if (settings().vibrateOnReset) player.vibrate()
        set(length)
        player.play()
    }

    private fun rewindForAuto() {
        val s = settings()
        if (isAuto && s.autoRewind) player.seekBack(s.autoRewindMs)
    }

    fun onPlay(session: String) {
        if (sessionId == session || isRunning) reset()
        sessionId = session
        checkAuto()
    }

    private fun checkAuto() {
        if (isRunning) return
        val s = settings()
        if (!s.auto) return
        val inWindow = inWindow(minuteOfDay(), s.autoStartMinute, s.autoEndMinute)
        if (autoDisabled) {
            if (!inWindow) autoDisabled = false
            return
        }
        if (!inWindow) return
        rewindForAuto() // before isAuto is set, so the first start of a night never rewinds
        isAuto = true
        set(s.defaultLengthMs)
    }

    companion object {
        const val GRACE_MS = 120_000L

        fun inWindow(minute: Int, start: Int, end: Int): Boolean =
            if (start <= end) minute in start until end else minute >= start || minute < end
    }
}
