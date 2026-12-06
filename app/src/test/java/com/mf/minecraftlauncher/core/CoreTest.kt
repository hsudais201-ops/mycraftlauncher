package com.mf.minecraftlauncher.core

import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

/** Fixtures below are HAND-WRITTEN in the shape of Mojang's version.json; they are not copies of real Mojang files. */
class CoreTest {
    private val sha = "a".repeat(40)
    private val sha2 = "b".repeat(40)

    private fun fixture(extraLib: String = "") = """
    {
      "id": "1.20.1", "type": "release", "mainClass": "net.minecraft.client.main.Main",
      "assets": "5", "assetIndex": {"id":"5","sha1":"$sha","size":10,"totalSize":99,
         "url":"https://piston-meta.mojang.com/v1/packages/x/5.json"},
      "downloads": {"client": {"sha1":"$sha2","size":1234,"url":"https://piston-data.mojang.com/v1/objects/c/client.jar"}},
      "javaVersion": {"majorVersion": 17},
      "arguments": {
        "game": ["--username","${'$'}{auth_player_name}","--uuid","${'$'}{auth_uuid}","--version","${'$'}{version_name}",
                 {"rules":[{"action":"allow","features":{"is_demo_user":true}}],"value":"--demo"},
                 {"rules":[{"action":"allow","features":{"has_custom_resolution":true}}],"value":["--width","${'$'}{resolution_width}"]}],
        "jvm": [{"rules":[{"action":"allow","os":{"name":"osx"}}],"value":"-XstartOnFirstThread"},
                "-Djava.library.path=${'$'}{natives_directory}","-cp","${'$'}{classpath}"]
      },
      "libraries": [
        {"name":"com.example:lib:1.0","downloads":{"artifact":{"path":"com/example/lib/1.0/lib-1.0.jar","sha1":"$sha","size":5,
           "url":"https://libraries.minecraft.net/com/example/lib/1.0/lib-1.0.jar"}}},
        {"name":"com.example:mac:1.0","rules":[{"action":"allow","os":{"name":"osx"}}],"downloads":{"artifact":{"path":"com/example/mac/1.0/mac-1.0.jar","sha1":"$sha","size":5,
           "url":"https://libraries.minecraft.net/com/example/mac/1.0/mac-1.0.jar"}}}$extraLib
      ]
    }""".trimIndent()

    private fun parse(text: String) = VersionParser.parse(parseJsonObject(text))

    @Test fun rulesLastMatchWinsAndOsFilters() {
        val v = parse(fixture())
        val plan = InstallPlanner().plan(v)
        val paths = plan.items.map { it.relativePath }
        assertTrue(paths.any { it.endsWith("lib-1.0.jar") })
        assertFalse("mac library must be skipped on linux", paths.any { it.contains("mac-1.0") })
        assertEquals(17, plan.javaMajorVersion)
        assertEquals("5", plan.assetIndexId)
        assertTrue(plan.items.any { it.kind == ItemKind.CLIENT })
        assertTrue(plan.items.any { it.kind == ItemKind.ASSET_INDEX })
    }

    @Test fun classpathEndsWithGameJar() {
        val plan = InstallPlanner().plan(parse(fixture()))
        assertTrue(plan.classpath.last().endsWith(".jar"))
        assertTrue(plan.classpath.last().contains("1.20.1"))
    }

    @Test fun untrustedHostIsRefused() {
        val bad = fixture().replace("https://libraries.minecraft.net/com/example/lib", "https://evil.example/com/example/lib")
        try { InstallPlanner().plan(parse(bad)); fail("expected refusal") } catch (e: PlanException) { }
    }

    @Test fun httpIsRefused() {
        val bad = fixture().replace("https://piston-data", "http://piston-data")
        try { InstallPlanner().plan(parse(bad)); fail("expected refusal") } catch (e: PlanException) { }
    }

    @Test fun lookAlikeHostsAreRefused() {
        val p = MojangHosts.POLICY
        assertTrue(p.isAllowed(java.net.URL("https://libraries.minecraft.net/a")))
        assertFalse(p.isAllowed(java.net.URL("https://libraries.minecraft.net.evil.example/a")))
        assertFalse(p.isAllowed(java.net.URL("https://evillibraries.minecraft.net/a")))
        assertFalse(p.isAllowed(java.net.URL("https://sub.libraries.minecraft.net/a")))
        assertFalse(p.isAllowed(java.net.URL("https://evil.example/#@libraries.minecraft.net")))
        assertFalse(p.isAllowed(java.net.URL("https://user@libraries.minecraft.net/a")))
        assertFalse(p.isAllowed(java.net.URL("https://libraries.minecraft.net:8443/a")))
        assertFalse(p.isAllowed(java.net.URL("http://libraries.minecraft.net/a")))
    }

    @Test fun traversalPathIsRefused() {
        val bad = fixture().replace("com/example/lib/1.0/lib-1.0.jar\",\"sha1", "../../evil.jar\",\"sha1")
        try { InstallPlanner().plan(parse(bad)); fail("expected refusal") } catch (e: PlanException) { }
    }

    @Test fun missingSha1IsRefused() {
        val bad = fixture().replaceFirst("\"sha1\":\"$sha\",\"size\":5,", "\"size\":5,")
        try { InstallPlanner().plan(parse(bad)); fail("expected refusal") } catch (e: PlanException) { }
    }

    @Test fun safePaths() {
        val root = File(System.getProperty("java.io.tmpdir"), "mc-safe-test").apply { mkdirs() }
        assertTrue(SafePaths.resolve(root, "a/b/c.jar").path.endsWith("a/b/c.jar"))
        for (bad in listOf("../x", "a/../../x", "/etc/passwd", "a//b", "", "a\\b", "a/./b")) {
            try { SafePaths.resolve(root, bad); fail("accepted $bad") } catch (e: IllegalArgumentException) { }
        }
    }

    @Test fun symlinkCannotLeadOutOfGameFolder() {
        val base = java.nio.file.Files.createTempDirectory("sym").toFile()
        val root = File(base, "game").apply { mkdirs() }
        val outside = File(base, "outside").apply { mkdirs() }
        java.nio.file.Files.createSymbolicLink(File(root, "link").toPath(), outside.toPath())
        try { SafePaths.resolve(root, "link/evil.jar"); fail("symlink escape accepted") } catch (e: IllegalArgumentException) { }
    }

    @Test fun mavenNames() {
        assertEquals("com/a/b/lib/1.0/lib-1.0.jar", MavenName.parse("com.a.b:lib:1.0")!!.relativePath())
        assertEquals("g/a/1/a-1-nat.jar", MavenName.parse("g:a:1:nat")!!.relativePath())
        assertNull(MavenName.parse("../x:a:1"))
        assertNull(MavenName.parse("justone"))
        assertNull(MavenName.parse("g:a:1/../../x"))
    }

    @Test fun inheritanceMergesLoaderOntoParent() {
        val parent = parse(fixture())
        val childJson = """{"id":"fabric-1.20.1","inheritsFrom":"1.20.1","mainClass":"net.fabricmc.Main",
          "libraries":[{"name":"com.example:lib:2.0","downloads":{"artifact":{"path":"com/example/lib/2.0/lib-2.0.jar","sha1":"$sha","size":5,
          "url":"https://libraries.minecraft.net/com/example/lib/2.0/lib-2.0.jar"}}}]}"""
        val child = parse(childJson)
        val merged = child.mergedOnto(parent)
        assertEquals("net.fabricmc.Main", merged.mainClass)
        assertNotNull(merged.client)
        val names = merged.libraries.map { it.rawName }
        assertTrue("com.example:lib:2.0" in names)
        assertFalse("child's lib replaces parent's lib of another version", "com.example:lib:1.0" in names)
    }

    private val loaderLib = """{"name":"com.example:loader:1.0","downloads":{"artifact":{"path":"com/example/loader/1.0/loader-1.0.jar","sha1":"$sha","size":5,
          "url":"https://libraries.minecraft.net/com/example/loader/1.0/loader-1.0.jar"}}}"""

    @Test fun aLoaderRunsTheGameJarOfTheVersionItBuildsOn() {
        val parent = parse(fixture())
        assertEquals("a version of its own runs its own jar", "1.20.1", parent.jarId)

        val plain = parse("""{"id":"fabric-1.20.1","inheritsFrom":"1.20.1","mainClass":"net.fabricmc.Main","libraries":[$loaderLib]}""")
        assertEquals("before merging it still names itself", "fabric-1.20.1", plain.jarId)
        val merged = plain.mergedOnto(parent)
        assertEquals("1.20.1", merged.jarId)
        assertEquals("fabric-1.20.1", merged.id)
        val plan = InstallPlanner().plan(merged)
        assertEquals("versions/1.20.1/1.20.1.jar", plan.classpath.last())
        val client = plan.items.single { it.kind == ItemKind.CLIENT }
        assertEquals("versions/1.20.1/1.20.1.jar", client.relativePath)
    }

    @Test fun aLoaderThatNamesItsJarKeepsThatName() {
        val parent = parse(fixture())
        val named = parse("""{"id":"loader-x","inheritsFrom":"1.20.1","jar":"1.19.4","mainClass":"m","libraries":[$loaderLib]}""")
        assertEquals("1.19.4", named.jarId)
        assertEquals("1.19.4", named.mergedOnto(parent).jarId)
    }

    @Test fun aLoaderThatBringsItsOwnGameDownloadRunsItsOwnJar() {
        val parent = parse(fixture())
        val own = parse(
            """{"id":"own-1","inheritsFrom":"1.20.1","mainClass":"m","libraries":[$loaderLib],
              "downloads":{"client":{"sha1":"$sha2","size":9,"url":"https://piston-data.mojang.com/v1/objects/d/own.jar"}}}"""
        )
        val merged = own.mergedOnto(parent)
        assertEquals("own-1", merged.jarId)
        assertEquals("versions/own-1/own-1.jar", InstallPlanner().plan(merged).classpath.last())
    }

    @Test fun theJarOfAParentThatNamesAnotherJarIsFollowed() {
        val middle = parse("""{"id":"mid","jar":"base","inheritsFrom":"1.20.1","mainClass":"m","libraries":[$loaderLib]}""").mergedOnto(parse(fixture()))
        val top = parse("""{"id":"top","inheritsFrom":"mid","mainClass":"m"}""").mergedOnto(middle)
        assertEquals("base", top.jarId)
    }

    @Test fun anUnsafeJarNameIsRefused() {
        for (bad in listOf("../x", "a/b", "", ".", "..", "a b")) {
            try {
                parse("""{"id":"v1","jar":"$bad","mainClass":"m"}""")
                fail("accepted jar name '$bad'")
            } catch (e: MetadataException) { }
        }
    }

    @Test fun inheritanceLoopIsStopped() {
        val a = parse("""{"id":"a","inheritsFrom":"b","mainClass":"x"}""")
        val b = parse("""{"id":"b","inheritsFrom":"a","mainClass":"x"}""")
        try {
            resolveInheritance(a) { id -> if (id == "b") b else a }
            fail("loop accepted")
        } catch (e: MetadataException) { }
    }

    @Test fun badVersionIdRefused() {
        try { parse("""{"id":"../x","mainClass":"m"}"""); fail() } catch (e: MetadataException) { }
    }

    @Test fun offlineUuidIsStableAndMatchesJavaV3() {
        val p = OfflineProfile.create("Steve")
        assertEquals(UUID.nameUUIDFromBytes("OfflinePlayer:Steve".toByteArray()), p.uuid)
        assertEquals(p.uuid, OfflineProfile.create("Steve").uuid)
        assertNotEquals(p.uuid, OfflineProfile.create("Alex").uuid)
        assertEquals(32, p.uuidText.length)
        assertFalse(OfflineProfile.isValidName("ab"))
        assertFalse(OfflineProfile.isValidName("has space"))
        assertFalse(OfflineProfile.isValidName("a".repeat(17)))
        try { OfflineProfile.create("bad name"); fail() } catch (e: IllegalArgumentException) { }
    }
}
