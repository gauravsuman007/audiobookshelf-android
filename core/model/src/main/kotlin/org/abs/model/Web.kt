package org.abs.model

import kotlinx.serialization.json.*

/** What the signed-in user may do. Admins can do everything; others follow their permission flags. */
data class Access(val type: String = "user", val p: Permissions = Permissions()) {
    val admin get() = type == "admin" || type == "root"
    val update get() = admin || p.update
    val delete get() = admin || p.delete
    val upload get() = admin || p.upload
    val download get() = admin || p.download
    val ereader get() = admin || p.createEreader
}

val User.access get() = Access(type, permissions)

// ---- JSON editing: forms read and write server objects by dotted path.

fun JsonElement?.at(path: String): JsonElement? =
    path.split('.').fold(this) { node, key -> (node as? JsonObject)?.get(key) }?.takeUnless { it is JsonNull }

fun JsonElement?.text(path: String = ""): String = when (val v = if (path.isEmpty()) this else at(path)) {
    is JsonPrimitive -> v.contentOrNull.orEmpty()
    else -> ""
}
fun JsonElement?.bool(path: String) = text(path) == "true"
fun JsonElement?.long(path: String) = text(path).toDoubleOrNull()?.toLong() ?: 0L
fun JsonElement?.double(path: String) = text(path).toDoubleOrNull() ?: 0.0
fun JsonElement?.array(path: String = ""): List<JsonElement> = ((if (path.isEmpty()) this else at(path)) as? JsonArray).orEmpty()
fun JsonElement?.objects(path: String = ""): List<JsonObject> = array(path).filterIsInstance<JsonObject>()
fun JsonElement?.strings(path: String): List<String> = array(path).mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

fun JsonObject.with(path: String, value: JsonElement): JsonObject {
    val key = path.substringBefore('.')
    val rest = path.substringAfter('.', "")
    val child = if (rest.isEmpty()) value else (this[key] as? JsonObject ?: JsonObject(emptyMap())).with(rest, value)
    return JsonObject(this + (key to child))
}

/** Only what changed, keeping nesting, so saving never overwrites fields the user did not touch. */
fun changes(before: JsonObject, after: JsonObject): JsonObject = JsonObject(buildMap {
    after.forEach { (key, new) ->
        val old = before[key]
        if (old == new) return@forEach
        if (old is JsonObject && new is JsonObject) changes(old, new).takeIf { it.isNotEmpty() }?.let { put(key, it) }
        else put(key, new)
    }
})

/** [edits] (as made by [changes]) laid over a freshly loaded object, so a reload keeps what was typed. */
fun overlay(base: JsonObject, edits: JsonObject): JsonObject = JsonObject(base + edits.mapValues { (key, new) ->
    val old = base[key]
    if (old is JsonObject && new is JsonObject) overlay(old, new) else new
})

/** Existing values to offer while typing: those starting with [typed] first, then those containing it. */
fun suggest(all: Collection<String>, typed: String, chosen: Collection<String> = emptyList(), limit: Int = 6): List<String> {
    val query = typed.trim()
    val taken = chosen.map { it.trim().lowercase() }.toSet()
    val (starts, rest) = all.filter { it.isNotBlank() && it.lowercase() !in taken && !it.equals(query, ignoreCase = true) && it.contains(query, ignoreCase = true) }
        .distinctBy { it.lowercase() }.sortedBy { it.lowercase() }.partition { it.startsWith(query, ignoreCase = true) }
    return (starts + rest).take(limit)
}

fun splitList(text: String): List<String> = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

/** "Name #2, Other" and back, for the series input. */
fun seriesToText(series: List<JsonObject>) = series.joinToString(", ") { s ->
    s.text("name") + s.text("sequence").let { if (it.isEmpty()) "" else " #$it" }
}
fun seriesFromText(text: String): JsonArray = JsonArray(splitList(text).map { entry ->
    val hash = entry.lastIndexOf(" #")
    buildJsonObject {
        put("name", if (hash < 0) entry else entry.take(hash).trim())
        put("sequence", if (hash < 0) null else entry.substring(hash + 2).trim())
    }
})
fun named(text: String): JsonArray = JsonArray(splitList(text).map { buildJsonObject { put("name", it) } })

// ---- chapter editor

data class EditChapter(val title: String, val start: Double, val locked: Boolean = false)

object Chapters {
    fun sorted(list: List<EditChapter>) = list.sortedBy { it.start }

    fun shift(list: List<EditChapter>, seconds: Double, duration: Double): List<EditChapter> = list.mapIndexed { i, c ->
        if (c.locked || i == 0) c else c.copy(start = (c.start + seconds).coerceIn(0.0, duration))
    }

    fun nudge(list: List<EditChapter>, index: Int, seconds: Double, duration: Double) =
        list.mapIndexed { i, c -> if (i == index && !c.locked) c.copy(start = (c.start + seconds).coerceIn(0.0, duration)) else c }

    fun insertAfter(list: List<EditChapter>, index: Int, duration: Double): List<EditChapter> {
        val start = list.getOrNull(index)?.start ?: 0.0
        val next = list.getOrNull(index + 1)?.start ?: duration
        return list.toMutableList().apply { add((index + 1).coerceAtMost(size), EditChapter("Chapter ${index + 2}", (start + next) / 2)) }
    }

    fun fromTracks(titles: List<Pair<String, Double>>): List<EditChapter> {
        var at = 0.0
        return titles.map { (name, length) -> EditChapter(name.substringBeforeLast('.'), at).also { at += length } }
    }

    /** "Part 3" with count 2 gives Part 3, Part 4; zero padding is kept. A title without a number gets 1, 2, ... */
    fun bulk(pattern: String, count: Int): List<String> {
        val match = Regex("\\d+").findAll(pattern).lastOrNull()
            ?: return (1..count).map { "${pattern.trim()} $it" }
        val width = match.value.length.takeIf { match.value.startsWith('0') } ?: 0
        return (0 until count).map { i -> pattern.replaceRange(match.range, (match.value.toInt() + i).toString().padStart(width, '0')) }
    }

    fun removeBranding(list: List<EditChapter>, introSec: Double, outroSec: Double, duration: Double) =
        list.mapIndexed { i, c -> if (i == 0) c else c.copy(start = (c.start - introSec).coerceIn(0.0, (duration - outroSec).coerceAtLeast(0.0))) }

    /** Keeps the times and takes titles from another source, position by position. */
    fun mapTitles(list: List<EditChapter>, titles: List<String>) =
        list.mapIndexed { i, c -> titles.getOrNull(i)?.takeIf { !c.locked }?.let { c.copy(title = it) } ?: c }

    fun errors(list: List<EditChapter>, duration: Double): Map<Int, String> = buildMap {
        list.forEachIndexed { i, c ->
            val problem = when {
                c.title.isBlank() -> "Title is empty"
                i == 0 && c.start != 0.0 -> "First chapter must start at 0"
                i > 0 && c.start <= list[i - 1].start -> "Must start after the previous chapter"
                c.start >= duration -> "Starts after the end of the book"
                else -> null
            }
            if (problem != null) put(i, problem)
        }
    }

    /** The server wants an end for each chapter: the next start, or the end of the book. */
    fun payload(list: List<EditChapter>, duration: Double): JsonObject = buildJsonObject {
        put("chapters", JsonArray(list.mapIndexed { i, c ->
            buildJsonObject { put("id", i); put("start", c.start); put("end", list.getOrNull(i + 1)?.start ?: duration); put("title", c.title.trim()) }
        }))
    }
}

/** Accepts "90", "1:30" or "0:01:30.5". */
fun parseTime(text: String): Double? {
    val parts = text.trim().split(':')
    if (parts.size > 3) return null
    return parts.fold(0.0) { total, part -> total * 60 + (part.toDoubleOrNull()?.takeIf { it >= 0 } ?: return null) }
}
fun formatTime(seconds: Double): String {
    val whole = seconds.toLong()
    val fraction = Math.round((seconds - whole) * 10).coerceIn(0, 9)
    return "%d:%02d:%02d".format(whole / 3600, whole / 60 % 60, whole % 60) + if (fraction > 0) ".$fraction" else ""
}

// ---- cron

object Cron {
    val presets = listOf("Every hour" to "0 * * * *", "Every 6 hours" to "0 */6 * * *", "Every day at 01:00" to "0 1 * * *",
        "Every Monday at 01:00" to "0 1 * * 1", "Every month on the 1st" to "0 1 1 * *")
    private val ranges = listOf(0..59, 0..23, 1..31, 1..12, 0..7)

    fun isValid(expression: String): Boolean {
        val fields = expression.trim().split(Regex("\\s+"))
        return fields.size == 5 && fields.zip(ranges).all { (field, range) ->
            field.split(',').all { part ->
                val body = part.substringBefore('/')
                val step = if ('/' in part) part.substringAfter('/').toIntOrNull()?.takeIf { it > 0 } != null else true
                step && (body == "*" || body.split('-').let { ends -> ends.size <= 2 && ends.all { it.toIntOrNull()?.let { n -> n in range } == true } })
            }
        }
    }
}

// ---- play queue

data class QueueEntry(val itemId: String, val episodeId: String?, val title: String)

object Queue {
    private fun same(a: QueueEntry, b: QueueEntry) = a.itemId == b.itemId && a.episodeId == b.episodeId
    fun add(queue: List<QueueEntry>, entry: QueueEntry) = if (queue.any { same(it, entry) }) queue else queue + entry
    fun playNext(queue: List<QueueEntry>, entry: QueueEntry) = listOf(entry) + queue.filterNot { same(it, entry) }
    fun remove(queue: List<QueueEntry>, entry: QueueEntry) = queue.filterNot { same(it, entry) }
    fun move(queue: List<QueueEntry>, from: Int, to: Int): List<QueueEntry> =
        if (from !in queue.indices || to !in queue.indices) queue else queue.toMutableList().apply { add(to, removeAt(from)) }
}

// ---- upload

data class UploadGuess(val title: String, val author: String?, val series: String?)

/** Folder layout the server expects: Author/Series/Title, Author/Title or just Title. */
fun guessFromPath(path: String): UploadGuess {
    val parts = path.trim('/').split('/').filter { it.isNotBlank() }
    return when {
        parts.size >= 3 -> UploadGuess(parts.last(), parts[parts.size - 3], parts[parts.size - 2])
        parts.size == 2 -> UploadGuess(parts[1], parts[0], null)
        else -> parts.firstOrNull().orEmpty().split(" - ", limit = 2).let {
            if (it.size == 2) UploadGuess(it[1].trim(), it[0].trim(), null) else UploadGuess(it[0], null, null)
        }
    }
}

/** A share slug the server and a URL will both accept. */
fun slugify(text: String): String = text.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').toString()

/** Moves one element, used for reordering libraries, playlists, collections and tracks. */
fun <T> List<T>.moved(from: Int, by: Int): List<T> =
    if (from !in indices || from + by !in indices) this else toMutableList().apply { add(from + by, removeAt(from)) }
