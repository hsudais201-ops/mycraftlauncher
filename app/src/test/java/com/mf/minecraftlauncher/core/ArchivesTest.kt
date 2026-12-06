package com.mf.minecraftlauncher.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class ArchivesTest {
    private lateinit var base: File
    private lateinit var root: File
    private lateinit var outside: File

    @Before fun setUp() {
        base = Files.createTempDirectory("arch").toFile().canonicalFile
        root = File(base, "runtime").apply { mkdirs() }
        outside = File(base, "outside").apply { mkdirs() }
    }

    @After fun tearDown() { base.deleteRecursively() }

    private class E(val kind: String, val name: String, val data: ByteArray = ByteArray(0), val target: String? = null, val mode: Int = 420)

    private fun tar(vararg entries: E): ByteArray {
        val bytes = ByteArrayOutputStream()
        TarArchiveOutputStream(bytes).use { out ->
            out.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            for (e in entries) {
                val entry = when (e.kind) {
                    "dir" -> TarArchiveEntry(e.name.let { if (it.endsWith("/")) it else "$it/" }, true)
                    "sym" -> TarArchiveEntry(e.name, TarArchiveEntry.LF_SYMLINK, true).also { it.linkName = e.target }
                    "hard" -> TarArchiveEntry(e.name, TarArchiveEntry.LF_LINK, true).also { it.linkName = e.target }
                    else -> TarArchiveEntry(e.name, true).also { it.size = e.data.size.toLong() }
                }
                entry.mode = e.mode
                out.putArchiveEntry(entry)
                if (e.kind == "file") out.write(e.data)
                out.closeArchiveEntry()
            }
        }
        return bytes.toByteArray()
    }

    private val link: (String, File) -> Unit = { target, file -> Files.createSymbolicLink(file.toPath(), File(target).toPath()) }
    private fun extractor(maxEntries: Int = 1000, maxBytes: Long = 1L shl 30) = TarExtractor(link, maxEntries, maxBytes)
    private fun run(data: ByteArray, ex: TarExtractor = extractor(), cancelled: () -> Boolean = { false }) =
        ex.extract(ByteArrayInputStream(data), root, cancelled)

    @Test fun extractsTypicalRuntimeLayout() {
        val java = "binary".toByteArray()
        val result = run(tar(
            E("dir", "./"), E("dir", "./bin/"), E("file", "./bin/java", java, mode = 493),
            E("dir", "./lib/server/"), E("file", "./lib/server/libjvm.so", "jvm".toByteArray()),
            E("sym", "./lib/libjvm.so", target = "server/libjvm.so"),
            E("sym", "./lib/server/libjsig.so", target = "../libjsig.so"), E("file", "./lib/libjsig.so", "sig".toByteArray())
        ))
        assertEquals(3, result.files)
        assertEquals(2, result.links)
        assertArrayEquals(java, File(root, "bin/java").readBytes())
        assertTrue("exec bit kept", File(root, "bin/java").canExecute())
        assertEquals("jvm", File(root, "lib/libjvm.so").readText())
        assertEquals("sig", File(root, "lib/server/libjsig.so").readText())
    }

    @Test fun hostilePathStopsExtractionAndWritesNothingOutside() {
        try { run(tar(E("file", "ok.txt", "1".toByteArray()), E("file", "../outside/pwned.txt", "x".toByteArray()))); fail() } catch (e: IOException) { }
        assertFalse(File(outside, "pwned.txt").exists())
        assertTrue(File(root, "ok.txt").isFile)
    }

    @Test fun absoluteAndEmptyNamesAreRefused() {
        for (name in listOf("/etc/evil", "a/../../evil", "./../evil")) {
            try { run(tar(E("file", name, "x".toByteArray()))); fail("accepted $name") } catch (e: IOException) { }
        }
    }

    @Test fun unsafeLinksAreRefused() {
        for (target in listOf("/system/lib64/libc.so", "../../outside", "../../../etc/passwd")) {
            try { run(tar(E("sym", "lib/x.so", target = target))); fail("accepted link to $target") } catch (e: IOException) { }
        }
        assertFalse(File(root, "lib/x.so").exists())
    }

    @Test fun linkPlantedOnDiskCannotBeUsedToEscape() {
        Files.createSymbolicLink(File(root, "mods").toPath(), outside.toPath())
        try { run(tar(E("file", "mods/evil.jar", "x".toByteArray()))); fail("wrote through a link") } catch (e: IOException) { }
        assertFalse(File(outside, "evil.jar").exists())
    }

    @Test fun entryAfterLinkInsideArchiveCannotEscape() {
        // a link to a folder inside the root is fine, but nothing may be written through "link/../.."
        try { run(tar(E("dir", "a"), E("sym", "l", target = "a"), E("file", "l/../../escape.txt", "x".toByteArray()))); fail() } catch (e: IOException) { }
        assertFalse(File(base, "escape.txt").exists())
    }

    @Test fun existingFilesAreOverwrittenAndExistingLinksReplaced() {
        File(root, "lib").mkdirs()
        File(root, "lib/a.txt").writeText("old")
        run(tar(E("file", "lib/a.txt", "new".toByteArray()), E("file", "lib/t1", "1".toByteArray()), E("sym", "lib/l", target = "t1")))
        run(tar(E("file", "lib/t2", "2".toByteArray()), E("sym", "lib/l", target = "t2")))
        assertEquals("new", File(root, "lib/a.txt").readText())
        assertEquals("2", File(root, "lib/l").readText())
    }

    @Test fun limitsStopBombs() {
        try { run(tar(E("file", "a", "1".toByteArray()), E("file", "b", "1".toByteArray())), extractor(maxEntries = 1)); fail() } catch (e: IOException) { }
        try { run(tar(E("file", "big", ByteArray(5000))), extractor(maxBytes = 1000)); fail() } catch (e: IOException) { }
    }

    @Test fun cancellationStopsAndHardLinksAreSkipped() {
        val r = run(tar(E("file", "a", "1".toByteArray()), E("hard", "h", target = "a"), E("hard", "dangling", target = "missing")))
        assertEquals(2, r.files); assertEquals(1, r.skipped)
        assertEquals("hard link must be a real copy, not an empty file", "1", File(root, "h").readText())
        assertFalse(File(root, "dangling").exists())
        try { run(tar(E("file", "z", "1".toByteArray())), cancelled = { true }); fail() } catch (e: TaskCancelledException) { }
    }

    @Test fun safetyHelpersDirectly() {
        val dir = File(root, "lib/server").apply { mkdirs() }
        val l = File(dir, "libjsig.so")
        assertTrue(ArchiveSafety.isLinkTargetSafe(root, l, "libjvm.so"))
        assertTrue(ArchiveSafety.isLinkTargetSafe(root, l, "../libjsig.so"))
        assertTrue(ArchiveSafety.isLinkTargetSafe(root, l, "../.."))
        assertFalse(ArchiveSafety.isLinkTargetSafe(root, l, "../../.."))
        assertFalse(ArchiveSafety.isLinkTargetSafe(root, l, "../../../runtime-evil/x"))
        assertFalse(ArchiveSafety.isLinkTargetSafe(root, l, ""))
        assertFalse(ArchiveSafety.isLinkTargetSafe(root, l, "a\u0000b"))
        for (name in listOf("../x", "a/..", ".", "./", "/abs", "", "a\u0000b")) {
            try { ArchiveSafety.resolveLinkEntry(root, name); fail("accepted link name $name") } catch (e: IOException) { }
        }
        // a sibling folder that merely starts with the root's name is outside
        try { ArchiveSafety.resolveEntry(root, "../runtime-evil/f"); fail() } catch (e: IOException) { }
    }
}
