package com.mf.minecraftlauncher.core

import java.io.File
import java.io.IOException

/** What the launcher knows about a game start: which process runs it, which version, since when. */
data class RunMark(val pid: Int, val versionId: String, val startedMs: Long)

/** What [RunMarker.check] concluded when the launcher screen comes back. */
sealed class RunOutcome {
    /** No game was started, or it reported its end properly. */
    object NothingToReport : RunOutcome() {
        override fun toString() = "NothingToReport"
    }

    /** The game process is alive. */
    data class StillRunning(val mark: RunMark) : RunOutcome()

    /**
     * The game was started but its process is gone and it never reported an end: the system stopped it (typically a phone
     * that ran out of memory while the game was in the background) or it crashed so hard that nothing could be reported.
     */
    data class Vanished(val mark: RunMark) : RunOutcome()
}

/**
 * A tiny file the game process writes when it starts and the launcher process removes when the game reports its end.
 * The game runs in its own process inside the same app, and when Android kills that process nobody is left to say so; a
 * marker that is still there, with a process that is not, is how the launcher learns about it.
 *
 * The file has three `key=value` lines. Anything else in it is treated as no marker at all.
 */
class RunMarker(private val file: File) {
    fun begin(mark: RunMark) {
        require(mark.pid > 0) { "pid must be positive" }
        require(VersionIds.isValid(mark.versionId)) { "Not a valid version id" }
        require(mark.startedMs >= 0) { "start time must not be negative" }
        file.absoluteFile.parentFile?.mkdirs()
        val temp = File(file.absoluteFile.parentFile, file.name + ".tmp")
        temp.writeText(KeyValueText.format(listOf("pid" to mark.pid.toString(), "version" to mark.versionId, "started" to mark.startedMs.toString())))
        if (!temp.renameTo(file)) {
            temp.delete()
            throw IOException("Could not write ${file.name}")
        }
    }

    /** The game reported its end (or the launcher has dealt with a vanished game). */
    fun end() {
        file.delete()
    }

    /** The marker, or null when there is none or it is not well formed. */
    fun read(): RunMark? {
        val text = try {
            if (!file.isFile || file.length() > 1024) return null
            file.readText()
        } catch (e: IOException) {
            return null
        }
        val values = KeyValueText.parse(text, setOf("pid", "version", "started")) ?: return null
        val pid = values.getValue("pid").toIntOrNull() ?: return null
        val started = values.getValue("started").toLongOrNull() ?: return null
        val version = values.getValue("version")
        if (pid <= 0 || started < 0 || !VersionIds.isValid(version)) return null
        return RunMark(pid, version, started)
    }

    /**
     * Looks at the marker. [isGameProcess] answers whether the process with that number is (still) the game's own process
     * (the number alone is not enough: the system reuses numbers). A marker nobody can read is removed.
     */
    fun check(isGameProcess: (Int) -> Boolean): RunOutcome {
        if (!file.exists()) return RunOutcome.NothingToReport
        val mark = read()
        if (mark == null) {
            end()
            return RunOutcome.NothingToReport
        }
        return if (isGameProcess(mark.pid)) RunOutcome.StillRunning(mark) else RunOutcome.Vanished(mark)
    }
}
