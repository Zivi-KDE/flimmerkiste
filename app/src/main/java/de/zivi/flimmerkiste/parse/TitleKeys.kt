package de.zivi.flimmerkiste.parse

import java.text.Normalizer
import java.util.Locale

/** Vereinheitlicht Titel, damit sie sich vergleichen, gruppieren und durchsuchen lassen. */
object TitleKeys {
    private val marks = Regex("\\p{M}+")

    fun normalize(text: String): String {
        // Manche Systeme speichern "ä" als "a" mit Zusatzzeichen. Erst zusammensetzen, dann ersetzen.
        val lower = Normalizer.normalize(text, Normalizer.Form.NFC).lowercase(Locale.ROOT)
            .replace("ä", "ae")
            .replace("ö", "oe")
            .replace("ü", "ue")
            .replace("ß", "ss")
            .replace("&", " und ")
        val plain = marks.replace(Normalizer.normalize(lower, Normalizer.Form.NFD), "")
        val result = StringBuilder(plain.length)
        for (char in plain) {
            when {
                char.isLetterOrDigit() -> result.append(char)
                // Apostrophe trennen keine Wörter.
                char == '\'' || char == '\u2019' -> Unit
                result.isNotEmpty() && result.last() != ' ' -> result.append(' ')
            }
        }
        return result.toString().trim()
    }
}
