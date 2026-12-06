package com.mf.minecraftlauncher.platform

import java.io.File
import java.io.IOException

/** Asks Android's `/proc` whether a process is (still) the game process of this app. */
object ProcessCheck {
    /** True when the process [pid] exists and carries the name of this app's `:game` process. */
    fun isGameProcess(pid: Int, packageName: String): Boolean = try {
        val file = File("/proc/$pid/cmdline")
        if (!file.isFile) false else {
            val name = file.readBytes().takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.UTF_8)
            name == "$packageName:game"
        }
    } catch (e: IOException) {
        false
    } catch (e: SecurityException) {
        false
    }
}
