package org.abs.model

import kotlinx.serialization.Serializable

enum class ThemeMode { SYSTEM, LIGHT, DARK, BLACK }
enum class CellularPolicy { ASK, ALWAYS, NEVER }
enum class ShakeSensitivity(val gForce: Float) { VERY_LOW(2.7f), LOW(2.0f), MEDIUM(1.6f), HIGH(1.35f), VERY_HIGH(1.2f) }
enum class Haptics { OFF, LIGHT, MEDIUM, HEAVY }
enum class Orientation { NONE, PORTRAIT, LANDSCAPE }

@Serializable
data class Settings(
    // interface
    val hiddenTabs: Set<String> = emptySet(),
    val bookshelfView: Boolean = false, val listView: Boolean = false, val theme: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = false, val accent: Accent = Accent.GREEN, val language: String = "", val orientation: Orientation = Orientation.NONE,
    val haptics: Haptics = Haptics.LIGHT,
    // playback
    val disableAutoRewind: Boolean = false, val jumpBackSec: Int = 10, val jumpForwardSec: Int = 10,
    val mp3IndexSeeking: Boolean = false, val seekOnMediaControls: Boolean = false,
    val speed: Float = 1f, val perBookSpeed: Boolean = true, val bookSpeeds: Map<String, Float> = emptyMap(),
    val chapterTrack: Boolean = true, val scaleTimeBySpeed: Boolean = true, val skipSilence: Boolean = false,
    val volumeBoost: Boolean = false, val podcastSkips: Map<String, PodcastSkips> = emptyMap(),
    // sleep timer
    val sleepDefaultMin: Int = 15, val sleepDisableFade: Boolean = false, val sleepDisableVibrate: Boolean = false,
    val disableShake: Boolean = false, val shakeSensitivity: ShakeSensitivity = ShakeSensitivity.MEDIUM,
    val sleepChime: Boolean = false, val autoSleep: Boolean = false, val autoSleepStartMinute: Int = 22 * 60,
    val autoSleepEndMinute: Int = 6 * 60, val autoSleepRewind: Boolean = false, val autoSleepRewindMin: Int = 5,
    val eqPreset: EqPreset = EqPreset.FLAT, val eqCustom: List<Float> = EqPreset.FLAT.gains, val enhancer: EnhancerLevel = EnhancerLevel.OFF,
    // data
    val downloadCellular: CellularPolicy = CellularPolicy.ALWAYS, val streamCellular: CellularPolicy = CellularPolicy.ALWAYS,
    val autoDownloadNext: Int = 0,
    // android auto
    val autoGroupingLimit: Int = 100, val autoSeriesDescending: Boolean = false,
    // misc
    val autoPlayNext: Boolean = true, val volume: Float = 1f, val enhancerMethod: EnhancerMethod = EnhancerMethod.SMOOTH, val speedStep: Float = 0.05f, val showSubtitles: Boolean = false,
    val deviceId: String = "", val maskServerAddress: Boolean = false, val hideYearBanner: Boolean = false,
) {
    fun sleep() = SleepSettings(
        fadeOut = !sleepDisableFade, chime = sleepChime, shakeToReset = !disableShake, vibrateOnReset = !sleepDisableVibrate,
        auto = autoSleep, autoStartMinute = autoSleepStartMinute, autoEndMinute = autoSleepEndMinute,
        autoRewind = autoSleepRewind, autoRewindMs = autoSleepRewindMin * 60_000L, defaultLengthMs = sleepDefaultMin * 60_000L,
    )
    fun dsp() = DspConfig(if (eqPreset == EqPreset.CUSTOM) eqCustom else eqPreset.gains, enhancer, enhancerMethod)
    fun speedFor(itemId: String) = if (perBookSpeed) bookSpeeds[itemId] ?: speed else speed
    fun withSpeed(itemId: String, value: Float): Settings {
        val v = clampSpeed(value)
        return if (perBookSpeed) copy(bookSpeeds = bookSpeeds + (itemId to v), speed = v) else copy(speed = v)
    }
}

@Serializable data class PodcastSkips(val jumpBackSec: Int? = null, val jumpForwardSec: Int? = null, val introSec: Int = 0, val outroSec: Int = 0)

fun clampSpeed(v: Float): Float = (Math.round(v * 20) / 20f).coerceIn(0.5f, 3f)

@Serializable
data class ServerConnection(
    val id: String, val name: String, val address: String, val userId: String, val username: String,
    val accessToken: String? = null, val refreshToken: String? = null, val customHeaders: Map<String, String> = emptyMap(),
    val version: String = "", val lastLibraryId: String? = null,
)

/** The tabs to offer. Hiding every one of them shows them all, so there is always somewhere to be. */
fun visibleTabs(all: List<String>, hidden: Set<String>): List<String> = all.filterNot { it in hidden }.ifEmpty { all }
