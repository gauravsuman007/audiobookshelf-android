package org.abs.model

import kotlinx.serialization.Serializable

enum class ReaderTheme(val background: String, val foreground: String) { LIGHT("#ffffff", "#111111"), DARK("#232323", "#dddddd"), BLACK("#000000", "#cccccc") }
enum class VolumeNav { OFF, NORMAL, MIRRORED }

@Serializable data class ReaderSettings(
    val theme: ReaderTheme = ReaderTheme.DARK, val fontScale: Int = 100, val lineSpacing: Float = 1.4f, val serif: Boolean = true,
    val boldness: Int = 0, val singlePage: Boolean = false, val keepScreenOn: Boolean = false,
    val volumeNav: VolumeNav = VolumeNav.OFF, val volumeNavWhilePlaying: Boolean = false,
) {
    /** True when a volume key press should turn forward, false for back, null to leave it to the system. */
    fun turnsForward(volumeUp: Boolean, audioPlaying: Boolean): Boolean? = when {
        volumeNav == VolumeNav.OFF || audioPlaying && !volumeNavWhilePlaying -> null
        volumeNav == VolumeNav.NORMAL -> !volumeUp
        else -> volumeUp
    }
}
