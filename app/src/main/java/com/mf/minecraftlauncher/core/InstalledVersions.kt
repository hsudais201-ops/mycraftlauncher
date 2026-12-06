package com.mf.minecraftlauncher.core

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** One version that has been downloaded. [hasWorlds] is true when it has an instance folder (worlds, options, screenshots). */
data class InstalledVersion(val id: String, val hasGameJar: Boolean, val hasWorlds: Boolean)

data class RemoveResult(val removedEntries: Int, val instanceKept: Boolean)

/** Lists and removes downloaded versions. Removing a version never touches its instance folder, so worlds survive. */
object InstalledVersions {
    /** Versions with a version file, newest-looking first (1.21.4 before 1.9, 24w14a before 1.9). Odd folder names are skipped. */
    fun list(gameRoot: File): List<InstalledVersion> {
        val dirs = File(gameRoot, "versions").listFiles() ?: return emptyList()
        val result = ArrayList<InstalledVersion>()
        for (dir in dirs) {
            val id = dir.name
            if (!VersionIds.isValid(id) || !dir.isDirectory) continue
            if (!File(dir, "$id.json").isFile) continue
            result += InstalledVersion(id, File(dir, "$id.jar").isFile, File(File(gameRoot, "instances"), id).isDirectory)
        }
        return result.sortedWith(Comparator { a, b -> naturalCompare(b.id, a.id) })
    }

    /**
     * Deletes the version's folder (its version file and game jar). Libraries and sound files are shared between versions
     * and stay; the instance folder with worlds stays. A symbolic link in the way is removed, never followed.
     * @throws IllegalArgumentException for an id that is not a valid version id
     */
    fun remove(gameRoot: File, id: String): RemoveResult {
        require(VersionIds.isValid(id)) { "Not a valid version id" }
        val dir = File(File(gameRoot, "versions"), id)
        val instance = File(File(gameRoot, "instances"), id)
        val path = dir.toPath()
        var count = 0
        if (Files.isSymbolicLink(path)) {
            Files.delete(path)
            count = 1
        } else if (Files.isDirectory(path)) {
            Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.delete(file)
                    count++
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                    if (exc is NoSuchFileException) return FileVisitResult.CONTINUE
                    throw exc
                }

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    Files.delete(dir)
                    count++
                    return FileVisitResult.CONTINUE
                }
            })
        }
        return RemoveResult(count, instance.isDirectory)
    }

    /** Compares by digit groups so that 1.10 is after 1.9 and 24w14a is after 24w09a. */
    internal fun naturalCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var ei = i
                while (ei < a.length && a[ei].isDigit()) ei++
                var ej = j
                while (ej < b.length && b[ej].isDigit()) ej++
                val na = a.substring(i, ei).trimStart('0')
                val nb = b.substring(j, ej).trimStart('0')
                if (na.length != nb.length) return na.length.compareTo(nb.length)
                val c = na.compareTo(nb)
                if (c != 0) return c
                i = ei
                j = ej
            } else {
                if (ca != cb) return ca.compareTo(cb)
                i++
                j++
            }
        }
        return (a.length - i).compareTo(b.length - j)
    }
}
