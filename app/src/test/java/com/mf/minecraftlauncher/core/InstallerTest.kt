package com.mf.minecraftlauncher.core

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * End-to-end test of the installer against a fake "Mojang" on localhost. All metadata below is HAND-WRITTEN in the
 * shape of Mojang's files; nothing here was copied from Mojang's servers.
 */
class InstallerTest {
    private lateinit var server: HttpServer
    private lateinit var root: File
    private val files = ConcurrentHashMap<String, ByteArray>()
    private val requests = ConcurrentHashMap<String, Int>()
    private val localOnly = UrlPolicy { it.host == "127.0.0.1" }

    private fun sha1(b: ByteArray) = MessageDigest.getInstance("SHA-1").digest(b).joinToString("") { "%02x".format(it) }
    private fun base() = "http://127.0.0.1:${server.address.port}"
    private fun bytes(seed: Int, n: Int) = ByteArray(n) { ((it * 31 + seed) and 0xff).toByte() }

    private val libA = bytes(1, 5000)
    private val libB = bytes(2, 7000)
    private val client = bytes(3, 20000)
    private val assets = listOf("minecraft/lang/en.json" to bytes(10, 300), "minecraft/sounds/a.ogg" to bytes(11, 9000), "icons/x.png" to bytes(12, 120))
    private lateinit var entry: ManifestEntry

    @Before fun start() {
        root = java.nio.file.Files.createTempDirectory("inst").toFile()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { e ->
            val path = e.requestURI.path
            requests.merge(path, 1, Int::plus)
            val body = files[path]
            if (body == null) { e.sendResponseHeaders(404, -1) } else {
                e.sendResponseHeaders(200, body.size.toLong()); e.responseBody.use { it.write(body) }
            }
        }
        server.start()

        files["/lib/a.jar"] = libA
        files["/lib/b.jar"] = libB
        files["/client/1.8.9.jar"] = client
        val index = """{"objects":{${assets.joinToString(",") { (n, d) -> "\"$n\":{\"hash\":\"${sha1(d)}\",\"size\":${d.size}}" }}}}""".toByteArray()
        files["/idx/1.8.json"] = index
        for ((_, d) in assets) files["/assets/${sha1(d).substring(0, 2)}/${sha1(d)}"] = d
        val versionJson = """
        {"id":"1.8.9","type":"release","mainClass":"net.minecraft.client.main.Main","assets":"1.8",
         "minecraftArguments":"--username ${'$'}{auth_player_name} --version ${'$'}{version_name}",
         "assetIndex":{"id":"1.8","sha1":"${sha1(index)}","size":${index.size},"totalSize":9420,"url":"${base()}/idx/1.8.json"},
         "downloads":{"client":{"sha1":"${sha1(client)}","size":${client.size},"url":"${base()}/client/1.8.9.jar"}},
         "javaVersion":{"majorVersion":8},
         "libraries":[
          {"name":"com.example:a:1.0","downloads":{"artifact":{"path":"com/example/a/1.0/a-1.0.jar","sha1":"${sha1(libA)}","size":${libA.size},"url":"${base()}/lib/a.jar"}}},
          {"name":"com.example:b:2.0","downloads":{"artifact":{"path":"com/example/b/2.0/b-2.0.jar","sha1":"${sha1(libB)}","size":${libB.size},"url":"${base()}/lib/b.jar"}}}
         ]}""".trimIndent().toByteArray()
        files["/v/1.8.9.json"] = versionJson
        val manifest = """{"versions":[
          {"id":"1.8.9","type":"release","url":"${base()}/v/1.8.9.json","sha1":"${sha1(versionJson)}"},
          {"id":"../evil","type":"release","url":"${base()}/v/x.json","sha1":"${sha1(versionJson)}"}]}"""
        files["/manifest.json"] = manifest.toByteArray()
        entry = ManifestEntry("1.8.9", "release", "${base()}/v/1.8.9.json", sha1(versionJson))
    }

    @After fun stop() { server.stop(0); root.deleteRecursively() }

    private fun installer(retries: Int = 1) = Installer(
        root,
        FileDownloader(localOnly, maxAttempts = retries, sleeper = {}),
        InstallPlanner(urlPolicy = localOnly, assetHostUrl = "${base()}/assets/"),
        manifestUrl = "${base()}/manifest.json",
        threads = 3
    )

    @Test fun listsVersionsAndSkipsBadIds() {
        val list = installer().listVersions()
        assertEquals(listOf("1.8.9"), list.map { it.id })
        assertEquals(entry.sha1, list[0].sha1)
    }

    @Test fun installsEverythingAndVerifies() {
        val result = installer().install(entry)
        assertEquals("1.8.9", result.version.id)
        assertEquals(8, result.version.javaMajorVersion)
        // version json + 2 libs + client + index + 3 assets
        assertEquals(8, result.downloaded)
        assertArrayEquals(libA, File(root, "libraries/com/example/a/1.0/a-1.0.jar").readBytes())
        assertArrayEquals(client, File(root, "versions/1.8.9/1.8.9.jar").readBytes())
        for ((_, d) in assets) assertArrayEquals(d, File(root, "assets/objects/${sha1(d).substring(0, 2)}/${sha1(d)}").readBytes())
        assertTrue(result.plan.classpath.last().endsWith("1.8.9.jar"))
        assertTrue(installer().isInstalled("1.8.9"))
    }

    @Test fun secondInstallDownloadsNothing() {
        installer().install(entry)
        requests.clear()
        val again = installer().install(entry)
        assertEquals(0, again.downloaded)
        assertEquals(8, again.alreadyPresent)
        assertTrue("no file requested twice", requests.keys.none { it.startsWith("/lib") || it.startsWith("/assets") || it.startsWith("/client") })
    }

    @Test fun wrongVersionChecksumIsRefused() {
        val lying = entry.copy(sha1 = "0".repeat(40))
        try { installer().install(lying); fail("accepted unverified version json") } catch (e: InstallException) {
            assertTrue(e.message!!.contains("SHA-1") || e.message!!.contains("version 1.8.9"))
        }
        assertFalse(File(root, "versions/1.8.9/1.8.9.json").exists())
    }

    @Test fun versionFileWithAnotherIdIsRefused() {
        val other = String(files["/v/1.8.9.json"]!!).replace("\"id\":\"1.8.9\"", "\"id\":\"1.8.8\"").toByteArray()
        files["/v/1.8.9.json"] = other
        try { installer().install(entry.copy(sha1 = sha1(other))); fail("accepted a version file with a different id") } catch (e: InstallException) { }
    }

    @Test fun missingChecksumIsRefused() {
        try { installer().install(entry.copy(sha1 = null)); fail() } catch (e: InstallException) { }
        assertFalse(File(root, "versions/1.8.9").exists())
    }

    @Test fun tamperedLibraryFailsInstall() {
        files["/lib/b.jar"] = bytes(99, libB.size)
        try { installer().install(entry); fail("installed a tampered library") } catch (e: InstallException) {
            assertTrue(e.message!!, e.message!!.contains("b:2.0"))
        }
        assertFalse(File(root, "libraries/com/example/b/2.0/b-2.0.jar").exists())
    }

    @Test fun isInstalledDetectsDamage() {
        installer().install(entry)
        val lib = File(root, "libraries/com/example/a/1.0/a-1.0.jar")
        lib.writeBytes(ByteArray(lib.length().toInt()))
        assertFalse(installer().isInstalled("1.8.9"))
        installer().install(entry) // repairs
        assertTrue(installer().isInstalled("1.8.9"))
        val asset = File(root, "assets/objects").walkTopDown().first { it.isFile }
        asset.delete()
        assertFalse(installer().isInstalled("1.8.9"))
    }

    @Test fun aRefusalByTheEngineCheckHappensBeforeAnyGameFileIsDownloaded() {
        val refusing = Installer(
            root,
            FileDownloader(localOnly, maxAttempts = 1, sleeper = {}),
            InstallPlanner(urlPolicy = localOnly, assetHostUrl = "${base()}/assets/"),
            manifestUrl = "${base()}/manifest.json",
            threads = 3,
            adjustPlan = { version, _ -> throw InstallException("Version ${version.id} cannot run on this engine") }
        )
        try { refusing.install(entry); fail("installed a version the engine refuses") } catch (e: InstallException) {
            assertEquals("Version 1.8.9 cannot run on this engine", e.message)
        }
        assertEquals("only the version file was requested", setOf("/v/1.8.9.json"), requests.keys.toSet())
        assertFalse(File(root, "libraries").exists())
        assertFalse(File(root, "assets").exists())
    }

    @Test fun isCompleteIsTrueAfterInstallAndFalseWhenNothingIsThere() {
        assertFalse("nothing installed yet", installer().isComplete("1.8.9"))
        installer().install(entry)
        assertTrue(installer().isComplete("1.8.9"))
        assertFalse("unknown version", installer().isComplete("1.9"))
    }

    @Test fun isCompleteSeesMissingAndShortFiles() {
        installer().install(entry)
        val lib = File(root, "libraries/com/example/a/1.0/a-1.0.jar")
        val keep = lib.readBytes()
        lib.delete()
        assertFalse("missing library", installer().isComplete("1.8.9"))
        lib.writeBytes(keep.copyOf(keep.size - 1))
        assertFalse("short library", installer().isComplete("1.8.9"))
        lib.writeBytes(keep)
        assertTrue(installer().isComplete("1.8.9"))
        File(root, "versions/1.8.9/1.8.9.jar").delete()
        assertFalse("missing game jar", installer().isComplete("1.8.9"))
    }

    @Test fun isCompleteSeesMissingAssetsAndIndex() {
        installer().install(entry)
        val asset = File(root, "assets/objects").walkTopDown().first { it.isFile }
        val keep = asset.readBytes()
        asset.delete()
        assertFalse("missing asset", installer().isComplete("1.8.9"))
        asset.writeBytes(keep)
        assertTrue(installer().isComplete("1.8.9"))
        File(root, "assets/indexes/1.8.json").delete()
        assertFalse("missing asset index", installer().isComplete("1.8.9"))
    }

    @Test fun isCompleteIsOnlyAQuickLookNotAChecksumCheck() {
        installer().install(entry)
        val lib = File(root, "libraries/com/example/a/1.0/a-1.0.jar")
        lib.writeBytes(ByteArray(lib.length().toInt()))
        assertTrue("same length, so the quick look accepts it", installer().isComplete("1.8.9"))
        assertFalse("the full check does not", installer().isInstalled("1.8.9"))
    }

    @Test fun cancelledInstallThrowsAndKeepsNoBrokenFile() {
        try { installer().install(entry, isCancelled = { true }); fail() } catch (e: DownloadCancelledException) { }
        assertFalse(File(root, "versions/1.8.9/1.8.9.jar").exists())
    }

    @Test fun cancelWhileDownloadingGameFilesThrows() {
        // becomes true once the first library or game jar is requested, i.e. inside the batch of game files
        val midBatch = { requests.keys.any { it.startsWith("/lib") || it.startsWith("/client") } }
        try { installer().install(entry, isCancelled = midBatch); fail() } catch (e: DownloadCancelledException) { }
        assertFalse(File(root, "assets/objects").exists())
    }

    @Test fun progressReachesTheEndOfEachPhase() {
        val seen = ArrayList<InstallProgress>()
        installer().install(entry, onProgress = { synchronized(seen) { seen.add(it) } })
        val phases = seen.groupBy { it.phase }
        assertTrue(phases.keys.containsAll(listOf("Downloading game files", "Downloading sounds and textures")))
        for ((_, list) in phases) {
            val last = list.maxByOrNull { it.filesDone }!!
            assertEquals(last.filesTotal, last.filesDone)
        }
    }

    @Test fun manifestParserSkipsUntrustedEntries() {
        val json = parseJsonObject("""{"versions":[
          {"id":"1.20.1","type":"release","url":"https://piston-meta.mojang.com/v1/packages/a/1.20.1.json","sha1":"${"a".repeat(40)}"},
          {"id":"evil","type":"release","url":"https://evil.example/x.json","sha1":"${"a".repeat(40)}"},
          {"id":"http","type":"release","url":"http://piston-meta.mojang.com/x.json","sha1":"${"a".repeat(40)}"},
          {"id":"bad type","type":"release","url":"https://piston-meta.mojang.com/x.json"},
          {"id":"weird","type":"hack","url":"https://piston-meta.mojang.com/x.json"},
          {"id":"nosha","type":"snapshot","url":"https://piston-meta.mojang.com/y.json"}]}""")
        val list = VersionManifestParser.parse(json)
        assertEquals(listOf("1.20.1", "nosha"), list.map { it.id })
        assertNull(list[1].sha1)
    }
}
