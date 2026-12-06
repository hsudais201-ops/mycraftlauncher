package com.mf.minecraftlauncher.core

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** Reads the end of a log and says in a sentence what an end of the game probably means. */
object LogTail {
    /**
     * The last [maxLines] lines of [file], reading at most the last [maxBytes] bytes. Control characters (a game may write
     * colour codes) are replaced by `?` except for line breaks and tabs. A missing or unreadable file gives an empty text.
     */
    fun read(file: File, maxBytes: Int = 64 * 1024, maxLines: Int = 200): String {
        require(maxBytes > 0 && maxLines > 0) { "limits must be positive" }
        val bytes: ByteArray
        var cut = false
        try {
            if (!file.isFile) return ""
            RandomAccessFile(file, "r").use { f ->
                val length = f.length()
                val start = if (length > maxBytes) length - maxBytes else 0L
                cut = start > 0
                f.seek(start)
                val buffer = ByteArray((length - start).toInt())
                f.readFully(buffer)
                bytes = buffer
            }
        } catch (e: IOException) {
            return ""
        }
        var text = String(bytes, Charsets.UTF_8)
        if (cut) {
            // the first line is probably cut in the middle
            val newline = text.indexOf('\n')
            text = if (newline < 0) "" else text.substring(newline + 1)
        }
        val lines = text.replace("\r\n", "\n").split('\n').let { if (it.isNotEmpty() && it.last().isEmpty()) it.dropLast(1) else it }
        val last = if (lines.size > maxLines) lines.subList(lines.size - maxLines, lines.size) else lines
        return last.joinToString("\n") { line -> line.map { c -> if (c.isISOControl() && c != '\t') '?' else c }.joinToString("") }
    }

    /**
     * One or two sentences for the player. [isSignal] is true when [exitCode] is the number of a signal that stopped the
     * game process rather than the number the game passed to `exit`.
     */
    fun explain(exitCode: Int, isSignal: Boolean, tail: String): String {
        if (isSignal) {
            return when (exitCode) {
                9 -> "The system stopped the game (signal 9). This usually means the phone ran out of memory; close other apps " +
                    "and lower the memory setting or the render distance."
                11 -> "The game crashed inside native code (signal 11). The end of the log may say more."
                6 -> "The game aborted itself (signal 6). The end of the log may say why."
                else -> "The game process was stopped by signal $exitCode."
            }
        }
        // a game can log a problem it recovered from and still end normally
        if (exitCode == 0) return "The game closed normally."
        if (tail.contains("java.lang.OutOfMemoryError")) {
            return "The game ran out of memory. Lower the render distance in the game's video settings and close other apps."
        }
        if (tail.contains("Could not create the Java Virtual Machine") || tail.contains("Error occurred during initialization of VM") ||
            tail.contains("Could not reserve enough space")
        ) {
            return "Java could not start. The memory setting may be too high for this phone; lower it in Settings."
        }
        if (tail.contains("UnsatisfiedLinkError")) {
            return "A native library the game needs could not be loaded. The end of the log names it."
        }
        return "The game stopped with exit code $exitCode. The end of the log may say why."
    }
}
