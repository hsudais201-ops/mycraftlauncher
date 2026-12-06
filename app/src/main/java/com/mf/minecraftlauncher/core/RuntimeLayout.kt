package com.mf.minecraftlauncher.core

import java.io.File
import java.io.IOException

/** What the `release` file of an unpacked Java runtime says. [major] is 8 for "1.8.0_392" and 17 for "17.0.9". */
data class JavaRelease(val javaVersion: String, val osArch: String, val major: Int)

object ReleaseFile {
    private fun value(text: String, key: String): String? {
        val start = text.indexOf("$key=\"")
        if (start < 0) return null
        val from = start + key.length + 2
        val end = text.indexOf('"', from)
        return if (end > from) text.substring(from, end) else null
    }

    fun parse(text: String): JavaRelease? {
        val version = value(text, "JAVA_VERSION") ?: return null
        val arch = value(text, "OS_ARCH") ?: return null
        val pieces = version.split('.')
        val major = (if (pieces.first() == "1") pieces.getOrNull(1) else pieces.first())?.takeWhile { it.isDigit() }?.toIntOrNull()
            ?: return null
        return JavaRelease(version, arch, major)
    }

    fun read(home: File): JavaRelease? {
        val file = File(home, "release")
        return if (file.isFile) parse(file.readText()) else null
    }
}

/**
 * Where the parts of an unpacked Java runtime are. Runtime packs differ (Java 8 keeps everything below `jre/`, newer
 * ones directly in `lib/`, some add a folder named after the CPU), so the folders are found by looking for the files
 * the engine needs instead of being assumed.
 */
class RuntimeLayout private constructor(
    /** Root of the unpacked runtime (contains `bin/`). */
    val home: File,
    /** Value for `JAVA_HOME` and `java.home`. */
    val javaHome: File,
    /** Folder with `libjava.so`, `libawt.so`, ... */
    val libDir: File,
    /** Folder with `libjvm.so` (`server` or `client`). */
    val jvmDir: File,
    /** Folder with `libjli.so`. */
    val jliDir: File
) {
    /** What the engine hands the JVM as program name; the file need not be executable, it is never started as a process. */
    val javaExecutable: String get() = File(home, "bin/java").path

    /** Libraries to load before the JVM starts, in order: launcher library, VM, core libraries, then everything else. */
    fun dlopenList(): List<String> {
        val first = listOf(
            File(jliDir, "libjli.so"), File(jvmDir, "libjvm.so"),
            File(libDir, "libfreetype.so"), File(libDir, "libverify.so"), File(libDir, "libjava.so"),
            File(libDir, "libnet.so"), File(libDir, "libnio.so"), File(libDir, "libawt.so"),
            File(libDir, "libawt_headless.so"), File(libDir, "libfontmanager.so")
        ).map { it.path }
        val rest = home.walkTopDown().filter { it.isFile && it.name.endsWith(".so") }.map { it.path }.sorted().toList()
        return (first + rest).distinct()
    }

    /**
     * Search path for the runtime's own native libraries (given to the engine as the library path): launcher library,
     * VM and core libraries first, then Android's system folders, then the engine's own folders.
     */
    fun libraryPath(
        is64Bit: Boolean,
        jnaDir: File?,
        runtimeModDir: File?,
        lwjglNativesDir: String,
        nativeLibDir: String
    ): String {
        val lib = if (is64Bit) "lib64" else "lib"
        return listOfNotNull(
            jliDir.path, jvmDir.path, libDir.path,
            "/system/$lib", "/vendor/$lib", "/vendor/$lib/hw", "/system_ext/$lib",
            jnaDir?.path, runtimeModDir?.path, lwjglNativesDir, nativeLibDir
        ).distinct().joinToString(":")
    }

    companion object {
        private const val SEARCH_DEPTH = 5

        private fun find(root: File, name: String, prefer: (File) -> Int): File? =
            root.walkTopDown().maxDepth(SEARCH_DEPTH).filter { it.isFile && it.name == name }
                .sortedWith(compareBy({ prefer(it) }, { it.path })).firstOrNull()

        /** Null when the folder does not hold a complete runtime (no `libjvm.so` or no `libjli.so`). */
        fun detect(home: File): RuntimeLayout? {
            if (!home.isDirectory) return null
            val javaHome = if (File(home, "jre/lib").isDirectory) File(home, "jre") else home
            val jvm = find(javaHome, "libjvm.so") { if (it.parentFile?.name == "server") 0 else 1 } ?: return null
            val jli = find(javaHome, "libjli.so") { 0 } ?: return null
            val jvmDir = jvm.parentFile ?: return null
            val libDir = jvmDir.parentFile ?: return null
            val jliDir = jli.parentFile ?: return null
            return RuntimeLayout(home, javaHome, libDir, jvmDir, jliDir)
        }

        /**
         * Fixes up a freshly unpacked runtime: `libfreetype.so.6` must be called `libfreetype.so`, and the engine's fake
         * `libawt_xawt.so` goes next to the other AWT libraries. Does nothing for an incomplete runtime.
         */
        @Throws(IOException::class)
        fun postPrepare(home: File, nativeLibDir: String) {
            val layout = detect(home) ?: return
            val versioned = File(layout.libDir, "libfreetype.so.6")
            val plain = File(layout.libDir, "libfreetype.so")
            if (versioned.exists() && (!plain.exists() || plain.length() != versioned.length())) {
                if (plain.exists()) plain.delete()
                if (!versioned.renameTo(plain)) throw IOException("Could not rename libfreetype in the Java runtime")
            }
            val xawt = File(nativeLibDir, "libawt_xawt.so")
            if (xawt.isFile) {
                val target = File(layout.libDir, "libawt_xawt.so")
                if (target.exists()) target.delete()
                xawt.copyTo(target)
            }
        }
    }
}
