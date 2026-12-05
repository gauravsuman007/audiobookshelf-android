package org.abs.model

/** The next [count] unfinished books after [currentId], in series order. */
fun nextInSeries(books: List<Pair<String, String?>>, currentId: String, count: Int, finished: (String) -> Boolean): List<String> {
    if (count <= 0) return emptyList()
    val ordered = sortBySequence(books, false) { it.second }.map { it.first }
    val at = ordered.indexOf(currentId)
    return if (at < 0) emptyList() else ordered.drop(at + 1).filterNot(finished).take(count)
}

private val AUDIO = setOf("mp3", "m4a", "m4b", "aac", "ogg", "oga", "opus", "flac", "wav", "mp4", "webma", "mka")
private val EBOOK = setOf("epub", "pdf", "mobi", "azw3", "cbz", "cbr")
private val IMAGE = setOf("jpg", "jpeg", "png", "webp")

data class ScannedFolder(val name: String, val audio: List<String>, val ebook: String?, val cover: String?)

/** Sorts a folder's file names into a book, or null when there is nothing to play or read. */
fun scanFolder(folderName: String, files: List<String>): ScannedFolder? {
    fun ext(f: String) = f.substringAfterLast('.', "").lowercase()
    val audio = files.filter { ext(it) in AUDIO }.sortedWith(NaturalOrder)
    val ebook = files.firstOrNull { ext(it) in EBOOK }
    if (audio.isEmpty() && ebook == null) return null
    val images = files.filter { ext(it) in IMAGE }
    return ScannedFolder(folderName, audio, ebook, images.firstOrNull { it.startsWith("cover", true) } ?: images.firstOrNull())
}

/** "2.mp3" before "10.mp3". */
object NaturalOrder : Comparator<String> {
    private val parts = Regex("\\d+|\\D+")
    override fun compare(a: String, b: String): Int {
        val x = parts.findAll(a.lowercase()).map { it.value }.toList()
        val y = parts.findAll(b.lowercase()).map { it.value }.toList()
        for (i in 0 until minOf(x.size, y.size)) {
            val c = if (x[i][0].isDigit() && y[i][0].isDigit()) x[i].toBigInteger().compareTo(y[i].toBigInteger()) else x[i].compareTo(y[i])
            if (c != 0) return c
        }
        return x.size - y.size
    }
}

/** Only an exact title (ignoring case, punctuation and a leading sequence number) links to a server item. */
fun matchByTitle(folderName: String, candidates: List<Pair<String, String>>): String? {
    fun key(s: String) = s.replace(Regex("^\\s*\\d+(\\.\\d+)?\\s*[-.]\\s+"), "").lowercase().filter(Char::isLetterOrDigit)
    val wanted = key(folderName)
    if (wanted.isEmpty()) return null
    return candidates.filter { key(it.second) == wanted }.singleOrNull()?.first
}

const val LOCAL_ONLY_PREFIX = "local-"
fun isLocalOnly(itemId: String) = itemId.startsWith(LOCAL_ONLY_PREFIX)
