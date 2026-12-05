package org.abs.model

/** Translations in the upstream JSON key/value format, with English and then a literal as fallbacks. */
class Translations(
    private val primary: Map<String, String>,
    private val english: Map<String, String>,
    private val phrases: Map<String, String> = emptyMap(),
) {
    /** Translates a fixed English phrase used in the interface; unknown phrases are returned as they are. */
    fun phrase(english: String, vararg args: Any): String {
        var out = phrases[english]?.ifEmpty { null } ?: english
        args.forEachIndexed { i, a -> out = out.replace("{$i}", a.toString()) }
        return out
    }

    fun get(key: String, default: String, vararg args: Any): String {
        var out = primary[key]?.ifEmpty { null } ?: english[key] ?: default
        args.forEachIndexed { i, a -> out = out.replace("{$i}", a.toString()) }
        return out
    }

    companion object {
        /** Picks the best available locale file for a language tag such as "pt-BR". */
        fun fileFor(tag: String, available: Collection<String>): String {
            val wanted = tag.lowercase()
            val language = wanted.substringBefore('-')
            return available.firstOrNull { it.lowercase().replace('_', '-') == wanted }
                ?: available.firstOrNull { it.lowercase() == language }
                ?: available.firstOrNull { it.lowercase().substringBefore('-') == language }
                ?: "en-us"
        }
    }
}
