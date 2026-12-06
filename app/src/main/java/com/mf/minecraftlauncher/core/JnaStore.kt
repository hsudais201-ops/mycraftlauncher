package com.mf.minecraftlauncher.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipInputStream

/**
 * JNA (the library some of the game's code uses to call into the operating system) insists that its native part has the
 * very same version as its Java part. The app carries the native part for many JNA versions in one zip file
 * (`jna/<version>/libjnidispatch.so`, for 64-bit ARM phones); this class unpacks it once and finds the folder for the
 * version a game uses.
 */
class JnaStore(private val assets: AssetSource, private val root: File) {
    companion object {
        const val ZIP_ASSET = "runtimes/jna/jna-arm64.zip"
        const val VERSION_ASSET = "runtimes/jna/version"
        const val LIBRARY = "libjnidispatch.so"

        private const val STAMP = ".mycraft-installed"
        private const val MAX_ENTRIES = 500
        private const val MAX_BYTES = 64L * 1024 * 1024
        private val VERSION_DIR = Regex("^[0-9]+(\\.[0-9]+){1,3}$")

        /**
         * The JNA version a game really runs with: its own library list after the engine's replacements
         * ([AndroidLibraries.mapLibrary]), or null when the game does not bring JNA.
         */
        fun versionUsedBy(version: VersionMetadata): String? =
            version.libraries.firstNotNullOfOrNull { library ->
                val name = AndroidLibraries.mapLibrary(library).name
                name?.takeIf { it.group == "net.java.dev.jna" && it.artifact == "jna" }?.version
            }
    }

    /** True when this build of the app carries the JNA files. */
    fun isBundled(): Boolean {
        val names = assets.list("runtimes/jna")
        return "jna-arm64.zip" in names && "version" in names
    }

    private fun bundledStamp(): String = try {
        assets.open(VERSION_ASSET).use { it.readBytes().toString(Charsets.UTF_8) }.trim()
            .ifEmpty { throw IOException("The app is incomplete: the JNA files have no version") }
    } catch (e: IOException) {
        throw IOException("The app is incomplete: the JNA files are missing", e)
    }

    /** @return true when files were unpacked, false when the copy from an earlier start is current */
    @Throws(IOException::class)
    fun ensure(isCancelled: () -> Boolean = { false }): Boolean {
        val stamp = bundledStamp()
        val marker = File(root, STAMP)
        if (marker.isFile && marker.readText().trim() == stamp) return false

        val fresh = File(root.parentFile, root.name + ".new")
        FileTrees.delete(fresh)
        try {
            if (unzip(fresh, isCancelled) == 0) throw IOException("The app is incomplete: the JNA pack holds no native library")
            File(fresh, STAMP).writeText(stamp)
            FileTrees.swap(fresh, root)
        } catch (e: Exception) {
            FileTrees.delete(fresh)
            throw e
        }
        return true
    }

    /** @return the number of native libraries unpacked */
    private fun unzip(dest: File, isCancelled: () -> Boolean): Int {
        if (!dest.isDirectory && !dest.mkdirs()) throw IOException("Could not create a folder for the JNA files")
        var entries = 0
        var libraries = 0
        var bytes = 0L
        val buffer = ByteArray(32 * 1024)
        ZipInputStream(assets.open(ZIP_ASSET)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (isCancelled()) throw TaskCancelledException()
                if (++entries > MAX_ENTRIES) throw IOException("The JNA files of the app are not as expected")
                if (entry.isDirectory) continue
                // the only files wanted: jna/<version>/libjnidispatch.so
                val parts = entry.name.split('/')
                if (parts.size != 3 || parts[0] != "jna" || parts[2] != LIBRARY || !VERSION_DIR.matches(parts[1])) continue
                val target = ArchiveSafety.resolveEntry(dest, "${parts[1]}/$LIBRARY")
                target.parentFile?.mkdirs()
                FileOutputStream(target).use { out ->
                    while (true) {
                        val n = zip.read(buffer)
                        if (n < 0) break
                        bytes += n
                        if (bytes > MAX_BYTES) throw IOException("The JNA files of the app are larger than expected")
                        out.write(buffer, 0, n)
                    }
                }
                libraries++
            }
        }
        return libraries
    }

    /** The folder with the native part for exactly [jnaVersion], or null when the app has none for that version. */
    fun dirFor(jnaVersion: String): File? {
        if (!VERSION_DIR.matches(jnaVersion)) return null
        val dir = File(root, jnaVersion)
        return if (File(dir, LIBRARY).isFile) dir else null
    }
}
