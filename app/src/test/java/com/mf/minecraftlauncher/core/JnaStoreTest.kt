package com.mf.minecraftlauncher.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class JnaStoreTest {
    private lateinit var tmp: File
    private lateinit var root: File

    @Before fun setUp() {
        tmp = Files.createTempDirectory("jna-test").toFile()
        root = File(tmp, "jna")
    }

    @After fun tearDown() { FileTrees.delete(tmp) }

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { z ->
            for ((name, content) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(content.toByteArray())
                z.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun assets(stamp: String = "s1", vararg entries: Pair<String, String>): FakeAssets = FakeAssets().apply {
        put("runtimes/jna/version", stamp)
        files[JnaStore.ZIP_ASSET] = zip(
            *(if (entries.isEmpty()) arrayOf(
                "jna/5.13.0/libjnidispatch.so" to "native-5.13.0-$stamp",
                "jna/5.15.0/libjnidispatch.so" to "native-5.15.0-$stamp",
                "jna/4.4.0/libjnidispatch.so" to "native-4.4.0-$stamp"
            ) else entries)
        )
    }

    @Test fun unpacksOneFolderPerJnaVersion() {
        val store = JnaStore(assets(), root)
        assertTrue(store.isBundled())
        assertTrue(store.ensure())
        assertEquals("native-5.13.0-s1", File(store.dirFor("5.13.0")!!, "libjnidispatch.so").readText())
        assertEquals("native-5.15.0-s1", File(store.dirFor("5.15.0")!!, "libjnidispatch.so").readText())
        assertNotNull(store.dirFor("4.4.0"))
        assertEquals(File(root, "5.13.0"), store.dirFor("5.13.0"))
        assertFalse(File(tmp, "jna.new").exists())
    }

    @Test fun aVersionTheAppDoesNotCarryHasNoFolder() {
        val store = JnaStore(assets(), root).also { it.ensure() }
        assertNull(store.dirFor("5.14.0"))
        assertNull(store.dirFor("9.9.9"))
    }

    @Test fun oddVersionTextsGetNoFolder() {
        val store = JnaStore(assets(), root).also { it.ensure() }
        for (bad in listOf("", ".", "..", "../jna/5.13.0", "5.13.0/..", "5", "5.13.0-beta", "a.b", "5.13.0\u0000", "5..13")) {
            assertNull("'$bad'", store.dirFor(bad))
        }
    }

    @Test fun aCurrentCopyIsNotUnpackedAgain() {
        val a = assets()
        val store = JnaStore(a, root)
        assertTrue(store.ensure())
        val opened = a.opened
        assertFalse(store.ensure())
        assertEquals("only the version file was read", opened + 1, a.opened)
    }

    @Test fun aNewPackReplacesTheOldFilesCompletely() {
        JnaStore(assets("s1"), root).ensure()
        File(root, "stale.txt").writeText("old")
        val newer = assets("s2", "jna/5.13.0/libjnidispatch.so" to "native-5.13.0-s2")
        assertTrue(JnaStore(newer, root).ensure())
        val store = JnaStore(newer, root)
        assertEquals("native-5.13.0-s2", File(store.dirFor("5.13.0")!!, "libjnidispatch.so").readText())
        assertNull("versions that are gone from the pack are gone", store.dirFor("5.15.0"))
        assertFalse(File(root, "stale.txt").exists())
    }

    @Test fun onlyTheExpectedFilesAreTakenFromTheZip() {
        val a = assets(
            "s1",
            "jna/5.13.0/libjnidispatch.so" to "ok",
            "jna/readme.txt" to "ignored",
            "jna/5.13.0/other.so" to "ignored",
            "other/5.1.0/libjnidispatch.so" to "ignored",
            "jna/5.13.0/deeper/libjnidispatch.so" to "ignored",
            "jna/../escape/libjnidispatch.so" to "ignored",
            "jna/../../escape.so" to "ignored",
            "/jna/5.14.0/libjnidispatch.so" to "ignored",
            "jna/x.y/libjnidispatch.so" to "ignored"
        )
        JnaStore(a, root).ensure()
        assertEquals(listOf("5.13.0"), root.list()!!.filter { it != ".mycraft-installed" }.sorted())
        assertEquals(listOf("libjnidispatch.so"), File(root, "5.13.0").list()!!.toList())
        assertEquals("a file with another name must not end up as the library", "ok", File(File(root, "5.13.0"), "libjnidispatch.so").readText())
        assertFalse(File(tmp, "escape").exists())
        assertFalse(File(tmp, "escape.so").exists())
    }

    @Test fun aMissingPackOrVersionMeansTheAppIsIncomplete() {
        val noVersion = assets().also { it.files.remove("runtimes/jna/version") }
        try { JnaStore(noVersion, root).ensure(); fail() } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("incomplete"))
        }
        assertFalse(JnaStore(noVersion, root).isBundled())
        val noZip = assets().also { it.files.remove(JnaStore.ZIP_ASSET) }
        assertFalse(JnaStore(noZip, root).isBundled())
        val blank = assets("  \n")
        try { JnaStore(blank, root).ensure(); fail() } catch (e: IOException) { }
        assertFalse(root.exists())
    }

    @Test fun somethingThatIsNotAZipIsRefusedAndLeavesNothingBehind() {
        val a = assets()
        a.files[JnaStore.ZIP_ASSET] = ByteArray(300) { (it * 7).toByte() }
        try { JnaStore(a, root).ensure(); fail() } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("no native library"))
        }
        assertFalse(root.exists())
        assertFalse(File(tmp, "jna.new").exists())
    }

    @Test fun aZipWithoutAnyNativeLibraryIsRefused() {
        val a = assets("s1", "jna/readme.txt" to "nothing useful")
        try { JnaStore(a, root).ensure(); fail() } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("no native library"))
        }
        assertFalse(root.exists())
    }

    @Test fun cancellingLeavesNothingBehind() {
        try { JnaStore(assets(), root).ensure { true }; fail() } catch (e: TaskCancelledException) { }
        assertFalse(root.exists())
        assertFalse(File(tmp, "jna.new").exists())
    }

    @Test fun aPackWithFarTooManyEntriesIsRefused() {
        val entries = (1..600).map { "jna/$it.0/libjnidispatch.so" to "x" }.toTypedArray()
        val a = assets("s1", *entries)
        try { JnaStore(a, root).ensure(); fail() } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("not as expected"))
        }
        assertFalse(root.exists())
        assertFalse(File(tmp, "jna.new").exists())
    }

    @Test fun theLimitOnTheNumberOfEntriesIsExact() {
        val atLimit = assets("s1", *(1..500).map { "jna/$it.0/libjnidispatch.so" to "x" }.toTypedArray())
        assertTrue(JnaStore(atLimit, root).ensure())
        assertNotNull(JnaStore(atLimit, root).dirFor("500.0"))

        val over = File(tmp, "over/jna")
        val tooMany = assets("s1", *(1..501).map { "jna/$it.0/libjnidispatch.so" to "x" }.toTypedArray())
        try { JnaStore(tooMany, over).ensure(); fail() } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("not as expected"))
        }
        assertFalse(over.exists())
    }

    private fun zipOfOneBigLibrary(bytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("jna/5.13.0/libjnidispatch.so"))
            z.write(ByteArray(bytes))
            z.closeEntry()
        }
        return out.toByteArray()
    }

    @Test fun theLimitOnTheUnpackedSizeIsExactAndNothingIsLeftBehind() {
        val limit = 64 * 1024 * 1024
        val fits = FakeAssets().apply { put("runtimes/jna/version", "s1"); files[JnaStore.ZIP_ASSET] = zipOfOneBigLibrary(limit) }
        assertTrue(JnaStore(fits, root).ensure())
        assertEquals(limit.toLong(), File(root, "5.13.0/libjnidispatch.so").length())

        val over = File(tmp, "over/jna")
        val bigger = FakeAssets().apply { put("runtimes/jna/version", "s1"); files[JnaStore.ZIP_ASSET] = zipOfOneBigLibrary(limit + 1) }
        try { JnaStore(bigger, over).ensure(); fail() } catch (e: IOException) {
            assertTrue(e.message, e.message!!.contains("larger than expected"))
        }
        assertFalse(over.exists())
        assertFalse(File(tmp, "over/jna.new").exists())
    }

    @Test fun leftoversOfAnInterruptedUnpackAreNotKept() {
        File(tmp, "jna.new").mkdirs()
        File(tmp, "jna.new/junk.txt").writeText("junk")
        JnaStore(assets(), root).ensure()
        assertFalse(File(root, "junk.txt").exists())
        assertFalse(File(tmp, "jna.new").exists())
    }

    // ---- which JNA a game uses ---------------------------------------------------------------------------------

    private val sha = "0123456789abcdef0123456789abcdef01234567"

    private fun lib(name: String): String {
        val path = MavenName.parse(name)!!.relativePath()
        return """{"name":"$name","downloads":{"artifact":{"path":"$path","sha1":"$sha","size":10,"url":"https://libraries.minecraft.net/$path"}}}"""
    }

    private fun version(vararg libraries: String): VersionMetadata =
        VersionParser.parse(parseJsonObject("""{"id":"t1","mainClass":"m","libraries":[${libraries.joinToString(",")}]}"""))

    @Test fun anOldJnaIsReplacedByTheEnginesAndSoItsNativePartIsThatOne() {
        assertEquals("5.13.0", JnaStore.versionUsedBy(version(lib("net.java.dev.jna:jna:5.12.1"))))
        assertEquals("5.13.0", JnaStore.versionUsedBy(version(lib("net.java.dev.jna:jna:4.4.0"))))
        assertEquals("5.13.0", JnaStore.versionUsedBy(version(lib("net.java.dev.jna:jna:3.4.0"))))
    }

    @Test fun aNewerJnaKeepsItsOwnVersion() {
        assertEquals("5.13.0", JnaStore.versionUsedBy(version(lib("net.java.dev.jna:jna:5.13.0"))))
        assertEquals("5.15.0", JnaStore.versionUsedBy(version(lib("net.java.dev.jna:jna:5.15.0"))))
        assertEquals("5.17.0", JnaStore.versionUsedBy(version(lib("net.java.dev.jna:jna:5.17.0"))))
    }

    @Test fun gamesWithoutJnaNeedNoNativePart() {
        assertNull(JnaStore.versionUsedBy(version(lib("com.google.guava:guava:33.0.0-jre"))))
        assertNull(JnaStore.versionUsedBy(version()))
    }

    @Test fun otherLibrariesThatMerelyMentionJnaAreNotMistakenForIt() {
        assertNull(JnaStore.versionUsedBy(version(lib("net.java.dev.jna:jna-platform:5.15.0"), lib("com.example:jna:5.15.0"))))
        assertEquals("5.15.0", JnaStore.versionUsedBy(version(lib("net.java.dev.jna:jna-platform:5.9.0"), lib("net.java.dev.jna:jna:5.15.0"))))
    }
}
