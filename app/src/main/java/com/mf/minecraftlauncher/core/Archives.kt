package com.mf.minecraftlauncher.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream

class TaskCancelledException : IOException("The task was cancelled")

/**
 * Protection against "zip slip" / "tar slip": names and link targets stored in an archive come from outside and may
 * try to write outside the folder they are extracted to, directly (`../`) or through a link an earlier entry planted.
 * Every check compares canonical paths, so both kinds of escape are caught.
 */
object ArchiveSafety {
    private fun inside(path: File, root: File): Boolean =
        path.path == root.path || path.path.startsWith(root.path + File.separator)

    private fun checkName(name: String) {
        if (name.isEmpty() || name.startsWith("/") || name.indexOf('\u0000') >= 0) {
            throw IOException("Illegal archive entry name: ${SafePaths.printable(name)}")
        }
    }

    /** Where a file or folder entry is written. Follows links already on disk, so a planted link cannot lead out. */
    @Throws(IOException::class)
    fun resolveEntry(root: File, name: String): File {
        checkName(name)
        val rootCanonical = root.canonicalFile
        val resolved = File(rootCanonical, name).canonicalFile
        if (!inside(resolved, rootCanonical)) {
            throw IOException("Archive entry leaves the target folder: ${SafePaths.printable(name)}")
        }
        return resolved
    }

    /** Where a link entry is created: the folder it goes into is checked, the link itself is not followed. */
    @Throws(IOException::class)
    fun resolveLinkEntry(root: File, name: String): File {
        checkName(name)
        val rootCanonical = root.canonicalFile
        val lexical = File(rootCanonical, name)
        if (lexical.name == "." || lexical.name == "..") {
            throw IOException("Illegal link name in archive: ${SafePaths.printable(name)}")
        }
        val parent = lexical.parentFile?.canonicalFile
            ?: throw IOException("Archive entry has no folder: ${SafePaths.printable(name)}")
        if (!inside(parent, rootCanonical)) {
            throw IOException("Archive entry leaves the target folder: ${SafePaths.printable(name)}")
        }
        return File(parent, lexical.name)
    }

    /** A link may point anywhere inside [root] but never outside; absolute targets are refused. */
    fun isLinkTargetSafe(root: File, linkFile: File, target: String): Boolean {
        if (target.isEmpty() || target.startsWith("/") || target.indexOf('\u0000') >= 0) return false
        return try {
            val base = linkFile.parentFile ?: return false
            inside(File(base, target).canonicalFile, root.canonicalFile)
        } catch (e: IOException) {
            false
        }
    }
}

data class ExtractResult(val files: Int, val folders: Int, val links: Int, val skipped: Int, val bytes: Long)

/**
 * Unpacks a (decompressed) tar stream. For `.tar.xz` wrap the file in `XZCompressorInputStream` first.
 *
 * @param createLink creates a symbolic link at `link` pointing to `target` (Android: `Os.symlink`)
 * @param maxEntries / [maxBytes] stop absurd archives, for example "decompression bombs"
 */
class TarExtractor(
    private val createLink: (target: String, link: File) -> Unit,
    private val maxEntries: Int = 200_000,
    private val maxBytes: Long = 4L * 1024 * 1024 * 1024
) {
    @Throws(IOException::class)
    fun extract(
        input: InputStream,
        dest: File,
        isCancelled: () -> Boolean = { false },
        onEntry: (String) -> Unit = {}
    ): ExtractResult {
        if (!dest.isDirectory && !dest.mkdirs()) throw IOException("Could not create ${dest.name}")
        var files = 0
        var folders = 0
        var links = 0
        var skipped = 0
        var bytes = 0L
        var entries = 0
        val buffer = ByteArray(64 * 1024)
        val tar = TarArchiveInputStream(input)
        while (true) {
            val entry = tar.nextTarEntry ?: break
            if (isCancelled()) throw TaskCancelledException()
            if (++entries > maxEntries) throw IOException("The archive has too many entries")
            onEntry(entry.name)
            when {
                entry.isSymbolicLink -> {
                    val target = ArchiveSafety.resolveLinkEntry(dest, entry.name)
                    if (!ArchiveSafety.isLinkTargetSafe(dest, target, entry.linkName)) {
                        throw IOException("Unsafe link in archive: ${SafePaths.printable(entry.name)}")
                    }
                    target.parentFile?.mkdirs()
                    if (target.exists() || java.nio.file.Files.isSymbolicLink(target.toPath())) target.delete()
                    createLink(entry.linkName, target)
                    links++
                }
                entry.isLink -> {
                    // hard link: tar names a file extracted earlier; make a copy of it (never an empty file)
                    val source = ArchiveSafety.resolveEntry(dest, entry.linkName)
                    val file = ArchiveSafety.resolveEntry(dest, entry.name)
                    if (source.isFile) {
                        file.parentFile?.mkdirs()
                        source.copyTo(file, overwrite = true)
                        if (source.canExecute()) file.setExecutable(true, false)
                        files++
                    } else {
                        skipped++
                    }
                }
                entry.isDirectory -> {
                    val folder = ArchiveSafety.resolveEntry(dest, entry.name)
                    if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Could not create a folder from the archive")
                    folders++
                }
                entry.isFile -> {
                    val file = ArchiveSafety.resolveEntry(dest, entry.name)
                    file.parentFile?.mkdirs()
                    FileOutputStream(file).use { out ->
                        while (true) {
                            val n = tar.read(buffer)
                            if (n < 0) break
                            bytes += n
                            if (bytes > maxBytes) throw IOException("The archive is larger than allowed")
                            out.write(buffer, 0, n)
                        }
                    }
                    if (entry.mode and 0b001_001_001 != 0) file.setExecutable(true, false)
                    files++
                }
                else -> skipped++
            }
        }
        return ExtractResult(files, folders, links, skipped, bytes)
    }
}
