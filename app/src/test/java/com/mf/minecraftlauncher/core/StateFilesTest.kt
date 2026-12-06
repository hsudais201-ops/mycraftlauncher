package com.mf.minecraftlauncher.core

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** ExitReport, KeyValueText and SettingRanges. */
class StateFilesTest {
    private lateinit var dir: File

    @Before fun setUp() { dir = Files.createTempDirectory("state").toFile() }
    @After fun tearDown() { dir.deleteRecursively() }

    private fun report() = ExitReport(File(dir, "logs/last-exit"))

    // ---- ExitReport ----

    @Test fun reportRoundTripsAndIsTakenOnce() {
        val r = report()
        assertNull(r.take())
        r.write(ExitInfo("1.21.4", 1, false, 1_700_000_000_000L))
        assertEquals(ExitInfo("1.21.4", 1, false, 1_700_000_000_000L), r.take())
        assertNull("taken once", r.take())
        assertFalse(File(dir, "logs/last-exit").exists())
        assertFalse(File(dir, "logs/last-exit.tmp").exists())
    }

    @Test fun reportKeepsSignalsAndNegativeCodes() {
        val r = report()
        r.write(ExitInfo("1.8.9", 11, true, 5))
        assertEquals(ExitInfo("1.8.9", 11, true, 5), r.take())
        r.write(ExitInfo("1.8.9", -1, false, 0))
        assertEquals(ExitInfo("1.8.9", -1, false, 0), r.take())
    }

    @Test fun newerReportReplacesOlder() {
        val r = report()
        r.write(ExitInfo("1.8.9", 0, false, 1))
        r.write(ExitInfo("1.12.2", 3, false, 2))
        assertEquals(ExitInfo("1.12.2", 3, false, 2), r.take())
    }

    @Test fun reportRefusesNonsense() {
        val r = report()
        for (bad in listOf(ExitInfo("../x", 0, false, 0), ExitInfo("", 0, false, 0), ExitInfo("1.8", 0, false, -1))) {
            try { r.write(bad); fail("accepted $bad") } catch (e: IllegalArgumentException) { }
        }
        assertNull(r.take())
    }

    @Test fun brokenReportsAreNothingAndAreRemoved() {
        val file = File(dir, "logs/last-exit")
        file.parentFile.mkdirs()
        val broken = listOf(
            "",
            "junk",
            "version=1.8\nexit=0\nsignal=false\n",
            "version=1.8\nexit=0\nsignal=false\nat=1\nmore=2\n",
            "version=1.8\nexit=x\nsignal=false\nat=1\n",
            "version=1.8\nexit=0\nsignal=maybe\nat=1\n",
            "version=1.8\nexit=0\nsignal=True\nat=1\n",
            "version=1.8\nexit=0\nsignal=false\nat=-1\n",
            "version=../evil\nexit=0\nsignal=false\nat=1\n",
            "version=1.8\nexit=0\nexit=1\nsignal=false\nat=1\n",
            "version=1.8\nexit=0\nsignal=false\nat=1\n" + "y".repeat(3000)
        )
        for (text in broken) {
            file.writeText(text)
            assertNull("accepted <$text>", ExitReport(file).take())
            assertFalse("removed", file.exists())
        }
    }

    // ---- KeyValueText ----

    @Test fun keyValueFormatAndParse() {
        val text = KeyValueText.format(listOf("a" to "1", "b" to "x=y z"))
        assertEquals("a=1\nb=x=y z\n", text)
        assertEquals(mapOf("a" to "1", "b" to "x=y z"), KeyValueText.parse(text, setOf("a", "b")))
        assertNull(KeyValueText.parse(text, setOf("a")))
        assertNull(KeyValueText.parse(text, setOf("a", "b", "c")))
        assertEquals(mapOf("a" to ""), KeyValueText.parse("a=\n", setOf("a")))
    }

    @Test fun keyValueFormatRefusesLinesAndBadKeys() {
        for (bad in listOf("" to "x", "a=b" to "x", "a\nb" to "x", "a" to "x\ny")) {
            try { KeyValueText.format(listOf(bad)); fail("accepted $bad") } catch (e: IllegalArgumentException) { }
        }
    }

    // ---- SettingRanges ----

    @Test fun resolutionAndSensitivityAreClamped() {
        assertEquals(30, SettingRanges.resolution(-5))
        assertEquals(30, SettingRanges.resolution(30))
        assertEquals(70, SettingRanges.resolution(70))
        assertEquals(100, SettingRanges.resolution(100))
        assertEquals(100, SettingRanges.resolution(5000))
        assertEquals(25, SettingRanges.sensitivity(0))
        assertEquals(100, SettingRanges.sensitivity(100))
        assertEquals(300, SettingRanges.sensitivity(301))
        assertTrue(SettingRanges.RESOLUTION_DEFAULT in SettingRanges.RESOLUTION_MIN..SettingRanges.RESOLUTION_MAX)
        assertTrue(SettingRanges.SENSITIVITY_DEFAULT in SettingRanges.SENSITIVITY_MIN..SettingRanges.SENSITIVITY_MAX)
    }

    @Test fun windowSizeIsLandscapeAndEven() {
        assertEquals(1280 to 720, SettingRanges.windowSize(1280, 720, 100))
        assertEquals("portrait numbers still give landscape", 1280 to 720, SettingRanges.windowSize(720, 1280, 100))
        assertEquals(896 to 504, SettingRanges.windowSize(1280, 720, 70))
        assertEquals(640 to 360, SettingRanges.windowSize(1280, 720, 50))
        assertEquals(1560 to 720, SettingRanges.windowSize(1560, 720, 100))
    }

    @Test fun windowSizeIsAlwaysEvenAndAtLeastTwo() {
        for (w in listOf(1, 2, 3, 321, 799, 1081, 2401)) for (h in listOf(1, 2, 5, 479, 721, 1079)) for (p in listOf(-10, 30, 33, 70, 99, 100, 400)) {
            val (a, b) = SettingRanges.windowSize(w, h, p)
            assertTrue("$w x $h at $p% gave $a x $b", a >= 2 && b >= 2 && a % 2 == 0 && b % 2 == 0)
            assertTrue("never bigger than the screen", a <= maxOf(w, h, 2) && b <= maxOf(minOf(w, h), 2))
            assertTrue("long side stays the long side", a >= b)
        }
    }

    @Test fun windowSizeUsesTheClampedPercent() {
        assertEquals(SettingRanges.windowSize(1000, 600, 30), SettingRanges.windowSize(1000, 600, 1))
        assertEquals(SettingRanges.windowSize(1000, 600, 100), SettingRanges.windowSize(1000, 600, 999))
    }

    @Test fun windowSizeDoesNotOverflowOnHugeScreens() {
        val (a, b) = SettingRanges.windowSize(Int.MAX_VALUE, Int.MAX_VALUE, 100)
        assertTrue(a > 0 && b > 0)
    }
}
