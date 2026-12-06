package com.mf.minecraftlauncher.core

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Minecraft's `options.txt`: one `key:value` per line (the value may contain colons, for example a server address).
 * Lines that are not `key:value` and settings the launcher does not touch are kept exactly as they are, in their order.
 */
class OptionsFile private constructor(private val lines: MutableList<String>) {
    companion object {
        fun parse(text: String): OptionsFile {
            val lines = text.split("\r\n", "\n").toMutableList()
            // a final line break is not a line of its own
            if (lines.isNotEmpty() && lines.last().isEmpty()) lines.removeAt(lines.size - 1)
            return OptionsFile(lines)
        }

        /** The file's settings; an empty set when the file does not exist yet. */
        @Throws(IOException::class)
        fun load(file: File): OptionsFile = if (file.isFile) parse(file.readText(Charsets.UTF_8)) else OptionsFile(ArrayList())

        private fun keyOf(line: String): String? {
            val colon = line.indexOf(':')
            return if (colon > 0) line.substring(0, colon) else null
        }
    }

    /** The value of [key]; when the file names a key twice the last one counts, as it does in the game. */
    operator fun get(key: String): String? {
        for (i in lines.indices.reversed()) {
            if (keyOf(lines[i]) == key) return lines[i].substring(key.length + 1)
        }
        return null
    }

    operator fun contains(key: String): Boolean = get(key) != null

    /** Sets [key] to [value] in the place where the key already is, or at the end; double entries are merged into one. */
    operator fun set(key: String, value: String) {
        require(key.isNotEmpty() && key.none { it == ':' || it == '\n' || it == '\r' }) { "Bad option name" }
        require(value.none { it == '\n' || it == '\r' }) { "An option value cannot contain a line break" }
        val first = lines.indexOfFirst { keyOf(it) == key }
        if (first < 0) {
            lines.add("$key:$value")
            return
        }
        lines[first] = "$key:$value"
        var i = lines.size - 1
        while (i > first) {
            if (keyOf(lines[i]) == key) lines.removeAt(i)
            i--
        }
    }

    fun render(): String = if (lines.isEmpty()) "" else lines.joinToString("\n", postfix = "\n")

    /** Writes the file completely or not at all: first beside it, then moved over it. */
    @Throws(IOException::class)
    fun save(file: File) {
        val dir = file.parentFile ?: throw IOException("The options file has no folder")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Could not create ${dir.name}")
        val temp = File(dir, file.name + ".tmp")
        try {
            temp.writeText(render(), Charsets.UTF_8)
            try {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            temp.delete()
        }
    }
}

/** The settings of Minecraft that have to be right for the game to work on a phone. */
object AndroidOptions {
    /**
     * - no full-screen mode (the game window is the whole screen already, and switching modes confuses the window layer)
     * - no touch-screen mode (the launcher sends mouse events)
     * - window size = screen size
     * - before Minecraft 1.13 ([legacyKeys]) three key assignments are switched off: they clash with the key numbers the
     *   engine sends and would, for example, toggle full screen when a player presses Shift+W
     */
    fun apply(options: OptionsFile, width: Int, height: Int, legacyKeys: Boolean) {
        options["fullscreen"] = "false"
        options["touchscreen"] = "false"
        options["overrideWidth"] = width.toString()
        options["overrideHeight"] = height.toString()
        if (legacyKeys) {
            options["key_key.fullscreen"] = "0"
            options["key_key.streamStartStop"] = "0"
            options["key_key.streamPauseUnpause"] = "0"
        }
    }
}
