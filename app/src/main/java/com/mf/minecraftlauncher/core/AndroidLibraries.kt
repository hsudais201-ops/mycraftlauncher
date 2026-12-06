package com.mf.minecraftlauncher.core

/**
 * What the Android engine changes about Minecraft's own library list. Both rules are the ones the Zalith/Pojav engine
 * needs to run the game on ARM phones; they are not Mojang rules.
 *
 *  - LWJGL (and two old PC-only helpers) are not downloaded: the engine ships its own patched LWJGL.
 *  - A few libraries are swapped for newer ones that work on Android.
 *
 * The checksums of the replacement files were taken over from Zalith Launcher 2. Their SHA-1 and size were compared with
 * the `.sha1` files and directory listings that Maven Central publishes (a manual check on 2026-10-23, not made with
 * the downloaded jar files); the CI workflow repeats the check on the real files with
 * `scripts/verify_library_checksums.py`. A wrong checksum can only make the download fail with a clear message, never
 * install a different file.
 */
object AndroidLibraries {
    val MAVEN_CENTRAL_HOST = "repo1.maven.org"

    /** Mojang's hosts plus Maven Central, where the replacements live. */
    val POLICY: HttpsHostAllowList = HttpsHostAllowList(MojangHosts.HOSTS + MAVEN_CENTRAL_HOST)

    /**
     * The planner for games that run on this engine: Mojang's hosts plus Maven Central, no old-style natives (the engine
     * brings its own LWJGL), no LWJGL, and the replacement libraries. Use this one everywhere so that installing and
     * launching agree on which files a version consists of.
     */
    fun planner(rules: RuleContext): InstallPlanner = InstallPlanner(
        rules = rules,
        urlPolicy = POLICY,
        includeNatives = false,
        libraryFilter = { !isProvidedByEngine(it) },
        libraryMapper = ::mapLibrary
    )

    /** True for libraries the engine provides itself and that must therefore not be downloaded or put on the classpath. */
    fun isProvidedByEngine(library: Library): Boolean {
        val name = library.rawName
        return name.contains("org.lwjgl") || name.contains("jinput-platform") || name.contains("twitch-platform")
    }

    private data class Replacement(val coordinates: String, val sha1: String, val size: Long)

    private val JNA = Replacement("net.java.dev.jna:jna:5.13.0", "1200e7ebeedbe0d10062093f32925a912020e747", 1879325L)
    private val OSHI = Replacement("com.github.oshi:oshi-core:6.3.0", "9e98cf55be371cafdb9c70c35d04ec2a8c2b42ac", 957945L)
    private val ASM_ALL = Replacement("org.ow2.asm:asm-all:5.0.4", "e6244859997b3d4237a552669279780876228909", 241810L)

    /** The library to use instead of [library], or [library] itself when it needs no change. */
    fun mapLibrary(library: Library): Library {
        val name = library.name ?: return library
        val replacement = when {
            name.group == "net.java.dev.jna" && name.artifact == "jna" && olderThan(name.version, 5, 13) -> JNA
            name.group == "com.github.oshi" && name.artifact == "oshi-core" && isMajorMinor(name.version, 6, 2) -> OSHI
            name.group == "org.ow2.asm" && name.artifact == "asm-all" && olderThan(name.version, 5, 0) -> ASM_ALL
            else -> return library
        }
        val newName = MavenName.parse(replacement.coordinates) ?: return library
        val path = newName.relativePath()
        return library.copy(
            rawName = replacement.coordinates,
            name = newName,
            artifact = FileRef(
                url = "https://$MAVEN_CENTRAL_HOST/maven2/$path",
                sha1 = replacement.sha1,
                size = replacement.size,
                path = path
            ),
            classifiers = emptyMap(),
            natives = emptyMap(),
            repositoryUrl = null,
            repositorySha1 = null,
            repositorySize = 0L
        )
    }

    private fun parts(version: String): Pair<Int, Int> {
        val pieces = version.split('.', '-')
        return (pieces.getOrNull(0)?.toIntOrNull() ?: 0) to (pieces.getOrNull(1)?.toIntOrNull() ?: 0)
    }

    private fun olderThan(version: String, major: Int, minor: Int): Boolean {
        val (a, b) = parts(version)
        return a < major || (a == major && b < minor)
    }

    private fun isMajorMinor(version: String, major: Int, minor: Int): Boolean = parts(version) == (major to minor)
}
