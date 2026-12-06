package com.mf.minecraftlauncher.core

import java.io.File

/**
 * Where everything of the launcher lives. All of it is inside the app's own storage: no storage permission is needed, and
 * uninstalling the app removes it all.
 */
class EnginePaths(
    filesDir: File,
    val cacheDir: File,
    val externalFilesDir: File,
    val databasesDir: File,
    /** `ApplicationInfo.nativeLibraryDir` */
    val nativeLibDir: String
) {
    /** The game folder with `versions/`, `libraries/` and `assets/`, laid out like the official launcher's. */
    val gameRoot: File = File(filesDir, "game")
    /** The unpacked Java runtimes, one folder per Java version. */
    val runtimesDir: File = File(filesDir, "runtimes")
    /** LWJGL, window support and start helpers unpacked from the app. */
    val componentsDir: File = File(filesDir, "components")
    /** The JNA native libraries unpacked from the app, one folder per JNA version. */
    val jnaRoot: File = File(filesDir, "jna")
    val logsDir: File = File(filesDir, "logs")
    /** The DNS file of the game's Java, see [ResolvConf]. */
    val resolvConf: File = File(gameRoot, "resolv.conf")
    val gameLog: File = File(logsDir, "latest-game.log")
    val launcherLog: File = File(logsDir, "launcher.log")

    /**
     * The folder a game works in (worlds, settings, screenshots, resource packs). Every version gets its own, so a version
     * can neither read the settings of another one nor break its worlds.
     */
    fun instanceDir(versionId: String): File {
        require(VersionIds.isValid(versionId)) { "Not a valid version id" }
        return File(File(gameRoot, "instances"), versionId)
    }

    /** Where the copy of the log configuration chosen for a game is kept. */
    fun log4jConfig(assetPath: String): File = File(File(componentsDir, "log4j"), assetPath.substringAfterLast('/'))

    fun engineDirs(jnaVersionDir: File?, runtimeModDir: File? = null): EngineDirs = EngineDirs(
        gameRoot = gameRoot,
        nativeLibDir = nativeLibDir,
        cacheDir = cacheDir,
        externalFilesDir = externalFilesDir,
        databasesDir = databasesDir,
        runtimeModDir = runtimeModDir,
        jnaDir = jnaVersionDir,
        resolvConf = resolvConf
    )
}
