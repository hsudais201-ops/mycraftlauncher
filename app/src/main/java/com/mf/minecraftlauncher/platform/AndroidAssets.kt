package com.mf.minecraftlauncher.platform

import android.content.res.AssetManager
import com.mf.minecraftlauncher.core.AssetSource
import java.io.IOException
import java.io.InputStream

/** The files that travel inside the APK, read through Android's [AssetManager]. */
class AndroidAssets(private val manager: AssetManager) : AssetSource {
    override fun list(path: String): List<String> = try {
        manager.list(path)?.toList() ?: emptyList()
    } catch (e: IOException) {
        emptyList()
    }

    // Folders without files do not exist in an APK, so a name that lists something is a folder.
    override fun isDirectory(path: String): Boolean = list(path).isNotEmpty()

    @Throws(IOException::class)
    override fun open(path: String): InputStream = manager.open(path, AssetManager.ACCESS_STREAMING)
}
