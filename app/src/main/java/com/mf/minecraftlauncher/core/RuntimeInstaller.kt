package com.mf.minecraftlauncher.core

import java.io.File
import java.io.IOException
import java.io.InputStream

/** A Java runtime that is unpacked and checked. */
data class InstalledRuntime(val major: Int, val home: File, val layout: RuntimeLayout, val release: JavaRelease)

/**
 * Unpacks the Java runtimes that travel inside the APK (`runtimes/jre-<major>/universal.tar.xz` for the files that are the
 * same on every phone and `bin-<abi>.tar.xz` for the ones that differ) into the app's storage, one folder per Java version.
 *
 * A runtime is only moved to its final folder after it has been unpacked, patched and checked completely, so the final
 * folder either holds a working runtime or does not exist.
 *
 * @param openArchive wraps a bundled `.tar.xz` file into a stream of the plain tar (Android: `XZCompressorInputStream`)
 * @param createLink creates a symbolic link (Android: `Os.symlink`)
 * @param unpack200 turns a `.pack` file into a `.jar` file and returns the exit code of the tool; Java 8 keeps its class
 *   libraries in the `.pack` format, which only the engine's native `unpack200` can read
 */
class RuntimeInstaller(
    private val assets: AssetSource,
    private val root: File,
    private val nativeLibDir: String,
    /** The part of the bin pack's name that names the phone's CPU family: `arm64` or `arm`. */
    private val cpuFamily: String,
    private val openArchive: (InputStream) -> InputStream,
    private val createLink: (target: String, link: File) -> Unit,
    private val unpack200: (pack: File, jar: File) -> Int
) {
    companion object {
        private const val INSTALLED_MARKER = ".mycraft-installed"
        private val NAME = Regex("^jre-(\\d{1,2})$")
    }

    private fun assetDir(major: Int) = "runtimes/jre-$major"

    fun homeOf(major: Int): File = File(root, "jre-$major")

    /** The Java versions the APK carries a runtime for on this phone, smallest first. */
    fun bundledMajors(): List<Int> =
        assets.list("runtimes").mapNotNull { NAME.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }
            .filter { major ->
                val names = assets.list(assetDir(major)).toSet()
                "universal.tar.xz" in names && "bin-$cpuFamily.tar.xz" in names && "version" in names
            }
            .sorted()

    /** The runtime of Java [major] as it is on disk now, without installing anything; null when it is missing or damaged. */
    fun installedOrNull(major: Int): InstalledRuntime? {
        val home = homeOf(major)
        val stamp = bundledStamp(major) ?: return null
        val marker = File(home, INSTALLED_MARKER)
        if (!marker.isFile || marker.readText().trim() != stamp) return null
        return describe(major, home)
    }

    /**
     * Makes sure the runtime of Java [major] is unpacked and current, unpacking it when it is not.
     * @throws IOException with a message for the player when the runtime cannot be provided
     */
    @Throws(IOException::class)
    fun ensure(
        major: Int,
        onProgress: (String) -> Unit = {},
        isCancelled: () -> Boolean = { false }
    ): InstalledRuntime {
        installedOrNull(major)?.let { return it }
        val stamp = bundledStamp(major) ?: throw IOException("This build of the launcher does not contain Java $major")
        val dir = assetDir(major)
        val names = assets.list(dir).toSet()
        val binPack = "bin-$cpuFamily.tar.xz"
        if ("universal.tar.xz" !in names || binPack !in names) {
            throw IOException("This build of the launcher has no Java $major for this kind of phone ($cpuFamily)")
        }

        val home = homeOf(major)
        val fresh = File(root, "jre-$major.new")
        FileTrees.delete(fresh)
        try {
            val extractor = TarExtractor(createLink)
            for (pack in listOf("universal.tar.xz", binPack)) {
                onProgress("Unpacking Java $major ($pack)")
                var counter = 0
                assets.open("$dir/$pack").use { raw ->
                    openArchive(raw).use { tar ->
                        extractor.extract(tar, fresh, isCancelled) {
                            if (++counter % 200 == 0) onProgress("Unpacking Java $major: $counter files")
                        }
                    }
                }
            }
            onProgress("Preparing Java $major")
            unpackPacks(fresh, isCancelled)
            RuntimeLayout.postPrepare(fresh, nativeLibDir)
            val checked = describe(major, fresh) ?: throw IOException("The Java $major runtime from the app is incomplete")
            if (checked.release.major != major) {
                throw IOException("The Java $major runtime from the app reports Java ${checked.release.major}")
            }
            File(fresh, INSTALLED_MARKER).writeText(stamp)
            FileTrees.swap(fresh, home)
        } catch (e: Exception) {
            FileTrees.delete(fresh)
            throw e
        }
        return describe(major, home) ?: throw IOException("The Java $major runtime is not usable after unpacking")
    }

    private fun bundledStamp(major: Int): String? = try {
        assets.open("${assetDir(major)}/version").use { it.readBytes().toString(Charsets.UTF_8) }.trim().ifEmpty { null }
    } catch (e: IOException) {
        null
    }

    private fun describe(major: Int, home: File): InstalledRuntime? {
        val layout = RuntimeLayout.detect(home) ?: return null
        val release = ReleaseFile.read(home) ?: ReleaseFile.read(layout.javaHome) ?: return null
        return InstalledRuntime(major, home, layout, release)
    }

    /** Converts every `.pack` file below [home] to a `.jar`; every failure is reported, none is skipped silently. */
    private fun unpackPacks(home: File, isCancelled: () -> Boolean) {
        val packs = home.walkTopDown().filter { it.isFile && it.name.endsWith(".pack") }.sortedBy { it.path }.toList()
        val failed = ArrayList<String>()
        for (pack in packs) {
            if (isCancelled()) throw TaskCancelledException()
            val jar = File(pack.path.removeSuffix(".pack"))
            val code = try {
                unpack200(pack, jar)
            } catch (e: IOException) {
                -1
            }
            if (code != 0 || !jar.isFile || jar.length() == 0L) {
                failed.add(pack.name)
            } else {
                pack.delete()
            }
        }
        if (failed.isNotEmpty()) {
            throw IOException("Could not unpack ${failed.size} Java library file(s), first: ${failed.first()}")
        }
    }
}
