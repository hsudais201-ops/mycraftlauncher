package com.mf.minecraftlauncher.core

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Tests of RunMarker, LogTail and InstalledVersions on real temporary folders. */
class RunSupportTest {
    private lateinit var dir: File

    @Before fun setUp() { dir = Files.createTempDirectory("runsupport").toFile() }
    @After fun tearDown() { dir.deleteRecursively() }

    // ---- RunMarker ----

    private fun marker() = RunMarker(File(dir, "logs/run.marker"))

    @Test fun markerRoundTrips() {
        val m = marker()
        assertNull(m.read())
        m.begin(RunMark(4242, "1.21.4", 1_700_000_000_123L))
        assertEquals(RunMark(4242, "1.21.4", 1_700_000_000_123L), m.read())
        assertFalse("no temp file left behind", File(dir, "logs/run.marker.tmp").exists())
    }

    @Test fun markerEndRemovesIt() {
        val m = marker()
        m.begin(RunMark(1, "1.8.9", 0))
        m.end()
        assertNull(m.read())
        assertEquals(RunOutcome.NothingToReport, m.check { true })
        m.end() // ending twice is fine
    }

    @Test fun beginReplacesAnOlderMarker() {
        val m = marker()
        m.begin(RunMark(1, "1.8.9", 5))
        m.begin(RunMark(2, "1.12.2", 6))
        assertEquals(RunMark(2, "1.12.2", 6), m.read())
    }

    @Test fun beginRefusesNonsense() {
        val m = marker()
        for (bad in listOf(RunMark(0, "1.8", 0), RunMark(-3, "1.8", 0), RunMark(5, "../x", 0), RunMark(5, "", 0), RunMark(5, "1.8", -1))) {
            try { m.begin(bad); fail("accepted $bad") } catch (e: IllegalArgumentException) { }
        }
        assertNull(m.read())
    }

    @Test fun checkTellsRunningFromVanished() {
        val m = marker()
        m.begin(RunMark(777, "1.20.1", 9))
        val asked = ArrayList<Int>()
        assertEquals(RunOutcome.StillRunning(RunMark(777, "1.20.1", 9)), m.check { asked += it; true })
        assertEquals(RunOutcome.Vanished(RunMark(777, "1.20.1", 9)), m.check { asked += it; false })
        assertEquals(listOf(777, 777), asked)
        assertNotNull("check alone does not remove the marker", m.read())
    }

    @Test fun checkWithoutMarkerDoesNotAskAboutProcesses() {
        assertEquals(RunOutcome.NothingToReport, marker().check { fail("asked"); false })
    }

    @Test fun brokenMarkersAreNoMarkerAndAreRemoved() {
        val file = File(dir, "logs/run.marker")
        file.parentFile.mkdirs()
        val broken = listOf(
            "",
            "garbage",
            "pid=1\nversion=1.8\n",
            "pid=1\nversion=1.8\nstarted=2\nextra=3\n",
            "pid=abc\nversion=1.8\nstarted=2\n",
            "pid=0\nversion=1.8\nstarted=2\n",
            "pid=5\nversion=../evil\nstarted=2\n",
            "pid=5\nversion=1.8\nstarted=-2\n",
            "pid=5\npid=6\nversion=1.8\nstarted=2\n",
            "=5\nversion=1.8\nstarted=2\n",
            "pid=5\nversion=1.8\nstarted=2\n" + "x".repeat(2000)
        )
        for (text in broken) {
            file.writeText(text)
            val m = RunMarker(file)
            assertNull("accepted <$text>", m.read())
            assertEquals(RunOutcome.NothingToReport, m.check { fail("asked about a broken marker"); true })
            assertFalse("broken marker removed", file.exists())
        }
    }

    @Test fun markerFileMayEndWithoutNewline() {
        val file = File(dir, "logs/run.marker")
        file.parentFile.mkdirs()
        file.writeText("pid=5\nversion=1.8\nstarted=2")
        assertEquals(RunMark(5, "1.8", 2), RunMarker(file).read())
    }

    // ---- LogTail.read ----

    private fun log(text: String): File = File(dir, "x.log").also { it.writeText(text) }

    @Test fun readMissingFileIsEmpty() {
        assertEquals("", LogTail.read(File(dir, "nope.log")))
        assertEquals("", LogTail.read(dir))
    }

    @Test fun readSmallFileWhole() {
        assertEquals("a\nb\nc", LogTail.read(log("a\nb\nc\n")))
        assertEquals("a\nb\nc", LogTail.read(log("a\r\nb\r\nc")))
        assertEquals("", LogTail.read(log("")))
    }

    @Test fun readKeepsOnlyTheLastLines() {
        val text = (1..500).joinToString("\n") { "line $it" } + "\n"
        val out = LogTail.read(log(text), maxLines = 3)
        assertEquals("line 498\nline 499\nline 500", out)
        assertEquals(200, LogTail.read(log(text)).split('\n').size)
    }

    @Test fun readDropsTheCutFirstLine() {
        val text = (1..100).joinToString("\n") { "line number $it" } + "\n"
        val out = LogTail.read(log(text), maxBytes = 100, maxLines = 1000)
        val lines = out.split('\n')
        assertTrue(lines.size in 3..8)
        assertTrue("every kept line is whole: $lines", lines.all { it.matches(Regex("line number \\d+")) })
        assertEquals("line number 100", lines.last())
    }

    @Test fun readExactlyAtTheLimitKeepsEverything() {
        val text = "abc\ndef\n"
        assertEquals("abc\ndef", LogTail.read(log(text), maxBytes = text.length))
    }

    @Test fun readOneHugeLineGivesEmpty() {
        assertEquals("", LogTail.read(log("x".repeat(1000)), maxBytes = 100))
    }

    @Test fun readReplacesControlCharacters() {
        val out = LogTail.read(log("a\u001b[31mred\u0000\tb\n"))
        assertEquals("a?[31mred?\tb", out)
    }

    @Test fun readDecodesUtf8() {
        assertEquals("Grüße ☃", LogTail.read(log("Grüße ☃\n")))
    }

    @Test fun readRejectsBadLimits() {
        for ((b, l) in listOf(0 to 5, 5 to 0, -1 to 5)) {
            try { LogTail.read(log("a"), b, l); fail() } catch (e: IllegalArgumentException) { }
        }
    }

    // ---- LogTail.explain ----

    @Test fun explainSignals() {
        assertTrue(LogTail.explain(9, true, "").contains("ran out of memory"))
        assertTrue(LogTail.explain(11, true, "").contains("signal 11"))
        assertTrue(LogTail.explain(6, true, "").contains("signal 6"))
        assertTrue(LogTail.explain(15, true, "").contains("signal 15"))
        assertFalse("a signal is not an exit code", LogTail.explain(9, true, "").contains("exit code"))
    }

    @Test fun explainJavaProblems() {
        assertTrue(LogTail.explain(1, false, "x\nException in thread \"main\" java.lang.OutOfMemoryError: Java heap space").contains("ran out of memory"))
        assertTrue(LogTail.explain(1, false, "Error: Could not create the Java Virtual Machine.").contains("lower it in Settings"))
        assertTrue(LogTail.explain(1, false, "Error occurred during initialization of VM").contains("lower it in Settings"))
        assertTrue(LogTail.explain(1, false, "Could not reserve enough space for object heap").contains("lower it in Settings"))
        assertTrue(LogTail.explain(1, false, "java.lang.UnsatisfiedLinkError: dlopen failed").contains("native library"))
    }

    @Test fun explainPlainExits() {
        assertEquals("The game closed normally.", LogTail.explain(0, false, "all fine"))
        assertTrue(LogTail.explain(1, false, "nothing special").contains("exit code 1"))
        assertTrue(LogTail.explain(255, false, "").contains("exit code 255"))
    }

    @Test fun explainNormalExitStaysNormalEvenIfLogMentionsAProblemEarlier() {
        // a game can log a caught OutOfMemoryError and still end with 0
        assertEquals("The game closed normally.", LogTail.explain(0, false, "java.lang.OutOfMemoryError"))
        assertEquals("The game closed normally.", LogTail.explain(0, false, "java.lang.UnsatisfiedLinkError"))
    }

    // ---- InstalledVersions ----

    private fun version(id: String, jar: Boolean = true) {
        File(dir, "versions/$id").mkdirs()
        File(dir, "versions/$id/$id.json").writeText("{}")
        if (jar) File(dir, "versions/$id/$id.jar").writeText("jar")
    }

    @Test fun listIsEmptyWithoutVersionsFolder() {
        assertEquals(emptyList<InstalledVersion>(), InstalledVersions.list(dir))
    }

    @Test fun listFindsVersionsWithAJsonOnly() {
        version("1.8.9")
        version("1.12.2", jar = false)
        File(dir, "versions/no_json").mkdirs()
        File(dir, "versions/no_json/other.txt").writeText("x")
        File(dir, "versions/version_manifest_v2.json").writeText("{}")
        File(dir, "versions/bad name").mkdirs()
        File(dir, "versions/bad name/bad name.json").writeText("{}")
        File(dir, "instances/1.8.9/saves").mkdirs()
        val list = InstalledVersions.list(dir)
        assertEquals(listOf("1.12.2", "1.8.9"), list.map { it.id })
        assertEquals(InstalledVersion("1.12.2", hasGameJar = false, hasWorlds = false), list[0])
        assertEquals(InstalledVersion("1.8.9", hasGameJar = true, hasWorlds = true), list[1])
    }

    @Test fun listOrdersNumbersByValue() {
        for (id in listOf("1.9", "1.10", "1.21.4", "1.8.9", "1.21", "24w14a", "24w09a")) version(id)
        assertEquals(
            listOf("24w14a", "24w09a", "1.21.4", "1.21", "1.10", "1.9", "1.8.9"),
            InstalledVersions.list(dir).map { it.id }
        )
    }

    @Test fun naturalCompareBasics() {
        assertTrue(InstalledVersions.naturalCompare("1.9", "1.10") < 0)
        assertTrue(InstalledVersions.naturalCompare("1.10", "1.9") > 0)
        assertEquals(0, InstalledVersions.naturalCompare("1.8", "1.8"))
        assertTrue(InstalledVersions.naturalCompare("1.8", "1.8.9") < 0)
        assertTrue(InstalledVersions.naturalCompare("1.08", "1.9") < 0)
        assertEquals(0, InstalledVersions.naturalCompare("1.08", "1.8"))
        assertTrue(InstalledVersions.naturalCompare("a", "b") < 0)
        assertTrue(InstalledVersions.naturalCompare("1.0", "1.00001") < 0)
    }

    @Test fun removeDeletesTheVersionButKeepsWorldsAndSharedFiles() {
        version("1.8.9")
        File(dir, "versions/1.8.9/natives").mkdirs()
        File(dir, "versions/1.8.9/natives/a.so").writeText("x")
        File(dir, "instances/1.8.9/saves/World1").mkdirs()
        File(dir, "instances/1.8.9/saves/World1/level.dat").writeText("world")
        File(dir, "libraries/a/b.jar").also { it.parentFile.mkdirs() }.writeText("lib")
        File(dir, "assets/objects/aa/aabb").also { it.parentFile.mkdirs() }.writeText("asset")
        version("1.12.2")

        val result = InstalledVersions.remove(dir, "1.8.9")

        assertEquals(RemoveResult(removedEntries = 5, instanceKept = true), result)
        assertFalse(File(dir, "versions/1.8.9").exists())
        assertEquals("world", File(dir, "instances/1.8.9/saves/World1/level.dat").readText())
        assertTrue(File(dir, "libraries/a/b.jar").isFile)
        assertTrue(File(dir, "assets/objects/aa/aabb").isFile)
        assertTrue("other versions untouched", File(dir, "versions/1.12.2/1.12.2.json").isFile)
    }

    @Test fun removeReportsWhenThereWereNoWorlds() {
        version("1.8.9")
        assertFalse(InstalledVersions.remove(dir, "1.8.9").instanceKept)
    }

    @Test fun removeOfUnknownVersionDoesNothing() {
        version("1.8.9")
        assertEquals(RemoveResult(0, false), InstalledVersions.remove(dir, "1.7.10"))
        assertTrue(File(dir, "versions/1.8.9/1.8.9.json").isFile)
    }

    @Test fun removeRefusesBadIds() {
        for (bad in listOf("", ".", "..", "../instances", "a/b", "a\\b", "x y")) {
            try { InstalledVersions.remove(dir, bad); fail("accepted <$bad>") } catch (e: IllegalArgumentException) { }
        }
    }

    @Test fun removeNeverFollowsASymbolicLinkIntoAWorld() {
        File(dir, "instances/evil/saves/W").mkdirs()
        File(dir, "instances/evil/saves/W/level.dat").writeText("precious")
        File(dir, "versions").mkdirs()
        Files.createSymbolicLink(File(dir, "versions/evil").toPath(), File(dir, "instances/evil").toPath())

        InstalledVersions.remove(dir, "evil")

        assertFalse("the link is gone", Files.isSymbolicLink(File(dir, "versions/evil").toPath()))
        assertEquals("precious", File(dir, "instances/evil/saves/W/level.dat").readText())
    }

    @Test fun removeNeverFollowsALinkInsideTheVersionFolder() {
        File(dir, "instances/keep/saves").mkdirs()
        File(dir, "instances/keep/saves/level.dat").writeText("precious")
        version("1.8.9")
        Files.createSymbolicLink(File(dir, "versions/1.8.9/link").toPath(), File(dir, "instances/keep").toPath())

        InstalledVersions.remove(dir, "1.8.9")

        assertFalse(File(dir, "versions/1.8.9").exists())
        assertEquals("precious", File(dir, "instances/keep/saves/level.dat").readText())
    }
}
