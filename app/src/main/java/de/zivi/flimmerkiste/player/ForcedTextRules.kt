package de.zivi.flimmerkiste.player

/**
 * Wann die App erzwungene Untertitel selbst wählt. Media3 tut das nur, wenn ihre Sprache zur Tonspur passt.
 * Nennt die Tonspur keine Sprache, blieben sie sonst aus.
 */
object ForcedTextRules {

    /** @param isForcedFile ob es eine erzwungene `.srt` neben dem Video ist */
    data class Text(
        val language: String?,
        val isForcedFile: Boolean,
        val isSupported: Boolean = true,
        val isSelected: Boolean = false,
    )

    /** "und" steht in Videodateien für eine unbekannte Sprache. */
    fun isUnnamed(language: String?): Boolean = language.isNullOrBlank() || language == "und"

    /**
     * Platz des Untertitels, den die App wählen soll, sonst null. Der deutsche geht vor.
     *
     * @param audioLanguage Sprache der gewählten Tonspur
     * @param isDecidedByHand ob jemand Untertitel gewählt oder ausgeschaltet hat
     */
    fun pick(audioLanguage: String?, texts: List<Text>, isDecidedByHand: Boolean): Int? {
        if (isDecidedByHand || !isUnnamed(audioLanguage) || texts.any { it.isSelected }) return null
        val usable = texts.indices.filter { texts[it].isForcedFile && texts[it].isSupported }
        return usable.firstOrNull { isGerman(texts[it].language) } ?: usable.firstOrNull()
    }

    private fun isGerman(language: String?): Boolean = language == "de" || language?.startsWith("de-") == true
}
