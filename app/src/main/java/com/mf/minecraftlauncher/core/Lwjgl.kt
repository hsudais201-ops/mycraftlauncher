package com.mf.minecraftlauncher.core

import java.io.File

/**
 * Chooses which of the engine's LWJGL builds a Minecraft version gets. The engine ships LWJGL 3.3.3 and 3.4.1; games
 * from the LWJGL 2 era (up to 1.12) run through a bridge layer (`lwjgl-lwjglx.jar`) on top of 3.3.3.
 */
object Lwjgl {
    /**
     * The LWJGL version the game's own library list asks for, as digits without dots (3.3.3 → 333, 2.9.4 → 294),
     * or 0 when it cannot be told.
     */
    fun detect(version: VersionMetadata): Int {
        for (library in version.libraries) {
            val prefix = when {
                library.rawName.startsWith("org.lwjgl.lwjgl:lwjgl:") -> "org.lwjgl.lwjgl:lwjgl:"
                library.rawName.startsWith("org.lwjgl:lwjgl:") -> "org.lwjgl:lwjgl:"
                else -> continue
            }
            val digits = library.rawName.substring(prefix.length)
                .takeWhile { it.isDigit() || it == '.' }
                .filter { it != '.' }
                .toIntOrNull()
            if (digits != null && digits in 200..999) return digits
        }
        return 0
    }

    /** Folder name of the engine's LWJGL build for [lwjglVersion]. */
    fun versionDir(lwjglVersion: Int): String = if (lwjglVersion >= 341) "3.4.1" else "3.3.3"

    fun isLwjgl2(lwjglVersion: Int): Boolean = lwjglVersion in 1..299

    /**
     * The jars of the chosen build in the order the game needs them: core first, the merged modules next, the rest,
     * and the LWJGL 2 bridge last (only for LWJGL 2 games).
     */
    fun classpath(jars: List<File>, lwjglVersion: Int): List<File> {
        val dir = versionDir(lwjglVersion)
        val legacy = isLwjgl2(lwjglVersion)
        fun rank(name: String): Int = when (name) {
            "lwjgl.jar" -> 0
            "lwjgl-$dir-merged-modules.jar" -> 1
            "lwjgl-lwjglx.jar" -> 3
            else -> 2
        }
        return jars.filter { it.name.endsWith(".jar") && (legacy || it.name != "lwjgl-lwjglx.jar") }
            .sortedWith(compareBy({ rank(it.name) }, { it.name }))
    }
}
