package de.zivi.flimmerkiste.player

import de.zivi.flimmerkiste.player.ForcedTextRules.Text
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ForcedTextRulesTest {
    private val german = Text("de", isForcedFile = true)
    private val english = Text("en", isForcedFile = true)
    private val plain = Text("de", isForcedFile = false)

    private fun pick(audio: String?, vararg texts: Text, byHand: Boolean = false): Int? =
        ForcedTextRules.pick(audio, texts.toList(), byHand)

    @Test
    fun `ohne Sprache der Tonspur starten erzwungene Untertitel`() {
        assertEquals(0, pick(null, german))
        assertEquals(0, pick("und", german))
        assertEquals(0, pick("", german))
        assertEquals(1, pick(null, plain, german))
    }

    @Test
    fun `deutsche gehen vor`() {
        assertEquals(1, pick(null, english, german))
        assertEquals(0, pick(null, german, english))
        assertEquals(1, pick(null, english, Text("de-AT", isForcedFile = true)))
        assertEquals(0, pick(null, english, Text(null, isForcedFile = true)))
    }

    @Test
    fun `nennt die Tonspur eine Sprache, entscheidet der Player`() {
        assertNull(pick("en", german))
        assertNull(pick("de", german))
    }

    @Test
    fun `eine Wahl von Hand geht vor`() {
        assertNull(pick(null, german, byHand = true))
        assertNull(pick(null, plain.copy(isSelected = true), german))
    }

    @Test
    fun `andere Untertitel starten nicht von selbst`() {
        assertNull(pick(null))
        assertNull(pick(null, plain))
        assertNull(pick(null, german.copy(isSupported = false)))
    }
}
