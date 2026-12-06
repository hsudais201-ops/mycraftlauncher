package com.mf.minecraftlauncher.core

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class ResolvConfTest {
    private lateinit var tmp: File

    @Before fun setUp() { tmp = Files.createTempDirectory("resolv-test").toFile() }
    @After fun tearDown() { FileTrees.delete(tmp) }

    @Test fun recognisesIpv4AddressesOnly() {
        for (ok in listOf("1.1.1.1", "192.168.0.1", "255.255.255.255", "0.0.0.0", "8.8.8.8")) assertTrue(ok, ResolvConf.isIpv4(ok))
        for (bad in listOf("", "1.1.1", "1.1.1.1.1", "256.1.1.1", "1.1.1.999", "a.b.c.d", "::1", "fe80::1%wlan0", " 1.1.1.1", "1.1.1.1 ", "1,1,1,1", "1.1.1.-1", "1234.1.1.1")) {
            assertFalse("'$bad'", ResolvConf.isIpv4(bad))
        }
    }

    @Test fun thePhonesOwnServersComeFirstThenThePublicOnes() {
        assertEquals(listOf("192.168.1.1", "1.1.1.1", "8.8.8.8"), ResolvConf.servers(listOf("192.168.1.1"), "PK"))
    }

    @Test fun ipv6AndGarbageAreLeftOut() {
        assertEquals(
            listOf("10.0.0.2", "1.1.1.1", "8.8.8.8"),
            ResolvConf.servers(listOf("2001:4860:4860::8888", "10.0.0.2", "not an address", "fe80::1%wlan0"), "US")
        )
    }

    @Test fun noAddressAppearsTwice() {
        assertEquals(listOf("1.1.1.1", "8.8.8.8"), ResolvConf.servers(listOf("1.1.1.1", "1.1.1.1", "8.8.8.8"), "US"))
    }

    @Test fun withoutPhoneServersThePublicOnesAreUsed() {
        assertEquals(listOf("1.1.1.1", "8.8.8.8"), ResolvConf.servers(emptyList(), ""))
    }

    @Test fun phonesInChinaGetServersThatWorkThere() {
        assertEquals(listOf("223.5.5.5", "119.29.29.29"), ResolvConf.servers(emptyList(), "CN"))
        assertEquals(listOf("223.5.5.5", "119.29.29.29"), ResolvConf.servers(emptyList(), "cn"))
        assertEquals(listOf("1.1.1.1", "8.8.8.8"), ResolvConf.servers(emptyList(), "CY"))
    }

    @Test fun spacesAroundAnAddressAreTrimmed() {
        assertEquals(listOf("10.1.1.1", "1.1.1.1", "8.8.8.8"), ResolvConf.servers(listOf(" 10.1.1.1 "), "US"))
    }

    @Test fun theTextIsOneNameserverLinePerAddress() {
        assertEquals("nameserver 10.0.0.1\nnameserver 1.1.1.1\n", ResolvConf.text(listOf("10.0.0.1", "1.1.1.1")))
        assertEquals("", ResolvConf.text(emptyList()))
    }

    @Test fun theFileIsWrittenOnlyWhenItChanges() {
        val file = File(tmp, "game/resolv.conf")
        assertTrue(ResolvConf.write(file, listOf("1.1.1.1")))
        assertEquals("nameserver 1.1.1.1\n", file.readText())
        assertFalse(ResolvConf.write(file, listOf("1.1.1.1")))
        assertTrue(ResolvConf.write(file, listOf("9.9.9.9", "1.1.1.1")))
        assertEquals("nameserver 9.9.9.9\nnameserver 1.1.1.1\n", file.readText())
    }
}

class RamPolicyTest {
    @Test fun aTwoGigabytePhone() {
        assertEquals(1216, RamPolicy.maxMb(2048))
        assertEquals(768, RamPolicy.defaultMb(2048))
    }

    @Test fun aOneGigabytePhone() {
        assertEquals(576, RamPolicy.maxMb(1024))
        assertEquals("the default is never below 512 unless the phone cannot give that", 512, RamPolicy.defaultMb(1024))
    }

    @Test fun biggerPhones() {
        assertEquals(2432, RamPolicy.maxMb(4096))
        assertEquals(1600, RamPolicy.defaultMb(4096))
        assertEquals(4864, RamPolicy.maxMb(8192))
        assertEquals("the default stops at 3 GB", 3072, RamPolicy.defaultMb(8192))
        assertEquals(3072, RamPolicy.defaultMb(16384))
    }

    @Test fun aPhoneThatCannotGiveTheMinimumStillGetsTheMinimum() {
        assertEquals(256, RamPolicy.maxMb(0))
        assertEquals(256, RamPolicy.maxMb(300))
        assertEquals(256, RamPolicy.defaultMb(300))
        assertEquals(256, RamPolicy.maxMb(-5))
    }

    @Test fun requestsAreBroughtIntoRange() {
        assertEquals(1216, RamPolicy.clamp(4096, 2048))
        assertEquals(256, RamPolicy.clamp(100, 2048))
        assertEquals(1000, RamPolicy.clamp(1000, 2048))
        assertEquals(256, RamPolicy.clamp(256, 2048))
        assertEquals(1216, RamPolicy.clamp(1216, 2048))
    }

    @Test fun neverMoreThanTheMaximumAndNeverLessThanTheMinimum() {
        var total = 0
        while (total <= 32768) {
            val max = RamPolicy.maxMb(total)
            val def = RamPolicy.defaultMb(total)
            assertTrue("total $total: max $max", max >= EngineCommand.MIN_RAM_MB)
            assertTrue("total $total: default $def vs max $max", def in EngineCommand.MIN_RAM_MB..max)
            assertTrue("total $total: max is at most 60 percent unless it is the minimum", max == 256 || max <= total * 6 / 10)
            total += 64
        }
    }
}

class VersionIdsTest {
    @Test fun theUsualIdsAreValid() {
        for (id in listOf("1.21.4", "26.3", "24w14a", "1.20.1-forge-47.2.0", "fabric-loader-0.16.9-1.21.4", "a", "1.7.10_pre4", "b1.7.3", "x".repeat(100))) {
            assertTrue(id, VersionIds.isValid(id))
        }
    }

    @Test fun loadersMayUsePlusSignsAndCapitalLetters() {
        for (id in listOf("1.20.1+fabric", "26.1+build.7", "OptiFine_1.8.9_HD_U_M5", "1.21.4-OptiFine_HD_U_J3")) {
            assertTrue(id, VersionIds.isValid(id))
        }
    }

    @Test fun nothingThatCouldLeaveAFolderIsValid() {
        for (id in listOf("", ".", "..", "a/b", "../x", "a\\b", "a b", "ä", "a\u0000b", "x".repeat(101), "a:b", "a\n")) {
            assertFalse("'$id'", VersionIds.isValid(id))
        }
    }

    @Test fun theVersionFileParserUsesTheSameRule() {
        try {
            VersionParser.parse(parseJsonObject("""{"id":"..","mainClass":"m"}"""))
            fail("accepted '..' as a version id")
        } catch (e: MetadataException) {
            assertTrue(e.message, e.message!!.contains("id"))
        }
        assertEquals("1.8.9", VersionParser.parse(parseJsonObject("""{"id":"1.8.9","mainClass":"m"}""")).id)
    }

    @Test fun theVersionListParserUsesTheSameRule() {
        val list = parseJsonObject(
            """{"versions":[
              {"id":"..","type":"release","url":"https://piston-meta.mojang.com/a.json"},
              {"id":"1.8.9","type":"release","url":"https://piston-meta.mojang.com/b.json"}]}"""
        )
        assertEquals(listOf("1.8.9"), VersionManifestParser.parse(list).map { it.id })
    }
}

class LaunchRequestTest {
    private fun valid() = LaunchRequest("1.20.1", "Steve", 1024, "opengles2", "-Dx=1", "--demo", 17)

    @Test fun aRequestSurvivesTheTripBetweenTheProcesses() {
        val r = valid()
        assertEquals(r, LaunchRequest.fromJson(r.toJson()))
        val plain = LaunchRequest("1.8.9", "Alex_2", 512, "opengles3")
        assertEquals(plain, LaunchRequest.fromJson(plain.toJson()))
        assertNull(LaunchRequest.fromJson(plain.toJson()).javaMajor)
    }

    private fun refused(text: String): String = try {
        LaunchRequest.fromJson(text)
        fail("accepted: $text")
        ""
    } catch (e: LaunchException) {
        e.message ?: ""
    }

    private fun json(
        version: String? = "\"1.20.1\"", player: String? = "\"Steve\"", ram: String? = "1024",
        renderer: String? = "\"opengles2\"", extra: String = ""
    ): String {
        val parts = ArrayList<String>()
        version?.let { parts.add("\"version\":$it") }
        player?.let { parts.add("\"player\":$it") }
        ram?.let { parts.add("\"ramMb\":$it") }
        renderer?.let { parts.add("\"renderer\":$it") }
        if (extra.isNotEmpty()) parts.add(extra)
        return "{" + parts.joinToString(",") + "}"
    }

    @Test fun theBaselineIsAccepted() {
        assertEquals(LaunchRequest("1.20.1", "Steve", 1024, "opengles2"), LaunchRequest.fromJson(json()))
    }

    @Test fun textThatIsNotARequestIsRefused() {
        for (text in listOf("", "not json", "{\"version\":")) {
            assertTrue("<$text> should be called damaged", refused(text).contains("damaged"))
        }
        refused("[1,2]")
        refused("\"string\"")
        refused("{}")
    }

    @Test fun missingPartsAreNamed() {
        assertTrue(refused(json(version = null)).contains("version"))
        assertTrue(refused(json(player = null)).contains("player"))
        assertTrue(refused(json(ram = null)).contains("memory"))
        assertTrue(refused(json(renderer = null)).contains("graphics"))
    }

    @Test fun versionIdsThatCouldLeaveTheGameFolderAreRefused() {
        for (id in listOf("\"..\"", "\"../x\"", "\"a/b\"", "\"\"", "\"" + "x".repeat(101) + "\"", "5", "null")) refused(json(version = id))
    }

    @Test fun playerNamesTheGameWouldNotAcceptAreRefused() {
        for (name in listOf("\"ab\"", "\"has space\"", "\"" + "n".repeat(17) + "\"", "\"zoë\"", "\"\"", "7")) refused(json(player = name))
    }

    @Test fun memoryOutsideTheSensibleRangeIsRefused() {
        for (ram in listOf("255", "0", "-1", "65537", "\"1024\"", "1e99", "null")) refused(json(ram = ram))
        assertEquals(256, LaunchRequest.fromJson(json(ram = "256")).ramMb)
        assertEquals(65536, LaunchRequest.fromJson(json(ram = "65536")).ramMb)
    }

    @Test fun unknownGraphicsLayersAreRefused() {
        refused(json(renderer = "\"vulkan\""))
        refused(json(renderer = "\"\""))
        refused(json(renderer = "3"))
        assertEquals("opengles3", LaunchRequest.fromJson(json(renderer = "\"opengles3\"")).rendererId)
    }

    @Test fun javaVersionsOutsideTheSensibleRangeAreRefused() {
        for (java in listOf("7", "100", "0", "-17", "\"17\"", "17.5", "true")) refused(json(extra = "\"java\":$java"))
        assertEquals(8, LaunchRequest.fromJson(json(extra = "\"java\":8")).javaMajor)
        assertEquals(99, LaunchRequest.fromJson(json(extra = "\"java\":99")).javaMajor)
    }

    @Test fun overlongArgumentsAreRefused() {
        val ok = "a".repeat(LaunchRequest.MAX_ARGUMENT_CHARS)
        val tooLong = "a".repeat(LaunchRequest.MAX_ARGUMENT_CHARS + 1)
        assertEquals(ok, LaunchRequest.fromJson(json(extra = "\"jvmArgs\":\"$ok\"")).userJvmArgs)
        assertEquals(ok, LaunchRequest.fromJson(json(extra = "\"gameArgs\":\"$ok\"")).userGameArgs)
        refused(json(extra = "\"jvmArgs\":\"$tooLong\""))
        refused(json(extra = "\"gameArgs\":\"$tooLong\""))
    }

    @Test fun argumentsThatAreNotTextAreRefused() {
        refused(json(extra = "\"jvmArgs\":5"))
        refused(json(extra = "\"gameArgs\":[\"a\"]"))
        refused(json(extra = "\"jvmArgs\":{}"))
        assertEquals("", LaunchRequest.fromJson(json(extra = "\"jvmArgs\":null")).userJvmArgs)
    }

    @Test fun unknownExtraFieldsAreIgnored() {
        assertEquals("1.20.1", LaunchRequest.fromJson(json(extra = "\"future\":{\"a\":1}")).versionId)
    }
}

class EnginePathsTest {
    private val paths = EnginePaths(
        filesDir = File("/data/app/files"), cacheDir = File("/data/app/cache"), externalFilesDir = File("/sdcard/Android/data/app/files"),
        databasesDir = File("/data/app/databases"), nativeLibDir = "/data/app/lib/arm64"
    )

    @Test fun everythingLivesBelowTheFilesFolder() {
        assertEquals(File("/data/app/files/game"), paths.gameRoot)
        assertEquals(File("/data/app/files/runtimes"), paths.runtimesDir)
        assertEquals(File("/data/app/files/components"), paths.componentsDir)
        assertEquals(File("/data/app/files/jna"), paths.jnaRoot)
        assertEquals(File("/data/app/files/logs"), paths.logsDir)
        assertEquals(File("/data/app/files/game/resolv.conf"), paths.resolvConf)
        assertEquals(File("/data/app/files/logs/latest-game.log"), paths.gameLog)
        assertEquals(File("/data/app/files/logs/launcher.log"), paths.launcherLog)
    }

    @Test fun everyVersionHasItsOwnGameFolder() {
        assertEquals(File("/data/app/files/game/instances/1.20.1"), paths.instanceDir("1.20.1"))
        assertEquals(File("/data/app/files/game/instances/fabric-loader-0.16.9-1.21.4"), paths.instanceDir("fabric-loader-0.16.9-1.21.4"))
    }

    @Test fun aBadVersionIdCannotLeaveTheFolder() {
        for (id in listOf("", ".", "..", "../x", "a/b", "a\\b")) {
            assertThrows(IllegalArgumentException::class.java) { paths.instanceDir(id) }
        }
    }

    @Test fun theCopyOfALogConfigurationKeepsItsFileName() {
        assertEquals(File("/data/app/files/components/log4j/log4j-1.12.xml"), paths.log4jConfig("components/log4j-1.12.xml"))
    }

    @Test fun theDirectoriesAreHandedToTheCommandBuilder() {
        val dirs = paths.engineDirs(File("/data/app/files/jna/5.13.0"))
        assertEquals(paths.gameRoot, dirs.gameRoot)
        assertEquals("/data/app/lib/arm64", dirs.nativeLibDir)
        assertEquals(File("/data/app/cache"), dirs.cacheDir)
        assertEquals(File("/sdcard/Android/data/app/files"), dirs.externalFilesDir)
        assertEquals(File("/data/app/databases"), dirs.databasesDir)
        assertEquals(File("/data/app/files/jna/5.13.0"), dirs.jnaDir)
        assertEquals(paths.resolvConf, dirs.resolvConf)
        assertNull(dirs.runtimeModDir)
        assertNotNull(paths.engineDirs(null, File("/mods")).runtimeModDir)
        assertNull(paths.engineDirs(null).jnaDir)
    }
}
