package com.mf.minecraftlauncher.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** Files inside a pretend APK. Keys are asset paths such as `components/launcher/version`. */
class FakeAssets(val files: MutableMap<String, ByteArray> = LinkedHashMap()) : AssetSource {
    var opened = 0
    /** Every file that was opened, in order. */
    val openedPaths = ArrayList<String>()

    fun put(path: String, text: String) { files[path] = text.toByteArray() }

    override fun list(path: String): List<String> {
        val prefix = if (path.isEmpty()) "" else "$path/"
        return files.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix).substringBefore('/') }.distinct().sorted()
    }

    override fun isDirectory(path: String): Boolean = files.keys.any { it.startsWith("$path/") }

    override fun open(path: String): InputStream {
        val bytes = files[path] ?: throw FileNotFoundException(path)
        opened++
        openedPaths.add(path)
        return ByteArrayInputStream(bytes)
    }
}

class ComponentsTest {
    private lateinit var tmp: File

    @Before fun setUp() { tmp = Files.createTempDirectory("components-test").toFile() }
    @After fun tearDown() { FileTrees.delete(tmp) }

    private val component = Component("components/launcher", "launcher", "launch helpers")

    private fun assets(version: String = "v1"): FakeAssets = FakeAssets().apply {
        put("components/launcher/version", version)
        put("components/launcher/a.jar", "A-$version")
        put("components/launcher/sub/dir/b.so", "B-$version")
    }

    @Test fun copiesTheWholeTreeAndRemembersTheVersion() {
        val store = ComponentStore(assets(), tmp)
        assertTrue(store.ensure(component))
        val dir = store.dir(component)
        assertEquals("A-v1", File(dir, "a.jar").readText())
        assertEquals("B-v1", File(dir, "sub/dir/b.so").readText())
        assertEquals("v1", File(dir, "version").readText())
        assertTrue(store.isCurrent(component))
    }

    @Test fun anUpToDateCopyIsLeftAlone() {
        val a = assets()
        val store = ComponentStore(a, tmp)
        store.ensure(component)
        val before = a.opened
        assertFalse(store.ensure(component))
        assertEquals("only the version file was read", before + 1, a.opened)
    }

    @Test fun aNewVersionReplacesTheOldFilesCompletely() {
        ComponentStore(assets("v1"), tmp).ensure(component)
        File(tmp, "launcher/stale.txt").writeText("old")
        val newer = assets("v2").also { it.files.remove("components/launcher/sub/dir/b.so") }
        assertTrue(ComponentStore(newer, tmp).ensure(component))
        val dir = File(tmp, "launcher")
        assertEquals("A-v2", File(dir, "a.jar").readText())
        assertFalse(File(dir, "stale.txt").exists())
        assertFalse(File(dir, "sub").exists())
        assertFalse(File(tmp, "launcher.new").exists())
    }

    @Test fun aMissingVersionFileMeansTheAppIsIncomplete() {
        val a = assets().also { it.files.remove("components/launcher/version") }
        try { ComponentStore(a, tmp).ensure(component); fail() } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("incomplete"))
        }
        assertFalse(File(tmp, "launcher").exists())
    }

    @Test fun aBlankVersionFileIsRefused() {
        val a = assets("  \n")
        try { ComponentStore(a, tmp).ensure(component); fail() } catch (e: IOException) { }
    }

    @Test fun aCopyThatIsCancelledLeavesTheOldCopyAndNoLeftovers() {
        ComponentStore(assets("v1"), tmp).ensure(component)
        var calls = 0
        try {
            ComponentStore(assets("v2"), tmp).ensure(component) { ++calls > 1 }
            fail()
        } catch (e: TaskCancelledException) { }
        assertEquals("A-v1", File(tmp, "launcher/a.jar").readText())
        assertEquals("v1", File(tmp, "launcher/version").readText())
        assertFalse(File(tmp, "launcher.new").exists())
    }

    @Test fun anUnsafeNameInsideTheAppIsRefused() {
        // every file of this pretend app can be opened, so only the name check can stop the escape
        val a = object : AssetSource {
            override fun list(path: String): List<String> = if (path == "components/launcher") listOf("version", "../escape.txt") else emptyList()
            override fun isDirectory(path: String) = false
            override fun open(path: String): InputStream = ByteArrayInputStream("v1".toByteArray())
        }
        try { ComponentStore(a, File(tmp, "store")).ensure(component); fail() } catch (e: IOException) { }
        assertFalse(File(tmp, "escape.txt").exists())
        assertFalse(File(tmp, "store/escape.txt").exists())
        assertFalse(File(tmp, "store/launcher").exists())
        assertFalse(File(tmp, "store/launcher.new").exists())
    }

    @Test fun theVersionIsRememberedEvenWhenTheListingDoesNotShowTheVersionFile() {
        val inner = assets()
        val odd = object : AssetSource by inner {
            override fun list(path: String): List<String> = inner.list(path).filter { it != "version" }
        }
        val store = ComponentStore(odd, tmp)
        assertTrue(store.ensure(component))
        assertEquals("v1", File(tmp, "launcher/version").readText())
        assertFalse("the next start copies nothing", store.ensure(component))
    }

    @Test fun leftoversOfAnEarlierInterruptedCopyAreNotKept() {
        File(tmp, "launcher.new").mkdirs()
        File(tmp, "launcher.new/half-written.txt").writeText("junk")
        ComponentStore(assets(), tmp).ensure(component)
        assertFalse(File(tmp, "launcher/half-written.txt").exists())
        assertFalse(File(tmp, "launcher.new").exists())
        assertEquals("A-v1", File(tmp, "launcher/a.jar").readText())
    }

    @Test fun lwjglBuildIsChosenByTheVersionTheGameAsksFor() {
        assertEquals(Components.LWJGL_333, Components.lwjgl(333))
        assertEquals(Components.LWJGL_333, Components.lwjgl(294))
        assertEquals(Components.LWJGL_333, Components.lwjgl(0))
        assertEquals(Components.LWJGL_341, Components.lwjgl(341))
        assertEquals(Components.LWJGL_341, Components.lwjgl(343))
    }

    @Test fun deletingATreeDoesNotFollowLinksOutOfIt() {
        val outside = File(tmp, "outside").apply { mkdirs() }
        File(outside, "keep.txt").writeText("keep")
        val inside = File(tmp, "inside").apply { mkdirs() }
        File(inside, "file.txt").writeText("x")
        Files.createSymbolicLink(File(inside, "link").toPath(), outside.toPath())
        FileTrees.delete(inside)
        assertFalse(inside.exists())
        assertEquals("keep", File(outside, "keep.txt").readText())
    }
}

/** Builds the tar files that the pretend runtimes are made of. */
object TestTar {
    class Entry(val name: String, val data: ByteArray? = null, val link: String? = null, val executable: Boolean = false)

    fun gzipped(vararg entries: Entry): ByteArray {
        val bytes = ByteArrayOutputStream()
        GZIPOutputStream(bytes).use { gz ->
            TarArchiveOutputStream(gz).use { tar ->
                for (e in entries) {
                    when {
                        e.link != null -> {
                            val t = TarArchiveEntry(e.name, TarArchiveEntry.LF_SYMLINK)
                            t.linkName = e.link
                            tar.putArchiveEntry(t)
                            tar.closeArchiveEntry()
                        }
                        e.data == null -> {
                            tar.putArchiveEntry(TarArchiveEntry(if (e.name.endsWith("/")) e.name else e.name + "/"))
                            tar.closeArchiveEntry()
                        }
                        else -> {
                            val t = TarArchiveEntry(e.name)
                            t.size = e.data.size.toLong()
                            t.mode = if (e.executable) 0b111_101_101 else 0b110_100_100
                            tar.putArchiveEntry(t)
                            tar.write(e.data)
                            tar.closeArchiveEntry()
                        }
                    }
                }
            }
        }
        return bytes.toByteArray()
    }
}

class RuntimeInstallerTest {
    private lateinit var tmp: File
    private lateinit var nativeDir: File
    private lateinit var root: File

    @Before fun setUp() {
        tmp = Files.createTempDirectory("runtime-test").toFile()
        nativeDir = File(tmp, "native").apply { mkdirs() }
        File(nativeDir, "libawt_xawt.so").writeText("fake xawt")
        root = File(tmp, "runtimes")
    }

    @After fun tearDown() { FileTrees.delete(tmp) }

    private fun entry(name: String, text: String, exec: Boolean = false) = TestTar.Entry(name, text.toByteArray(), executable = exec)

    /** A Java 17 runtime like the real packs: shared files in one tar, the CPU specific ones in the other. */
    private fun java17(
        version: String = "s1", javaVersion: String = "17.0.9", arch: String = "aarch64",
        extraUniversal: List<TestTar.Entry> = emptyList(), extraBin: List<TestTar.Entry> = emptyList()
    ): FakeAssets {
        val a = FakeAssets()
        a.put("runtimes/jre-17/version", version)
        a.files["runtimes/jre-17/universal.tar.xz"] = TestTar.gzipped(
            entry("release", "JAVA_VERSION=\"$javaVersion\"\nOS_ARCH=\"$arch\"\n"),
            entry("lib/libjava.so", "java"),
            entry("lib/libfreetype.so.6", "freetype-$version"),
            TestTar.Entry("lib/libjava-link.so", link = "libjava.so"),
            *extraUniversal.toTypedArray()
        )
        a.files["runtimes/jre-17/bin-arm64.tar.xz"] = TestTar.gzipped(
            entry("bin/java", "#!java", exec = true),
            entry("lib/server/libjvm.so", "jvm"),
            entry("lib/libjli.so", "jli"),
            *extraBin.toTypedArray()
        )
        return a
    }

    /** A Java 8 runtime; [belowJre] puts everything except `bin/java` into a `jre/` folder, as some packs do. */
    private fun javaEight(belowJre: Boolean = false): FakeAssets {
        val p = if (belowJre) "jre/" else ""
        val a = FakeAssets()
        a.put("runtimes/jre-8/version", "s1")
        a.files["runtimes/jre-8/universal.tar.xz"] = TestTar.gzipped(
            entry("${p}release", "JAVA_VERSION=\"1.8.0_392\"\nOS_ARCH=\"aarch64\"\n"),
            entry("${p}lib/rt.jar.pack", "packed"), entry("${p}lib/aarch64/libjava.so", "java")
        )
        a.files["runtimes/jre-8/bin-arm64.tar.xz"] = TestTar.gzipped(
            entry("bin/java", "#!java", exec = true),
            entry("${p}lib/aarch64/server/libjvm.so", "jvm"), entry("${p}lib/aarch64/jli/libjli.so", "jli")
        )
        return a
    }

    private fun installer(
        assets: AssetSource,
        unpack: (File, File) -> Int = { pack, jar -> jar.writeText("jar from " + pack.name); 0 }
    ) = RuntimeInstaller(
        assets = assets, root = root, nativeLibDir = nativeDir.path, cpuFamily = "arm64",
        openArchive = { GZIPInputStream(it) },
        createLink = { target, link -> Files.createSymbolicLink(link.toPath(), java.nio.file.Paths.get(target)) },
        unpack200 = unpack
    )

    @Test fun listsOnlyRuntimesThatAreCompleteForThisPhone() {
        val a = java17()
        a.put("runtimes/jre-21/version", "x")
        a.put("runtimes/jre-21/universal.tar.xz", "u")
        a.put("runtimes/jre-21/bin-arm.tar.xz", "b")   // only the 32-bit pack: not usable on a 64-bit phone
        a.put("runtimes/jre-8/version", "x")
        a.put("runtimes/jre-8/universal.tar.xz", "u")
        a.put("runtimes/jre-8/bin-arm64.tar.xz", "b")
        a.put("runtimes/jna/version", "x")
        a.put("runtimes/jre-25/universal.tar.xz", "u")  // no version file, no bin pack
        assertEquals(listOf(8, 17), installer(a).bundledMajors())
    }

    @Test fun unpacksPatchesChecksAndRemembers() {
        val a = java17()
        val installer = installer(a)
        assertNull(installer.installedOrNull(17))
        val rt = installer.ensure(17)
        assertEquals(17, rt.major)
        assertEquals(17, rt.release.major)
        assertEquals("aarch64", rt.release.osArch)
        assertEquals(File(root, "jre-17"), rt.home)
        assertEquals("freetype was renamed", "freetype-s1", File(rt.layout.libDir, "libfreetype.so").readText())
        assertFalse(File(rt.layout.libDir, "libfreetype.so.6").exists())
        assertEquals("the engine's fake xawt was put next to the AWT libraries", "fake xawt", File(rt.layout.libDir, "libawt_xawt.so").readText())
        assertTrue(rt.layout.javaExecutable.endsWith("bin/java"))
        assertTrue("run bit kept", File(rt.home, "bin/java").canExecute())
        assertTrue("link kept", Files.isSymbolicLink(File(rt.layout.libDir, "libjava-link.so").toPath()))
        assertFalse(File(root, "jre-17.new").exists())
        assertNotNull(installer.installedOrNull(17))
    }

    @Test fun anInstalledRuntimeIsNotUnpackedAgain() {
        val a = java17()
        installer(a).ensure(17)
        val opened = a.opened
        val second = installer(a).ensure(17)
        assertEquals(17, second.major)
        assertEquals("only the version file is read", opened + 1, a.opened)
    }

    @Test fun aNewPackVersionReplacesTheRuntime() {
        installer(java17("s1")).ensure(17)
        File(root, "jre-17/stale").writeText("old")
        val rt = installer(java17("s2")).ensure(17)
        assertFalse(File(rt.home, "stale").exists())
        assertEquals("freetype-s2", File(rt.layout.libDir, "libfreetype.so").readText())
    }

    @Test fun javaEightPackFilesAreConvertedAndRemoved() {
        val a = FakeAssets()
        a.put("runtimes/jre-8/version", "s1")
        a.files["runtimes/jre-8/universal.tar.xz"] = TestTar.gzipped(
            entry("release", "JAVA_VERSION=\"1.8.0_392\"\nOS_ARCH=\"aarch64\"\n"),
            entry("lib/rt.jar.pack", "packed-rt"), entry("lib/aarch64/libjava.so", "java")
        )
        a.files["runtimes/jre-8/bin-arm64.tar.xz"] = TestTar.gzipped(
            entry("bin/java", "#!java", exec = true), entry("lib/aarch64/server/libjvm.so", "jvm"), entry("lib/aarch64/jli/libjli.so", "jli")
        )
        val calls = ArrayList<String>()
        val rt = installer(a) { pack, jar -> calls.add(pack.name + "->" + jar.name); jar.writeText("unpacked"); 0 }.ensure(8)
        assertEquals(listOf("rt.jar.pack->rt.jar"), calls)
        assertEquals("unpacked", File(rt.home, "lib/rt.jar").readText())
        assertFalse(File(rt.home, "lib/rt.jar.pack").exists())
        assertEquals(8, rt.release.major)
    }

    @Test fun aFailedPackConversionStopsTheInstallation() {
        val a = FakeAssets()
        a.put("runtimes/jre-8/version", "s1")
        a.files["runtimes/jre-8/universal.tar.xz"] = TestTar.gzipped(
            entry("release", "JAVA_VERSION=\"1.8.0_392\"\nOS_ARCH=\"aarch64\"\n"), entry("lib/rt.jar.pack", "p"), entry("lib/aarch64/libjava.so", "j")
        )
        a.files["runtimes/jre-8/bin-arm64.tar.xz"] = TestTar.gzipped(
            entry("bin/java", "x", exec = true), entry("lib/aarch64/server/libjvm.so", "v"), entry("lib/aarch64/jli/libjli.so", "l")
        )
        for (failure in listOf<(File, File) -> Int>({ _, _ -> 1 }, { _, _ -> 0 } /* exits fine but writes nothing */, { _, _ -> throw IOException("no tool") })) {
            try { installer(a, failure).ensure(8); fail() } catch (e: IOException) {
                assertTrue(e.message, e.message!!.contains("rt.jar.pack"))
            }
            assertFalse(File(root, "jre-8").exists())
            assertFalse(File(root, "jre-8.new").exists())
        }
    }

    @Test fun aRuntimeThatReportsAnotherJavaVersionIsRefused() {
        try { installer(java17(javaVersion = "21.0.1")).ensure(17); fail() } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("21"))
        }
        assertFalse(File(root, "jre-17").exists())
        assertFalse(File(root, "jre-17.new").exists())
    }

    @Test fun anIncompleteRuntimeIsRefused() {
        val a = java17()
        a.files["runtimes/jre-17/bin-arm64.tar.xz"] = TestTar.gzipped(entry("bin/java", "x", exec = true))
        try { installer(a).ensure(17); fail() } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("incomplete"))
        }
        assertFalse(File(root, "jre-17").exists())
    }

    @Test fun aMissingPackForThisPhoneIsSaidClearly() {
        val a = java17()
        a.files.remove("runtimes/jre-17/bin-arm64.tar.xz")
        try { installer(a).ensure(17); fail() } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("no Java 17"))
        }
        try { installer(a).ensure(25); fail() } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("does not contain Java 25"))
        }
    }

    @Test fun cancellingLeavesNothingBehind() {
        val a = java17()
        try { installer(a).ensure(17, isCancelled = { true }); fail() } catch (e: TaskCancelledException) { }
        assertFalse(File(root, "jre-17").exists())
        assertFalse(File(root, "jre-17.new").exists())
    }

    @Test fun anArchiveThatTriesToLeaveTheFolderIsRefused() {
        val a = java17()
        a.files["runtimes/jre-17/universal.tar.xz"] = TestTar.gzipped(entry("../escape.txt", "x"))
        try { installer(a).ensure(17); fail() } catch (e: IOException) { }
        assertFalse(File(tmp, "escape.txt").exists())
        assertFalse(File(root, "jre-17").exists())
    }

    @Test fun progressIsReported() {
        val messages = ArrayList<String>()
        installer(java17()).ensure(17, onProgress = { messages.add(it) })
        assertTrue(messages.any { it.contains("universal.tar.xz") })
        assertTrue(messages.any { it.contains("bin-arm64.tar.xz") })
    }

    @Test fun aRuntimeWithoutAVersionFileIsNotOffered() {
        val a = java17()
        a.put("runtimes/jre-11/universal.tar.xz", "u")
        a.put("runtimes/jre-11/bin-arm64.tar.xz", "b")   // both packs, but nothing says which build they are
        assertEquals(listOf(17), installer(a).bundledMajors())
    }

    @Test fun aToolThatFailsIsNotTrustedEvenIfItLeftAFileBehind() {
        try {
            installer(javaEight()) { _, jar -> jar.writeText("half a jar"); 3 }.ensure(8)
            fail()
        } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("rt.jar.pack"))
        }
        assertFalse(File(root, "jre-8").exists())
        assertFalse(File(root, "jre-8.new").exists())
    }

    @Test fun whenBothPacksHoldTheSameFileTheOneForThisPhoneWins() {
        val a = java17(
            extraUniversal = listOf(entry("lib/both.so", "from-universal")),
            extraBin = listOf(entry("lib/both.so", "from-bin"))
        )
        val rt = installer(a).ensure(17)
        assertEquals("from-bin", File(rt.layout.libDir, "both.so").readText())
    }

    @Test fun theReleaseFileMayLiveBelowTheJreFolder() {
        val rt = installer(javaEight(belowJre = true)).ensure(8)
        assertEquals(File(root, "jre-8/jre"), rt.layout.javaHome)
        assertEquals(8, rt.release.major)
        assertEquals("jar from rt.jar.pack", File(rt.home, "jre/lib/rt.jar").readText())
        assertFalse(File(rt.home, "jre/lib/rt.jar.pack").exists())
    }

    @Test fun leftoversOfAnInterruptedUnpackAreNotKept() {
        File(root, "jre-17.new").mkdirs()
        File(root, "jre-17.new/stale.txt").writeText("junk")
        val rt = installer(java17()).ensure(17)
        assertFalse(File(rt.home, "stale.txt").exists())
        assertFalse(File(root, "jre-17.new").exists())
    }
}
