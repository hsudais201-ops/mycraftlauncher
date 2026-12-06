package com.mf.minecraftlauncher.core

import java.io.File
import java.io.IOException

/** How a game ended: [isSignal] says that [exitCode] is the number of the signal that stopped it. */
data class ExitInfo(val versionId: String, val exitCode: Int, val isSignal: Boolean, val atMs: Long)

/**
 * The note the game process leaves for the launcher screen when the game ends. The game process is stopped right after
 * it reports its end, so the note is a file (the launcher screen reads it, once, when it comes back to the front) and
 * not a message that could be lost.
 */
class ExitReport(private val file: File) {
    fun write(info: ExitInfo) {
        require(VersionIds.isValid(info.versionId)) { "Not a valid version id" }
        require(info.atMs >= 0) { "time must not be negative" }
        file.absoluteFile.parentFile?.mkdirs()
        val temp = File(file.absoluteFile.parentFile, file.name + ".tmp")
        temp.writeText(
            KeyValueText.format(
                listOf(
                    "version" to info.versionId,
                    "exit" to info.exitCode.toString(),
                    "signal" to info.isSignal.toString(),
                    "at" to info.atMs.toString()
                )
            )
        )
        if (!temp.renameTo(file)) {
            temp.delete()
            throw IOException("Could not write ${file.name}")
        }
    }

    /** Reads the note and removes it. Null when there is none or it is not well formed (it is removed in that case too). */
    fun take(): ExitInfo? {
        if (!file.exists()) return null
        val info = parse()
        file.delete()
        return info
    }

    private fun parse(): ExitInfo? {
        val text = try {
            if (!file.isFile || file.length() > 1024) return null
            file.readText()
        } catch (e: IOException) {
            return null
        }
        val values = KeyValueText.parse(text, setOf("version", "exit", "signal", "at")) ?: return null
        val version = values.getValue("version")
        val code = values.getValue("exit").toIntOrNull() ?: return null
        val signal = when (values.getValue("signal")) {
            "true" -> true
            "false" -> false
            else -> return null
        }
        val at = values.getValue("at").toLongOrNull() ?: return null
        if (!VersionIds.isValid(version) || at < 0) return null
        return ExitInfo(version, code, signal, at)
    }
}
