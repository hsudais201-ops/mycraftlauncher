package com.mf.minecraftlauncher.platform

import java.io.File
import java.io.IOException

/**
 * Runs the engine's `unpack200` tool (shipped as `libunpack200.so` so that Android puts it in a place it may run from)
 * to turn a `.pack` file of Java 8 into a `.jar`.
 */
class Unpack200(private val nativeLibDir: String) {
    /** @return the exit code of the tool, 0 when it worked */
    @Throws(IOException::class)
    fun run(pack: File, jar: File): Int {
        val process = ProcessBuilder("./libunpack200.so", "-r", pack.absolutePath, jar.absolutePath)
            .directory(File(nativeLibDir))
            .redirectErrorStream(true)
            .start()
        // the output is not needed, but the tool must not block on a full pipe
        val buffer = ByteArray(4096)
        process.inputStream.use { stream -> while (stream.read(buffer) >= 0) { /* discard */ } }
        return process.waitFor()
    }
}
