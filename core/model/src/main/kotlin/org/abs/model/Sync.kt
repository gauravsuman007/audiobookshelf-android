package org.abs.model

/** Newest lastUpdate wins. Returns true when the server copy should replace the local one. */
fun serverProgressWins(local: MediaProgress?, server: MediaProgress?): Boolean =
    server != null && (local == null || server.lastUpdate > local.lastUpdate)

fun progressKey(itemId: String, episodeId: String?) = if (episodeId == null) itemId else "$itemId/$episodeId"

fun progressOf(currentSec: Double, durationSec: Double): Double =
    if (durationSec <= 0) 0.0 else (currentSec / durationSec).coerceIn(0.0, 1.0)

/** Server default: finished when ten seconds or less remain. */
fun isNearEnd(currentSec: Double, durationSec: Double) = durationSec > 0 && durationSec - currentSec <= 10

/**
 * Collects listened time between server syncs. A failed sync keeps its seconds so they are
 * sent with the next one.
 */
class ListenAccumulator(private val intervalSec: Double = 15.0) {
    var pendingSec = 0.0; private set
    fun add(seconds: Double) { if (seconds > 0) pendingSec += seconds }
    val isDue: Boolean get() = pendingSec >= intervalSec
    fun take(): Double = pendingSec.also { pendingSec = 0.0 }
    fun restore(seconds: Double) = add(seconds)
}

/** Headset clicks: one toggles, two jump forward, three or more jump back. */
enum class ClickAction { PLAY_PAUSE, JUMP_FORWARD, JUMP_BACK }
fun clickAction(count: Int) = when {
    count <= 1 -> ClickAction.PLAY_PAUSE
    count == 2 -> ClickAction.JUMP_FORWARD
    else -> ClickAction.JUMP_BACK
}

enum class NetworkDecision { ALLOW, ASK, DENY, OFFLINE }
fun cellularDecision(connected: Boolean, metered: Boolean, policy: CellularPolicy) = when {
    !connected -> NetworkDecision.OFFLINE
    !metered || policy == CellularPolicy.ALWAYS -> NetworkDecision.ALLOW
    policy == CellularPolicy.ASK -> NetworkDecision.ASK
    else -> NetworkDecision.DENY
}

/** Android Auto groups long lists by first letter once they pass the limit. */
fun <T> groupByInitial(items: List<T>, limit: Int, name: (T) -> String): Map<String, List<T>>? {
    if (items.size <= limit) return null
    return items.sortedBy { name(it).uppercase() }.groupBy { name(it).trim().firstOrNull()?.uppercaseChar()?.takeIf(Char::isLetter)?.toString() ?: "#" }
}

/** Series order by numeric sequence ("2" before "10"), unnumbered last. */
fun <T> sortBySequence(items: List<T>, descending: Boolean, sequence: (T) -> String?): List<T> {
    val (numbered, rest) = items.partition { sequence(it)?.toDoubleOrNull() != null }
    val sorted = numbered.sortedBy { sequence(it)!!.toDouble() }
    return (if (descending) sorted.reversed() else sorted) + rest
}

/** File names that are safe on internal and SAF storage and cannot escape their folder. */
fun safeFileName(name: String): String =
    name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim().trimStart('.').take(120).ifEmpty { "file" }

/** What an ebook file needs to be opened with. */
enum class EbookKind { EPUB, PDF, MOBI, CBZ, CBR, UNSUPPORTED }
fun ebookKind(formatOrName: String) = when (formatOrName.substringAfterLast('.').lowercase()) {
    "epub" -> EbookKind.EPUB; "pdf" -> EbookKind.PDF; "mobi", "azw3" -> EbookKind.MOBI
    "cbz" -> EbookKind.CBZ; "cbr" -> EbookKind.CBR; else -> EbookKind.UNSUPPORTED
}
