package com.mf.minecraftlauncher.core

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class OptionsFileTest {
    private lateinit var tmp: File

    @Before fun setUp() { tmp = Files.createTempDirectory("options-test").toFile() }
    @After fun tearDown() { FileTrees.delete(tmp) }

    @Test fun readsKeysAndValuesSplitAtTheFirstColon() {
        val o = OptionsFile.parse("version:3465\nlastServer:play.example.org:25565\nresourcePacks:[\"vanilla\",\"file/a.zip\"]\n")
        assertEquals("3465", o["version"])
        assertEquals("play.example.org:25565", o["lastServer"])
        assertEquals("[\"vanilla\",\"file/a.zip\"]", o["resourcePacks"])
        assertNull(o["missing"])
        assertTrue("version" in o)
        assertFalse("missing" in o)
    }

    @Test fun anEmptyValueIsAValueAndALineWithoutAKeyIsNotASetting() {
        val o = OptionsFile.parse("lang:\n:odd\nplain text\n")
        assertEquals("", o["lang"])
        assertTrue("lang" in o)
        assertNull(o[""])
        assertEquals("lang:\n:odd\nplain text\n", o.render())
    }

    @Test fun whenAKeyIsThereTwiceTheLastOneCounts() {
        val o = OptionsFile.parse("fov:0.1\nfov:0.9\n")
        assertEquals("0.9", o["fov"])
    }

    @Test fun settingReplacesInPlaceAndKeepsEverythingElse() {
        val o = OptionsFile.parse("a:1\nweird line\nb:2\nc:3\n")
        o["b"] = "two"
        assertEquals("a:1\nweird line\nb:two\nc:3\n", o.render())
    }

    @Test fun settingANewKeyAppendsIt() {
        val o = OptionsFile.parse("a:1\n")
        o["z"] = "26"
        assertEquals("a:1\nz:26\n", o.render())
    }

    @Test fun settingAKeyThatIsThereTwiceLeavesOneLine() {
        val o = OptionsFile.parse("a:1\nx:old\nb:2\nx:older\n")
        o["x"] = "new"
        assertEquals("a:1\nx:new\nb:2\n", o.render())
        assertEquals("new", o["x"])
    }

    @Test fun aKeyIsNotMistakenForAnotherThatStartsTheSame() {
        val o = OptionsFile.parse("key_key.fullscreenX:5\n")
        o["key_key.fullscreen"] = "0"
        assertEquals("key_key.fullscreenX:5\nkey_key.fullscreen:0\n", o.render())
        assertEquals("5", o["key_key.fullscreenX"])
    }

    @Test fun badNamesAndValuesAreRefused() {
        val o = OptionsFile.parse("")
        for (key in listOf("", "a:b", "a\nb", "a\rb")) {
            try { o[key] = "1"; fail("accepted key '$key'") } catch (e: IllegalArgumentException) { }
        }
        for (value in listOf("a\nb", "a\rb")) {
            try { o["k"] = value; fail("accepted a value with a line break") } catch (e: IllegalArgumentException) { }
        }
        assertEquals("", o.render())
    }

    @Test fun windowsLineBreaksAreUnderstoodAndNormalised() {
        val o = OptionsFile.parse("a:1\r\nb:2\r\n")
        assertEquals("1", o["a"])
        assertEquals("2", o["b"])
        assertEquals("a:1\nb:2\n", o.render())
    }

    @Test fun anEmptyFileRendersAsNothing() {
        assertEquals("", OptionsFile.parse("").render())
    }

    @Test fun blankLinesAreKeptWhereTheyAre() {
        assertEquals("a:1\n\nb:2\n", OptionsFile.parse("a:1\n\nb:2\n").render())
        assertEquals("a:1\nb:2\n", OptionsFile.parse("a:1\nb:2").render())
    }

    @Test fun aMissingFileLoadsAsEmpty() {
        val o = OptionsFile.load(File(tmp, "nothing/options.txt"))
        assertEquals("", o.render())
    }

    @Test fun savingCreatesFoldersWritesTheFileAndLeavesNoTemporaryFile() {
        val file = File(tmp, "instances/1.20.1/options.txt")
        val o = OptionsFile.parse("a:1\n")
        o["b"] = "2"
        o.save(file)
        assertEquals("a:1\nb:2\n", file.readText())
        assertEquals(listOf("options.txt"), file.parentFile.list()!!.toList())
    }

    @Test fun savingReplacesAnExistingFileCompletely() {
        val file = File(tmp, "options.txt")
        file.writeText("old:1\nstuff:2\nlonger:than the new file will be\n")
        OptionsFile.parse("a:1\n").save(file)
        assertEquals("a:1\n", file.readText())
        assertEquals(listOf("options.txt"), tmp.list()!!.toList())
    }

    @Test fun savedTextIsReadBackUnchanged() {
        val file = File(tmp, "options.txt")
        val o = OptionsFile.parse("lang:de_de\nname:Zoë\n")
        o.save(file)
        assertEquals("Zoë", OptionsFile.load(file)["name"])
        assertEquals(o.render(), OptionsFile.load(file).render())
    }

    // ---- what the launcher changes ----------------------------------------------------------------------------

    @Test fun theLauncherSwitchesOffFullScreenAndSetsTheWindowSize() {
        val o = OptionsFile.parse("fullscreen:true\ntouchscreen:true\noverrideWidth:854\nfov:0.5\nlang:de_de\n")
        AndroidOptions.apply(o, 1280, 720, legacyKeys = false)
        assertEquals("false", o["fullscreen"])
        assertEquals("false", o["touchscreen"])
        assertEquals("1280", o["overrideWidth"])
        assertEquals("720", o["overrideHeight"])
        assertEquals("the player's own settings stay", "0.5", o["fov"])
        assertEquals("de_de", o["lang"])
        assertFalse("key_key.fullscreen" in o)
    }

    @Test fun oldGamesGetTheThreeConflictingKeysSwitchedOff() {
        val o = OptionsFile.parse("key_key.fullscreen:87\n")
        AndroidOptions.apply(o, 800, 480, legacyKeys = true)
        assertEquals("0", o["key_key.fullscreen"])
        assertEquals("0", o["key_key.streamStartStop"])
        assertEquals("0", o["key_key.streamPauseUnpause"])
        assertEquals("800", o["overrideWidth"])
        assertEquals("480", o["overrideHeight"])
    }
}
