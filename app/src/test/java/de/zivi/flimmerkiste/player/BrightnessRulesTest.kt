package de.zivi.flimmerkiste.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrightnessRulesTest {
    @Test
    fun `der Regler wird nie ganz schwarz und nie heller als erlaubt`() {
        assertEquals(BrightnessRules.MIN_SCREEN, BrightnessRules.toScreen(0f), 0.0001f)
        assertEquals(1f, BrightnessRules.toScreen(1f), 0.0001f)
        assertEquals(BrightnessRules.MIN_SCREEN, BrightnessRules.toScreen(-3f), 0.0001f)
        assertEquals(1f, BrightnessRules.toScreen(7f), 0.0001f)
    }

    @Test
    fun `hin und zurück ergibt dieselbe Stelle`() {
        for (step in 0..20) {
            val level = step / 20f
            assertEquals(level, BrightnessRules.toLevel(BrightnessRules.toScreen(level)), 0.001f)
        }
    }

    @Test
    fun `dunkle Stufen sind feiner als helle`() {
        val dark = BrightnessRules.toScreen(0.2f) - BrightnessRules.toScreen(0.1f)
        val bright = BrightnessRules.toScreen(1f) - BrightnessRules.toScreen(0.9f)
        assertTrue(dark < bright / 3)
    }

    @Test
    fun `die Einstellung des Handys passt immer auf den Regler`() {
        assertEquals(0f, BrightnessRules.levelOfSetting(0), 0.0001f)
        assertEquals(1f, BrightnessRules.levelOfSetting(255), 0.0001f)
        // Manche Geräte zählen bis 2047 oder 4095.
        assertEquals(1f, BrightnessRules.levelOfSetting(4095), 0.0001f)
        assertEquals(0f, BrightnessRules.levelOfSetting(-1), 0.0001f)
    }
}
