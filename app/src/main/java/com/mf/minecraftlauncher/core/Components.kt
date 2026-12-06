package com.mf.minecraftlauncher.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files

/** Read access to the files that travel inside the APK. On Android this is the `AssetManager`. */
interface AssetSource {
    /** Names directly inside the folder [path]; empty when [path] is a file or does not exist. */
    fun list(path: String): List<String>

    fun isDirectory(path: String): Boolean

    @Throws(IOException::class)
    fun open(path: String): InputStream
}

/** Deleting without following links out of the folder (a link that points elsewhere is removed, never entered). */
object FileTrees {
    fun delete(root: File) {
        if (!root.exists() && !Files.isSymbolicLink(root.toPath())) return
        if (!Files.isSymbolicLink(root.toPath()) && root.isDirectory) {
            root.listFiles()?.forEach { delete(it) }
        }
        if (!root.delete() && (root.exists() || Files.isSymbolicLink(root.toPath()))) {
            throw IOException("Could not delete ${root.name}")
        }
    }

    /** Replaces [target] by [fresh]: the old folder is removed, the new one renamed into its place. */
    fun swap(fresh: File, target: File) {
        delete(target)
        target.parentFile?.mkdirs()
        if (!fresh.renameTo(target)) throw IOException("Could not move ${fresh.name} into place")
    }
}

/** A folder of engine files inside the APK that is copied to the app's own storage. [targetPath] is below the components folder. */
data class Component(val assetsPath: String, val targetPath: String, val label: String)

object Components {
    val CACIOCAVALLO = Component("components/caciocavallo", "caciocavallo", "Java 8 window support")
    val CACIOCAVALLO_17 = Component("components/caciocavallo17", "caciocavallo17", "Java 17+ window support")
    val LAUNCHER = Component("components/launcher", "launcher", "game start helpers")
    val LWJGL_333 = Component("app_runtime/lwjgl/3.3.3", "lwjgl/3.3.3", "LWJGL 3.3.3")
    val LWJGL_341 = Component("app_runtime/lwjgl/3.4.1", "lwjgl/3.4.1", "LWJGL 3.4.1")

    val ALL: List<Component> = listOf(CACIOCAVALLO, CACIOCAVALLO_17, LAUNCHER, LWJGL_333, LWJGL_341)

    /** The LWJGL build for a version that asks for [lwjglVersion] (see [Lwjgl.detect]). */
    fun lwjgl(lwjglVersion: Int): Component = if (Lwjgl.versionDir(lwjglVersion) == "3.4.1") LWJGL_341 else LWJGL_333
}

/**
 * Keeps the engine's files (LWJGL, window support, start helpers) in the app's storage up to date with the copy inside
 * the APK. Each bundled folder carries a `version` file; the folder is copied again when that file differs from the one
 * in storage. The copy is made beside the target and swapped in at the end, so a copy that is cut short (phone out of
 * space, app killed) is never mistaken for a finished one.
 */
class ComponentStore(private val assets: AssetSource, private val root: File) {
    fun dir(component: Component): File = File(root, component.targetPath)

    /** @return true when files were copied, false when the copy from an earlier start is current */
    @Throws(IOException::class)
    fun ensure(component: Component, isCancelled: () -> Boolean = { false }): Boolean {
        val bundled = readVersion(component)
        val target = dir(component)
        val marker = File(target, "version")
        if (marker.isFile && marker.readText().trim() == bundled) return false

        val fresh = File(target.parentFile, target.name + ".new")
        FileTrees.delete(fresh)
        try {
            copyTree(component.assetsPath, fresh, isCancelled)
            File(fresh, "version").writeText(bundled)
            FileTrees.swap(fresh, target)
        } catch (e: Exception) {
            FileTrees.delete(fresh)
            throw e
        }
        return true
    }

    /** True when every bundled folder is in storage in its current version (does not copy anything). */
    fun isCurrent(component: Component): Boolean = try {
        val marker = File(dir(component), "version")
        marker.isFile && marker.readText().trim() == readVersion(component)
    } catch (e: IOException) {
        false
    }

    private fun readVersion(component: Component): String {
        val text = try {
            assets.open("${component.assetsPath}/version").use { it.readBytes().toString(Charsets.UTF_8) }
        } catch (e: IOException) {
            throw IOException("The app is incomplete: ${component.label} is missing (${component.assetsPath})", e)
        }
        return text.trim().ifEmpty { throw IOException("The app is incomplete: ${component.label} has no version") }
    }

    private fun copyTree(assetPath: String, dest: File, isCancelled: () -> Boolean) {
        if (!dest.isDirectory && !dest.mkdirs()) throw IOException("Could not create a folder for ${dest.name}")
        val buffer = ByteArray(64 * 1024)
        for (name in assets.list(assetPath)) {
            if (!SafePaths.isSafeSegment(name)) throw IOException("The app contains an unusable file name: ${SafePaths.printable(name)}")
            if (isCancelled()) throw TaskCancelledException()
            val childAsset = "$assetPath/$name"
            val childFile = File(dest, name)
            if (assets.isDirectory(childAsset)) {
                copyTree(childAsset, childFile, isCancelled)
            } else {
                assets.open(childAsset).use { input ->
                    FileOutputStream(childFile).use { output ->
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                        }
                    }
                }
            }
        }
    }
}
