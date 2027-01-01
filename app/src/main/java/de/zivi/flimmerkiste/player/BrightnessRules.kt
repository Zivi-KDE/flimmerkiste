package de.zivi.flimmerkiste.player

import kotlin.math.sqrt

/**
 * Rechnet zwischen dem Regler im Player (0 bis 1) und der Helligkeit des Fensters um.
 *
 * Das Auge unterscheidet dunkle Stufen viel feiner als helle. Deshalb steigt die Helligkeit quadratisch, sonst
 * säße alles Brauchbare für abends im untersten Zehntel.
 */
object BrightnessRules {
    /** Ganz dunkel, aber nie schwarz. Sonst wäre der Regler nicht mehr zu sehen. */
    const val MIN_SCREEN = 0.01f

    private const val MAX_SETTING = 255f

    fun toScreen(level: Float): Float {
        val safe = level.coerceIn(0f, 1f)
        return MIN_SCREEN + (1f - MIN_SCREEN) * safe * safe
    }

    fun toLevel(screen: Float): Float = sqrt(((screen - MIN_SCREEN) / (1f - MIN_SCREEN)).coerceIn(0f, 1f))

    /** @param setting Wert aus den Android-Einstellungen, üblich sind 0 bis 255. Manche Geräte gehen darüber hinaus. */
    fun levelOfSetting(setting: Int): Float = toLevel(setting / MAX_SETTING)
}
