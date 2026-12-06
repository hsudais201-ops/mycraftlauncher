package com.mf.minecraftlauncher.core

/**
 * The one rule for what may be called a game version: Mojang's ids ("1.21.4", "26.3", "24w14a", "1.20.1-forge-47.2.0"),
 * the names loaders give their versions, and nothing else. Ids end up in file names, so `.` and `..` are refused too.
 */
object VersionIds {
    private val PATTERN = Regex("^[A-Za-z0-9._+\\-]{1,100}$")

    fun isValid(id: String): Boolean = PATTERN.matches(id) && id != "." && id != ".."
}
