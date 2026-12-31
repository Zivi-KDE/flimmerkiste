package de.zivi.flimmerkiste.data

import java.util.Locale

/** Ordnet Untertiteldateien den Videos im selben Ordner zu. */
object SubtitleMatcher {
    data class Info(val language: String?, val forced: Boolean)

    private val languages = mapOf(
        "de" to "de", "ger" to "de", "deu" to "de", "german" to "de", "deutsch" to "de",
        "en" to "en", "eng" to "en", "english" to "en", "englisch" to "en",
        "fr" to "fr", "fre" to "fr", "fra" to "fr", "french" to "fr",
        "es" to "es", "spa" to "es", "spanish" to "es",
        "it" to "it", "ita" to "it", "italian" to "it",
        "tr" to "tr", "tur" to "tr", "pl" to "pl", "pol" to "pl",
        "nl" to "nl", "dut" to "nl", "nld" to "nl", "ru" to "ru", "rus" to "ru",
        "ja" to "ja", "jpn" to "ja",
    )
    private val separators = charArrayOf('.', '-', '_', ' ', '(', ')', '[', ']')

    /**
     * Liefert zu jedem Untertitel den Namen des passenden Videos. Passen mehrere, gewinnt der längste
     * Name, damit "Film 2.srt" nicht bei "Film.mkv" landet.
     */
    fun assign(videoNames: List<String>, subtitleNames: List<String>): Map<String, String> {
        val videos = videoNames.map { it to baseName(it) }.sortedByDescending { it.second.length }
        val result = LinkedHashMap<String, String>()
        for (subtitle in subtitleNames) {
            val base = baseName(subtitle)
            val video = videos.firstOrNull { (_, videoBase) ->
                base == videoBase || (base.startsWith(videoBase) && base[videoBase.length] in separators)
            }
            if (video != null) result[subtitle] = video.first
        }
        return result
    }

    fun describe(videoName: String, subtitleName: String): Info {
        val rest = baseName(subtitleName).removePrefix(baseName(videoName))
        val words = rest.split(*separators).filter { it.isNotEmpty() }
        return Info(
            language = words.firstNotNullOfOrNull { languages[it] },
            forced = words.any { it == "forced" || it == "erzwungen" },
        )
    }

    private fun baseName(name: String): String = name.substringBeforeLast('.').lowercase(Locale.ROOT)
}
