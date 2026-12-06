package com.mf.minecraftlauncher.core

/**
 * How much memory the game may get. The game, the Java VM, the graphics layer and Android itself share the phone's
 * memory, so the game gets a limited share: the figures are rules of thumb, not measurements, and the player may lower
 * (or raise, up to [maxMb]) the value.
 */
object RamPolicy {
    private const val STEP = 64
    private const val DEFAULT_FLOOR = 512
    private const val DEFAULT_CEILING = 3072

    private fun down(value: Int): Int = value / STEP * STEP

    /** The most the game may be given on a phone with [totalMb] of memory: 60 percent. */
    fun maxMb(totalMb: Int): Int = maxOf(EngineCommand.MIN_RAM_MB, down(totalMb.coerceAtLeast(0) * 6 / 10))

    /** What a new player gets: 40 percent, between 512 MB and 3 GB, never more than [maxMb]. */
    fun defaultMb(totalMb: Int): Int =
        minOf(maxMb(totalMb), down(totalMb.coerceAtLeast(0) * 4 / 10).coerceIn(DEFAULT_FLOOR, DEFAULT_CEILING))

    /** A requested amount brought into the range this phone can give. */
    fun clamp(requestedMb: Int, totalMb: Int): Int = requestedMb.coerceIn(EngineCommand.MIN_RAM_MB, maxMb(totalMb))
}
