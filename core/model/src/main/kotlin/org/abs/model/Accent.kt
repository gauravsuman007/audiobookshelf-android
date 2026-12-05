package org.abs.model

/** Accent choices, with a shade for light backgrounds and one for dark. Values are ARGB. */
enum class Accent(val label: String, val light: Long, val dark: Long) {
    GREEN("Green", 0xFF2E5E4E, 0xFF8FD3B8),
    BLUE("Blue", 0xFF1D5FA8, 0xFFA4C9FF),
    PURPLE("Purple", 0xFF6750A4, 0xFFD0BCFF),
    RED("Red", 0xFFB3261E, 0xFFFFB4AB),
    ORANGE("Orange", 0xFF8B5000, 0xFFFFB870),
    PINK("Pink", 0xFF9C4068, 0xFFFFB0CB),
    TEAL("Teal", 0xFF006A6A, 0xFF4CDADA),
    GOLD("Gold", 0xFF6D5E00, 0xFFE2C54B),
}
