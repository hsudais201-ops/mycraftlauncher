package com.mf.minecraftlauncher.core

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Fixtures are HAND-WRITTEN, shaped like Mojang's version JSON and like unpacked Java runtimes. */
class AndroidRulesTest {
    private val sha = "a".repeat(40)
    private lateinit var tmp: File

    @Before fun setUp() { tmp = Files.createTempDirectory("ar").toFile().canonicalFile }
    @After fun tearDown() { tmp.deleteRecursively() }

    private fun lib(name: String, host: String = "https://libraries.minecraft.net") = """
        {"name":"$name","downloads":{"artifact":{"path":"${MavenName.parse(name)!!.relativePath()}","sha1":"$sha","size":10,
        "url":"$host/${MavenName.parse(name)!!.relativePath()}"}}}"""

    private fun version(vararg libs: String) = VersionParser.parse(parseJsonObject("""
        {"id":"x","mainClass":"m","downloads":{"client":{"sha1":"$sha","size":1,"url":"https://piston-data.mojang.com/c.jar"}},
         "libraries":[${libs.joinToString(",")}]}"""))

    // ---- library rules -------------------------------------------------------------------------------------------

    @Test fun lwjglAndPcOnlyHelpersAreProvidedByTheEngine() {
        val v = version(lib("org.lwjgl:lwjgl:3.3.1"), lib("org.lwjgl:lwjgl-glfw:3.3.1"), lib("net.java.jinput:jinput-platform:2.0.5"),
            lib("tv.twitch:twitch-platform:5.16"), lib("com.google.guava:guava:31.0"))
        assertEquals(listOf(true, true, true, true, false), v.libraries.map { AndroidLibraries.isProvidedByEngine(it) })
    }

    @Test fun oldJnaOshiAndAsmAreSwappedForNewerOnes() {
        val v = version(lib("net.java.dev.jna:jna:4.4.0"), lib("com.github.oshi:oshi-core:6.2.2"), lib("org.ow2.asm:asm-all:4.1"))
        val mapped = v.libraries.map { AndroidLibraries.mapLibrary(it) }
        assertEquals(listOf("net.java.dev.jna:jna:5.13.0", "com.github.oshi:oshi-core:6.3.0", "org.ow2.asm:asm-all:5.0.4"), mapped.map { it.rawName })
        assertEquals("https://repo1.maven.org/maven2/net/java/dev/jna/jna/5.13.0/jna-5.13.0.jar", mapped[0].artifact!!.url)
        assertEquals("net/java/dev/jna/jna/5.13.0/jna-5.13.0.jar", mapped[0].artifact!!.path)
        assertEquals("1200e7ebeedbe0d10062093f32925a912020e747", mapped[0].artifact!!.sha1)
    }

    @Test fun newEnoughLibrariesAreLeftAlone() {
        val v = version(lib("net.java.dev.jna:jna:5.13.0"), lib("net.java.dev.jna:jna:5.14.0"), lib("net.java.dev.jna:jna:6.0.0"),
            lib("com.github.oshi:oshi-core:6.4.0"), lib("com.github.oshi:oshi-core:5.8.5"), lib("org.ow2.asm:asm-all:5.2"),
            lib("org.ow2.asm:asm:9.3"))
        for (l in v.libraries) assertSame(l.rawName, l, AndroidLibraries.mapLibrary(l))
    }

    @Test fun plannerUsesTheEngineRules() {
        val v = version(lib("org.lwjgl:lwjgl:3.3.1"), lib("net.java.dev.jna:jna:4.4.0"), lib("com.google.guava:guava:31.0"))
        val plan = AndroidLibraries.planner(RuleContext()).plan(v)
        val paths = plan.items.map { it.relativePath }
        assertFalse(paths.any { it.contains("lwjgl") })
        assertTrue(paths.contains("libraries/net/java/dev/jna/jna/5.13.0/jna-5.13.0.jar"))
        assertFalse(paths.any { it.contains("jna-4.4.0") })
        assertTrue(paths.contains("libraries/com/google/guava/guava/31.0/guava-31.0.jar"))
        assertTrue(plan.classpath.contains("libraries/net/java/dev/jna/jna/5.13.0/jna-5.13.0.jar"))
    }

    @Test fun plannerStillRefusesUntrustedHostsAndMavenCentralOnlyForTheAllowList() {
        assertTrue(AndroidLibraries.POLICY.isAllowed(java.net.URL("https://repo1.maven.org/maven2/a/b.jar")))
        assertFalse(AndroidLibraries.POLICY.isAllowed(java.net.URL("https://repo.maven.apache.org/maven2/a/b.jar")))
        assertFalse(MojangHosts.POLICY.isAllowed(java.net.URL("https://repo1.maven.org/maven2/a/b.jar")))
        val v = version(lib("com.google.guava:guava:31.0", host = "https://evil.example"))
        try { InstallPlanner(urlPolicy = AndroidLibraries.POLICY).plan(v); fail() } catch (e: PlanException) { }
    }

    // ---- LWJGL ---------------------------------------------------------------------------------------------------

    @Test fun lwjglVersionIsDetectedFromTheLibraryList() {
        assertEquals(333, Lwjgl.detect(version(lib("org.lwjgl:lwjgl:3.3.3"))))
        assertEquals(341, Lwjgl.detect(version(lib("org.lwjgl:lwjgl:3.4.1"))))
        assertEquals(294, Lwjgl.detect(version(lib("org.lwjgl.lwjgl:lwjgl:2.9.4-nightly-20150209"))))
        assertEquals(0, Lwjgl.detect(version(lib("com.google.guava:guava:31.0"))))
        assertEquals("3.3.3", Lwjgl.versionDir(333)); assertEquals("3.3.3", Lwjgl.versionDir(294)); assertEquals("3.3.3", Lwjgl.versionDir(0))
        assertEquals("3.4.1", Lwjgl.versionDir(341)); assertEquals("3.4.1", Lwjgl.versionDir(400))
        assertTrue(Lwjgl.isLwjgl2(294)); assertFalse(Lwjgl.isLwjgl2(333)); assertFalse(Lwjgl.isLwjgl2(0))
    }

    @Test fun lwjglClasspathOrderAndBridgeOnlyForLwjgl2() {
        val names = listOf("lwjgl-stb.jar", "lwjgl-lwjglx.jar", "lwjgl-3.3.3-merged-modules.jar", "lwjgl.jar", "lwjgl-opengl.jar", "version")
        val jars = names.map { File(tmp, it) }
        assertEquals(listOf("lwjgl.jar", "lwjgl-3.3.3-merged-modules.jar", "lwjgl-opengl.jar", "lwjgl-stb.jar"),
            Lwjgl.classpath(jars, 333).map { it.name })
        assertEquals(listOf("lwjgl.jar", "lwjgl-3.3.3-merged-modules.jar", "lwjgl-opengl.jar", "lwjgl-stb.jar", "lwjgl-lwjglx.jar"),
            Lwjgl.classpath(jars, 294).map { it.name })
    }

    // ---- Java runtime layout -------------------------------------------------------------------------------------

    private fun touch(path: String): File = File(tmp, path).also { it.parentFile.mkdirs(); it.writeText("x") }

    @Test fun releaseFileIsParsed() {
        assertEquals(JavaRelease("17.0.9", "aarch64", 17), ReleaseFile.parse("IMPLEMENTOR=\"x\"\nJAVA_VERSION=\"17.0.9\"\nOS_ARCH=\"aarch64\"\n"))
        assertEquals(8, ReleaseFile.parse("JAVA_VERSION=\"1.8.0_392\"\nOS_ARCH=\"arm\"")!!.major)
        assertEquals(21, ReleaseFile.parse("JAVA_VERSION=\"21\"\nOS_ARCH=\"aarch64\"")!!.major)
        assertNull(ReleaseFile.parse("OS_ARCH=\"aarch64\""))
        assertNull(ReleaseFile.parse("JAVA_VERSION=\"abc\"\nOS_ARCH=\"x\""))
        assertNull(ReleaseFile.parse(""))
    }

    @Test fun modernRuntimeLayoutIsFound() {
        touch("bin/java"); touch("lib/server/libjvm.so"); touch("lib/jli/libjli.so"); touch("lib/libjava.so"); touch("lib/libawt.so")
        val layout = RuntimeLayout.detect(tmp)!!
        assertEquals(tmp, layout.javaHome)
        assertEquals(File(tmp, "lib"), layout.libDir)
        assertEquals(File(tmp, "lib/server"), layout.jvmDir)
        assertEquals(File(tmp, "lib/jli"), layout.jliDir)
        val list = layout.dlopenList()
        assertEquals(File(tmp, "lib/jli/libjli.so").path, list[0])
        assertEquals(File(tmp, "lib/server/libjvm.so").path, list[1])
        assertEquals(list.size, list.distinct().size)
        assertTrue(list.contains(File(tmp, "lib/libawt.so").path))
    }

    @Test fun java8StyleLayoutWithArchFolderIsFound() {
        touch("bin/java"); touch("bin/javac")
        touch("jre/lib/aarch64/server/libjvm.so"); touch("jre/lib/aarch64/jli/libjli.so"); touch("jre/lib/aarch64/libjava.so")
        val layout = RuntimeLayout.detect(tmp)!!
        assertEquals(File(tmp, "jre"), layout.javaHome)
        assertEquals(File(tmp, "jre/lib/aarch64"), layout.libDir)
        assertEquals(File(tmp, "jre/lib/aarch64/server"), layout.jvmDir)
        assertEquals(File(tmp, "bin/java").path, layout.javaExecutable)
    }

    @Test fun clientVmAndSingleLibjliAreFound() {
        touch("jre/lib/client/libjvm.so"); touch("jre/lib/libjli.so")
        val layout = RuntimeLayout.detect(tmp)!!
        assertEquals(File(tmp, "jre/lib/client"), layout.jvmDir)
        assertEquals(File(tmp, "jre/lib"), layout.jliDir)
        assertEquals(File(tmp, "jre/lib"), layout.libDir)
    }

    @Test fun serverVmIsPreferredOverClient() {
        touch("lib/client/libjvm.so"); touch("lib/server/libjvm.so"); touch("lib/jli/libjli.so")
        assertEquals(File(tmp, "lib/server"), RuntimeLayout.detect(tmp)!!.jvmDir)
    }

    // The next two layouts are the file lists of the REAL runtime packs of the engine (Java 8, 17 and 25 for ARM64), read
    // from the archives with `tar -t` (and extracted and checked with this code); only the files looked at are created.

    @Test fun layoutOfTheRealJava8PackIsFound() {
        // no "jre" folder; the CPU folder sits below lib; libjli has its own folder
        touch("bin/java"); touch("release")
        touch("lib/aarch64/server/libjvm.so"); touch("lib/aarch64/jli/libjli.so")
        for (n in listOf("libjava", "libnet", "libnio", "libawt", "libverify", "libfreetype", "libawt_headless", "libfontmanager")) {
            touch("lib/aarch64/$n.so")
        }
        val layout = RuntimeLayout.detect(tmp)!!
        assertEquals(tmp, layout.javaHome)
        assertEquals(File(tmp, "lib/aarch64"), layout.libDir)
        assertEquals(File(tmp, "lib/aarch64/server"), layout.jvmDir)
        assertEquals(File(tmp, "lib/aarch64/jli"), layout.jliDir)
        assertEquals(File(tmp, "lib/aarch64/jli/libjli.so").path, layout.dlopenList()[0])
    }

    @Test fun layoutOfTheRealJava17And25PacksIsFound() {
        // everything directly in lib; libjli sits next to the other libraries; only server/ is a sub-folder
        touch("bin/java"); touch("release"); touch("lib/server/libjvm.so"); touch("lib/libjli.so")
        for (n in listOf("libjava", "libnet", "libnio", "libawt", "libverify", "libfreetype", "libawt_headless", "libfontmanager")) {
            touch("lib/$n.so")
        }
        val layout = RuntimeLayout.detect(tmp)!!
        assertEquals(tmp, layout.javaHome)
        assertEquals(File(tmp, "lib"), layout.libDir)
        assertEquals(File(tmp, "lib/server"), layout.jvmDir)
        assertEquals(File(tmp, "lib"), layout.jliDir)
        val list = layout.dlopenList()
        assertEquals(File(tmp, "lib/libjli.so").path, list[0])
        assertEquals(File(tmp, "lib/server/libjvm.so").path, list[1])
        assertEquals(10, list.take(10).count { File(it).isFile })
    }

    @Test fun incompleteRuntimeIsRejected() {
        assertNull(RuntimeLayout.detect(File(tmp, "missing")))
        assertNull(RuntimeLayout.detect(tmp))
        touch("lib/server/libjvm.so")
        assertNull("no libjli", RuntimeLayout.detect(tmp))
    }

    @Test fun libraryPathListsRuntimeThenSystemThenEngine() {
        touch("lib/server/libjvm.so"); touch("lib/jli/libjli.so")
        val layout = RuntimeLayout.detect(tmp)!!
        val path = layout.libraryPath(true, File("/jna"), File("/mod"), "/lw/natives", "/native").split(":")
        assertEquals(listOf(File(tmp, "lib/jli").path, File(tmp, "lib/server").path, File(tmp, "lib").path,
            "/system/lib64", "/vendor/lib64", "/vendor/lib64/hw", "/system_ext/lib64", "/jna", "/mod", "/lw/natives", "/native"), path)
        assertTrue(layout.libraryPath(false, null, null, "/lw", "/n").contains("/system/lib:"))
    }

    @Test fun postPrepareRenamesFreetypeAndCopiesAwtStub() {
        touch("lib/server/libjvm.so"); touch("lib/jli/libjli.so")
        File(tmp, "lib/libfreetype.so.6").writeText("freetype")
        val native = File(tmp, "native").apply { mkdirs() }
        File(native, "libawt_xawt.so").writeText("xawt")
        RuntimeLayout.postPrepare(tmp, native.path)
        assertFalse(File(tmp, "lib/libfreetype.so.6").exists())
        assertEquals("freetype", File(tmp, "lib/libfreetype.so").readText())
        assertEquals("xawt", File(tmp, "lib/libawt_xawt.so").readText())
        RuntimeLayout.postPrepare(tmp, native.path) // running twice is harmless
        assertEquals("freetype", File(tmp, "lib/libfreetype.so").readText())
    }
}
