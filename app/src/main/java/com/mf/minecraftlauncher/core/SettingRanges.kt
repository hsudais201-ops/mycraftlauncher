package com.mf.minecraftlauncher.core

import kotlin.math.max
import kotlin.math.min

/** The limits and defaults of the settings that are numbers, and what they mean for the game window. */
object SettingRanges {
    const val RESOLUTION_MIN = 30
    const val RESOLUTION_MAX = 100
    const val RESOLUTION_DEFAULT = 70

    const val SENSITIVITY_MIN = 25
    const val SENSITIVITY_MAX = 300
    const val SENSITIVITY_DEFAULT = 100

    fun resolution(percent: Int): Int = percent.coerceIn(RESOLUTION_MIN, RESOLUTION_MAX)

    fun sensitivity(percent: Int): Int = percent.coerceIn(SENSITIVITY_MIN, SENSITIVITY_MAX)

    /**
     * The size, in pixels, of the window the game draws into: the screen's size (always landscape, whichever way the
     * phone reports it) at [resolutionPercent] percent, with both numbers even and at least 2.
     */
    fun windowSize(screenWidth: Int, screenHeight: Int, resolutionPercent: Int): Pair<Int, Int> {
        val longSide = max(screenWidth, screenHeight).coerceAtLeast(2).toLong()
        val shortSide = min(screenWidth, screenHeight).coerceAtLeast(2).toLong()
        val percent = resolution(resolutionPercent)
        fun scaled(side: Long): Int = ((side * percent / 100).toInt() and 1.inv()).coerceAtLeast(2)
        return scaled(longSide) to scaled(shortSide)
    }
}
