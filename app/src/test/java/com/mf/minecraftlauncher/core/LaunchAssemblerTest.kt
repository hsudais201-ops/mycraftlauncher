package com.mf.minecraftlauncher.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Paths
import java.util.zip.GZIPInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * The whole path from "a version is installed" to "the start-up command", on a pretend phone and a pretend app
 * (files that would travel in the APK are made up here, see [FakeAssets] and [TestTar]). Nothing is started.
 */
class LaunchAssemblerTest {
    private lateinit var tmp: File
    private lateinit var nativeDir: File
    private lateinit var paths: EnginePaths
    private val sha = "a".repeat(40)

    private val device64 = DeviceInfo("9", true, "en", "PK", "Asia/Karachi", "MT6765", 4)
    private val device32 = DeviceInfo("9", false, "en", "PK", "Asia/Karachi", "MT6735", 4)
    private val surroundings = StartSurroundings(1280, 720, "123456", "app-ref-1", "/system/bin", listOf("192.168.1.1", "fe80::1"))

    @Before fun setUp() {
        tmp = Files.createTempDirectory("assembler-test").toFile().canonicalFile
        nativeDir = File(tmp, "native").apply { mkdirs() }
        File(nativeDir, "libawt_xawt.so").writeText("fake xawt")
        paths = EnginePaths(
            filesDir = File(tmp, "files"), cacheDir = File(tmp, "cache"), externalFilesDir = File(tmp, "ext"),
            databasesDir = File(tmp, "db"), nativeLibDir = nativeDir.path
        )
    }

    @After fun tearDown() { FileTrees.delete(tmp) }

    // ---- the pretend app ------------------------------------------------------------------------------------------

    private fun entry(name: String, text: String, exec: Boolean = false) = TestTar.Entry(name, text.toByteArray(), executable = exec)

    private fun addJre(a: FakeAssets, major: Int, cpu: String = "arm64") {
        val dir = "runtimes/jre-$major"
        val arch = if (cpu == "arm64") "aarch64" else "arm"
        val javaVersion = if (major == 8) "1.8.0_392" else "$major.0.1"
        val lib = if (major == 8) "lib/$arch" else "lib"
        a.put("$dir/version", "r1")
        a.files["$dir/universal.tar.xz"] = TestTar.gzipped(
            entry("release", "JAVA_VERSION=\"$javaVersion\"\nOS_ARCH=\"$arch\"\n"),
            entry("$lib/libjava.so", "java"), entry("$lib/libfreetype.so.6", "freetype")
        )
        a.files["$dir/bin-$cpu.tar.xz"] = TestTar.gzipped(
            entry("bin/java", "#!java", exec = true),
            entry(if (major == 8) "$lib/server/libjvm.so" else "lib/server/libjvm.so", "jvm"),
            entry(if (major == 8) "$lib/jli/libjli.so" else "lib/libjli.so", "jli")
        )
    }

    private fun jnaZip(vararg versions: String): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { z ->
            for (v in versions) {
                z.putNextEntry(ZipEntry("jna/$v/libjnidispatch.so"))
                z.write("native-$v".toByteArray())
                z.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    /** An app that carries everything: Java 8, 17 and 21, both LWJGL builds, the helpers, JNA 5.13.0 and 5.15.0. */
    private fun app(javas: List<Int> = listOf(8, 17, 21), cpu: String = "arm64"): FakeAssets {
        val a = FakeAssets()
        for (major in javas) addJre(a, major, cpu)
        a.put("components/launcher/version", "l1")
        a.put("components/launcher/MioLaunchWrapper.jar", "wrapper")
        a.put("components/launcher/MioLibPatcher.jar", "patcher")
        a.put("components/caciocavallo/version", "c1")
        for (n in listOf("ResConfHack.jar", "cacio-androidnw-1.10-SNAPSHOT.jar", "cacio-shared-1.10-SNAPSHOT.jar")) a.put("components/caciocavallo/$n", n)
        a.put("components/caciocavallo17/version", "c17")
        for (n in listOf("cacio-agent.jar", "cacio-shared-1.19.1-SNAPSHOT.jar", "cacio-tta-1.19.1-SNAPSHOT.jar")) a.put("components/caciocavallo17/$n", n)
        for (v in listOf("3.3.3", "3.4.1")) {
            val base = "app_runtime/lwjgl/$v"
            a.put("$base/version", "w$v")
            for (n in listOf("lwjgl.jar", "lwjgl-$v-merged-modules.jar", "lwjgl-stb.jar", "lwjgl-lwjglx.jar")) a.put("$base/$n", n)
            a.put("$base/natives/arm64-v8a/liblwjgl.so", "arm64-$v")
            a.put("$base/natives/armeabi-v7a/liblwjgl.so", "arm32-$v")
        }
        a.put("components/log4j-1.7.xml", "<old-log4j/>")
        a.put("components/log4j-1.12.xml", "<new-log4j/>")
        a.put("runtimes/jna/version", "j1")
        a.files[JnaStore.ZIP_ASSET] = jnaZip("5.13.0", "5.15.0")
        return a
    }

    // ---- the pretend game folder ---------------------------------------------------------------------------------

    private fun d(json: String) = json.replace("@{", "\${")

    private fun lib(name: String): String {
        val path = MavenName.parse(name)!!.relativePath()
        return """{"name":"$name","downloads":{"artifact":{"path":"$path","sha1":"$sha","size":10,"url":"https://libraries.minecraft.net/$path"}}}"""
    }

    private val modernLibs = listOf(
        "org.lwjgl:lwjgl:3.3.3", "net.java.dev.jna:jna:5.12.1", "org.apache.logging.log4j:log4j-core:2.19.0", "com.google.guava:guava:31.1-jre"
    )

    private fun modernJson(id: String = "1.20.1", java: Int? = 17, libs: List<String> = modernLibs): String {
        val javaPart = if (java != null) """"javaVersion":{"component":"x","majorVersion":$java},""" else ""
        return d("""
            {"id":"$id","type":"release","mainClass":"net.minecraft.client.main.Main","assets":"5",
             "assetIndex":{"id":"5","sha1":"$sha","size":10,"totalSize":100,"url":"https://piston-meta.mojang.com/v1/packages/aa/5.json"},
             "downloads":{"client":{"sha1":"$sha","size":10,"url":"https://piston-data.mojang.com/v1/objects/aa/client.jar"}},
             $javaPart
             "arguments":{"game":["--username","@{auth_player_name}","--version","@{version_name}","--gameDir","@{game_directory}",
               "--assetsDir","@{assets_root}","--assetIndex","@{assets_index_name}","--uuid","@{auth_uuid}","--accessToken","@{auth_access_token}"],
              "jvm":["-Djava.library.path=@{natives_directory}","-cp","@{classpath}"]},
             "libraries":[${libs.joinToString(",") { lib(it) }}]}
        """)
    }

    private fun legacyJson(id: String = "1.8.9") = d("""
        {"id":"$id","type":"release","mainClass":"net.minecraft.client.main.Main","assets":"1.8",
         "minecraftArguments":"--username @{auth_player_name} --version @{version_name} --gameDir @{game_directory} --assetsDir @{assets_root} --assetIndex @{assets_index_name} --uuid @{auth_uuid} --accessToken @{auth_access_token}",
         "assetIndex":{"id":"1.8","sha1":"$sha","size":10,"totalSize":100,"url":"https://piston-meta.mojang.com/v1/packages/aa/1.8.json"},
         "downloads":{"client":{"sha1":"$sha","size":10,"url":"https://piston-data.mojang.com/v1/objects/aa/client.jar"}},
         "libraries":[${lib("org.lwjgl.lwjgl:lwjgl:2.9.4-nightly-20150209")},${lib("com.google.guava:guava:17.0")},${lib("org.apache.logging.log4j:log4j-core:2.0-beta9")}]}
    """)

    /** Puts a version into the game folder as the installer would have: its file and every file of its plan. */
    private fun install(json: String, device: DeviceInfo = device64) {
        val version = VersionParser.parse(parseJsonObject(json))
        val file = File(paths.gameRoot, GameLayout.versionJson(version.id))
        file.parentFile.mkdirs()
        file.writeText(json)
        // a version that builds on another one needs the other one's file too, which the caller installs; its plan is read
        // through the installer so that inherited libraries are included
        val merged = Installer(paths.gameRoot, FileDownloader(MojangHosts.POLICY), AndroidLibraries.planner(device.ruleContext())).loadMerged(version.id)
        val plan = AndroidLibraries.planner(device.ruleContext()).plan(merged)
        for (path in plan.classpath) File(paths.gameRoot, path).also { it.parentFile.mkdirs(); it.writeText("x") }
    }

    private fun assembler(
        assets: AssetSource, device: DeviceInfo = device64, totalRamMb: Int = 4096, cpu: String = "arm64"
    ): LaunchAssembler {
        val installer = Installer(paths.gameRoot, FileDownloader(MojangHosts.POLICY), AndroidLibraries.planner(device.ruleContext()))
        val runtimes = RuntimeInstaller(
            assets, paths.runtimesDir, nativeDir.path, cpu,
            openArchive = { GZIPInputStream(it) },
            createLink = { target, link -> Files.createSymbolicLink(link.toPath(), Paths.get(target)) },
            unpack200 = { _, jar -> jar.writeText("jar"); 0 }
        )
        return LaunchAssembler(
            paths, device, totalRamMb, LauncherInfo("MyCraftLauncher", "0.3", 3), assets, installer,
            ComponentStore(assets, paths.componentsDir), runtimes, JnaStore(assets, paths.jnaRoot)
        )
    }

    private fun request(version: String = "1.20.1", ram: Int = 1024, java: Int? = null, jvm: String = "", game: String = "") =
        LaunchRequest(version, "Steve", ram, "opengles2", jvm, game, java)

    private fun refused(block: () -> Unit): String = try {
        block()
        fail("the start was not refused")
        ""
    } catch (e: LaunchException) {
        e.message ?: ""
    }

    // ---- a modern game ---------------------------------------------------------------------------------------------

    @Test fun aModernGameIsAssembledAndTurnsIntoACommand() {
        install(modernJson())
        val result = assembler(app()).assemble(request(), surroundings)
        val input = result.input

        assertEquals("1.20.1", input.version.id)
        assertEquals(17, input.java.major)
        assertEquals(File(paths.runtimesDir, "jre-17"), input.runtime.home)
        assertEquals(333, input.components.lwjglVersion)
        assertEquals(File(paths.componentsDir, "lwjgl/3.3.3/natives/arm64-v8a"), input.components.lwjglNativesDir)
        assertEquals("arm64-3.3.3", File(input.components.lwjglNativesDir, "liblwjgl.so").readText())
        assertTrue(input.components.lwjglJars.any { it.name == "lwjgl-3.3.3-merged-modules.jar" })
        assertTrue("the LWJGL 2 bridge is not for this game", Lwjgl.classpath(input.components.lwjglJars, 333).none { it.name == "lwjgl-lwjglx.jar" })
        assertTrue(input.components.cacioJars.any { it.name == "cacio-agent.jar" })
        assertEquals(File(paths.componentsDir, "launcher/MioLaunchWrapper.jar"), input.components.mioLaunchWrapper)
        assertEquals(File(paths.componentsDir, "launcher/MioLibPatcher.jar"), input.components.mioLibPatcher)
        assertEquals(File(paths.gameRoot, "instances/1.20.1"), input.instanceDir)
        assertEquals(1024, input.ramMb)
        assertEquals("Steve", input.profile.name)
        assertEquals(RendererSpec.GL4ES, input.renderer)
        assertEquals("MyCraftLauncher", input.launcherName)
        assertEquals("0.3", input.launcherVersion)
        assertEquals(3, input.launcherVersionCode)
        assertEquals("123456", input.javaVmPointer)
        assertEquals("app-ref-1", input.applicationRef)
        assertEquals("/system/bin", input.systemPath)
        assertEquals(1280, input.screenWidth)
        assertEquals(720, input.screenHeight)
        assertEquals(File(paths.componentsDir, "log4j/log4j-1.12.xml"), input.log4jConfig)
        assertEquals("<new-log4j/>", input.log4jConfig!!.readText())
        assertTrue(result.notes.toString(), result.notes.isEmpty())

        val launch = EngineCommand.build(input)
        assertEquals(input.runtime.javaExecutable, launch.javaArgs.first())
        assertTrue(launch.javaArgs.contains("mio.Wrapper"))
        assertTrue(launch.javaArgs.contains("-Xmx1024M"))
        assertTrue(launch.javaArgs.contains("-Dlog4j.configurationFile=${input.log4jConfig!!.path}"))
        assertEquals(input.instanceDir, launch.workingDir)
        assertEquals("opengles2", launch.env["POJAV_RENDERER"])
    }

    @Test fun onlyJarFilesGoIntoTheEnginesFileLists() {
        install(modernJson())
        val input = assembler(app()).assemble(request(), surroundings).input
        // both component folders also hold a version marker and the LWJGL folder holds the natives folder: none of that is a jar
        assertTrue(File(paths.componentsDir, "lwjgl/3.3.3/version").isFile)
        assertTrue(File(paths.componentsDir, "caciocavallo17/version").isFile)
        assertTrue(input.components.lwjglJars.isNotEmpty())
        assertTrue(input.components.cacioJars.isNotEmpty())
        assertTrue(input.components.lwjglJars.toString(), input.components.lwjglJars.all { it.name.endsWith(".jar") })
        assertTrue(input.components.cacioJars.toString(), input.components.cacioJars.all { it.name.endsWith(".jar") })
    }

    @Test fun theGamesSettingsAreWrittenForThePhone() {
        install(modernJson())
        assembler(app()).assemble(request(), surroundings)
        val options = OptionsFile.load(File(paths.gameRoot, "instances/1.20.1/options.txt"))
        assertEquals("false", options["fullscreen"])
        assertEquals("false", options["touchscreen"])
        assertEquals("1280", options["overrideWidth"])
        assertEquals("720", options["overrideHeight"])
        assertFalse("a modern game gets no old key fixes", "key_key.fullscreen" in options)
    }

    @Test fun theGamesOwnDnsFileUsesThePhonesServersFirst() {
        install(modernJson())
        assembler(app()).assemble(request(), surroundings)
        assertEquals("nameserver 192.168.1.1\nnameserver 1.1.1.1\nnameserver 8.8.8.8\n", paths.resolvConf.readText())
    }

    @Test fun thePlayersOwnSettingsAreKept() {
        install(modernJson())
        val file = File(paths.gameRoot, "instances/1.20.1/options.txt")
        file.parentFile.mkdirs()
        file.writeText("lang:de_de\nfov:0.5\nfullscreen:true\noverrideWidth:854\n")
        assembler(app()).assemble(request(), surroundings)
        val options = OptionsFile.load(file)
        assertEquals("de_de", options["lang"])
        assertEquals("0.5", options["fov"])
        assertEquals("false", options["fullscreen"])
        assertEquals("1280", options["overrideWidth"])
    }

    @Test fun everyVersionKeepsItsOwnFolderAndSettings() {
        install(modernJson("1.20.1"))
        install(modernJson("1.20.4"))
        val a = assembler(app())
        a.assemble(request("1.20.1"), surroundings)
        a.assemble(request("1.20.4"), StartSurroundings(800, 480, "1", "2", null, emptyList()))
        assertEquals("1280", OptionsFile.load(File(paths.gameRoot, "instances/1.20.1/options.txt"))["overrideWidth"])
        assertEquals("800", OptionsFile.load(File(paths.gameRoot, "instances/1.20.4/options.txt"))["overrideWidth"])
    }

    @Test fun yourOwnJavaAndGameArgumentsGoIntoTheCommand() {
        install(modernJson())
        val input = assembler(app()).assemble(request(jvm = "-Dfoo=bar", game = "--quickPlayPath x"), surroundings).input
        val launch = EngineCommand.build(input)
        assertTrue(launch.javaArgs.contains("-Dfoo=bar"))
        assertTrue(launch.javaArgs.takeLast(2) == listOf("--quickPlayPath", "x"))
    }

    // ---- an old game ----------------------------------------------------------------------------------------------

    @Test fun anOldGameGetsJavaEightTheOldWindowSupportAndTheOldLogConfiguration() {
        install(legacyJson())
        val input = assembler(app()).assemble(request("1.8.9"), surroundings).input
        assertEquals(8, input.java.major)
        assertEquals(294, input.components.lwjglVersion)
        assertEquals("LWJGL 3.3.3 carries the LWJGL 2 games", File(paths.componentsDir, "lwjgl/3.3.3/natives/arm64-v8a"), input.components.lwjglNativesDir)
        assertTrue(input.components.cacioJars.any { it.name == "ResConfHack.jar" })
        assertEquals("<old-log4j/>", input.log4jConfig!!.readText())

        val options = OptionsFile.load(File(paths.gameRoot, "instances/1.8.9/options.txt"))
        assertEquals("0", options["key_key.fullscreen"])
        assertEquals("0", options["key_key.streamStartStop"])
        assertEquals("0", options["key_key.streamPauseUnpause"])

        val launch = EngineCommand.build(input)
        assertTrue(launch.javaArgs.any { it.startsWith("-Xbootclasspath/p:") })
        val classpath = launch.javaArgs[launch.javaArgs.indexOf("-cp") + 1]
        assertTrue("the LWJGL 2 bridge is on the class path", classpath.contains("lwjgl-lwjglx.jar"))
    }

    // ---- loaders build on another version -------------------------------------------------------------------------

    @Test fun aVersionThatBuildsOnAnotherOneGetsItsJavaAndLibraries() {
        install(modernJson("1.20.1"))
        install(d("""
            {"id":"fabric-loader-0.15.0-1.20.1","inheritsFrom":"1.20.1","type":"release","mainClass":"net.fabricmc.loader.impl.launch.knot.KnotClient",
             "libraries":[${lib("net.fabricmc:fabric-loader:0.15.0")}]}
        """))
        val input = assembler(app()).assemble(request("fabric-loader-0.15.0-1.20.1"), surroundings).input
        assertEquals("fabric-loader-0.15.0-1.20.1", input.version.id)
        assertEquals("net.fabricmc.loader.impl.launch.knot.KnotClient", input.version.mainClass)
        assertEquals(17, input.java.major)
        assertEquals(File(paths.gameRoot, "instances/fabric-loader-0.15.0-1.20.1"), input.instanceDir)
        assertEquals("the game jar is the one of the version it builds on", "versions/1.20.1/1.20.1.jar", input.plan.classpath.last())
        val launch = EngineCommand.build(input)
        assertTrue(launch.javaArgs.contains("-Dminecraft.client.jar=${File(paths.gameRoot, "versions/1.20.1/1.20.1.jar").path}"))
        assertTrue(launch.javaArgs.contains("net.fabricmc.loader.impl.launch.knot.KnotClient"))
        val classpath = launch.javaArgs[launch.javaArgs.indexOf("-cp") + 1]
        assertTrue(classpath, classpath.contains("fabric-loader-0.15.0.jar"))
        assertTrue(classpath, classpath.contains("guava-31.1-jre.jar"))
    }

    // ---- which Java ------------------------------------------------------------------------------------------------

    @Test fun theSmallestInstalledJavaThatIsGoodEnoughIsChosen() {
        install(modernJson(java = 17))
        assertEquals(17, assembler(app(listOf(8, 17, 21))).assemble(request(), surroundings).input.java.major)
        assertEquals(21, assembler(app(listOf(8, 21))).assemble(request(), surroundings).input.java.major)
    }

    @Test fun aGameWithoutAJavaVersionInItsFileGetsJavaEight() {
        install(modernJson(java = null))
        assertEquals(8, assembler(app(listOf(8, 17, 21))).assemble(request(), surroundings).input.java.major)
    }

    @Test fun whenNoBundledJavaIsNewEnoughTheMessageSaysWhatIsNeededAndWhatThereIs() {
        install(modernJson(java = 21))
        val message = refused { assembler(app(listOf(8, 17))).assemble(request(), surroundings) }
        assertTrue(message, message.contains("Java 21"))
        assertTrue(message, message.contains("8, 17"))
        assertFalse(File(paths.runtimesDir, "jre-8").exists())
    }

    @Test fun anAppWithoutAnyJavaSaysSo() {
        install(modernJson())
        val message = refused { assembler(app(emptyList())).assemble(request(), surroundings) }
        assertTrue(message, message.contains("no Java"))
    }

    @Test fun aJavaVersionTheCallerFixedIsUsedWhenItIsGoodEnough() {
        install(modernJson(java = 17))
        assertEquals(21, assembler(app()).assemble(request(java = 21), surroundings).input.java.major)
        assertEquals(17, assembler(app()).assemble(request(java = 17), surroundings).input.java.major)
    }

    @Test fun aFixedJavaThatIsTooOldOrNotInTheAppIsRefused() {
        install(modernJson(java = 17))
        val tooOld = refused { assembler(app()).assemble(request(java = 8), surroundings) }
        assertTrue(tooOld, tooOld.contains("too old"))
        val missing = refused { assembler(app()).assemble(request(java = 19), surroundings) }
        assertTrue(missing, missing.contains("does not contain Java 19"))
    }

    // ---- what is refused before anything is unpacked ---------------------------------------------------------------

    @Test fun gamesThatOnlyKnowSdlAreRefusedBeforeAnythingIsUnpacked() {
        install(modernJson("26.3", java = 25, libs = listOf("org.lwjgl:lwjgl:3.4.3", "org.lwjgl:lwjgl-sdl:3.4.3", "com.google.guava:guava:33.0.0-jre")))
        val a = app(listOf(8, 17, 21, 25))
        val message = refused { assembler(a).assemble(request("26.3"), surroundings) }
        assertTrue(message, message.contains("SDL"))
        assertEquals("nothing was read from the app", 0, a.opened)
        assertFalse(paths.runtimesDir.exists())
        assertFalse(paths.componentsDir.exists())
    }

    @Test fun aVersionThatIsNotInstalledIsRefused() {
        val message = refused { assembler(app()).assemble(request("1.99"), surroundings) }
        assertTrue(message, message.contains("1.99"))
        assertTrue(message, message.contains("not installed"))
    }

    @Test fun aVersionWithAMissingGameFileIsRefusedByTheCommandBuilder() {
        install(modernJson())
        File(paths.gameRoot, "versions/1.20.1/1.20.1.jar").delete()
        val input = assembler(app()).assemble(request(), surroundings).input
        val message = refused { EngineCommand.build(input) }
        assertTrue(message, message.contains("missing"))
    }

    @Test fun badInputIsRefusedWithAClearMessage() {
        install(modernJson())
        val a = app()
        assertTrue(refused { assembler(a).assemble(request(), StartSurroundings(0, 720, "1", "2", null, emptyList())) }.contains("screen"))
        assertTrue(refused { assembler(a).assemble(request(), StartSurroundings(1280, -1, "1", "2", null, emptyList())) }.contains("screen"))
        assertTrue(refused { assembler(a).assemble(LaunchRequest("1.20.1", "Steve", 1024, "vulkan"), surroundings) }.contains("graphics"))
        assertTrue(refused { assembler(a).assemble(LaunchRequest("1.20.1", "a b", 1024, "opengles2"), surroundings) }.isNotEmpty())
        assertEquals("nothing was unpacked for any of these", 0, a.opened)
    }

    @Test fun theAssemblerNeedsToKnowThePhonesMemory() {
        try { assembler(app(), totalRamMb = 0); fail() } catch (e: IllegalArgumentException) { }
    }

    // ---- memory -----------------------------------------------------------------------------------------------------

    @Test fun memoryIsLimitedToWhatThePhoneCanGiveAndThePlayerIsTold() {
        install(modernJson())
        val result = assembler(app(), totalRamMb = 2048).assemble(request(ram = 4096), surroundings)
        assertEquals(1216, result.input.ramMb)
        assertTrue(result.notes.toString(), result.notes.any { it.contains("4096") && it.contains("1216") })
    }

    @Test fun aRequestThatFitsIsLeftAlone() {
        install(modernJson())
        val result = assembler(app(), totalRamMb = 2048).assemble(request(ram = 1000), surroundings)
        assertEquals(1000, result.input.ramMb)
        assertTrue(result.notes.isEmpty())
    }

    // ---- JNA ---------------------------------------------------------------------------------------------------------

    @Test fun jnaGetsTheNativePartThatMatchesWhatTheGameUses() {
        install(modernJson())
        val input = assembler(app()).assemble(request(), surroundings).input
        // jna 5.12.1 is replaced by 5.13.0 on this engine
        assertEquals(File(paths.jnaRoot, "5.13.0"), input.dirs.jnaDir)
        assertEquals("native-5.13.0", File(input.dirs.jnaDir!!, "libjnidispatch.so").readText())
        val launch = EngineCommand.build(input)
        assertTrue(launch.javaArgs.contains("-Djna.boot.library.path=${paths.jnaRoot}/5.13.0"))
    }

    @Test fun aNewerJnaKeepsItsOwnNativePart() {
        install(modernJson(libs = modernLibs - "net.java.dev.jna:jna:5.12.1" + "net.java.dev.jna:jna:5.15.0"))
        assertEquals(File(paths.jnaRoot, "5.15.0"), assembler(app()).assemble(request(), surroundings).input.dirs.jnaDir)
    }

    @Test fun aJnaVersionTheAppDoesNotCarryIsSaidAndTheEnginesOwnCopyIsUsed() {
        install(modernJson(libs = modernLibs - "net.java.dev.jna:jna:5.12.1" + "net.java.dev.jna:jna:5.19.0"))
        val result = assembler(app()).assemble(request(), surroundings)
        assertNull(result.input.dirs.jnaDir)
        assertTrue(result.notes.toString(), result.notes.any { it.contains("5.19.0") })
        assertTrue(EngineCommand.build(result.input).javaArgs.contains("-Djna.boot.library.path=${nativeDir.path}"))
    }

    @Test fun gamesWithoutJnaUnpackNothingForIt() {
        install(modernJson(libs = listOf("org.lwjgl:lwjgl:3.3.3", "org.apache.logging.log4j:log4j-core:2.19.0")))
        val result = assembler(app()).assemble(request(), surroundings)
        assertNull(result.input.dirs.jnaDir)
        assertFalse(paths.jnaRoot.exists())
        assertTrue(result.notes.isEmpty())
    }

    @Test fun aBrokenJnaPackIsANoteAndNotAReasonToStop() {
        install(modernJson())
        val a = app()
        a.files[JnaStore.ZIP_ASSET] = ByteArray(200) { it.toByte() }
        val result = assembler(a).assemble(request(), surroundings)
        assertNull(result.input.dirs.jnaDir)
        assertTrue(result.notes.toString(), result.notes.any { it.contains("JNA") })
    }

    // ---- a 32-bit phone ----------------------------------------------------------------------------------------------

    @Test fun aThirtyTwoBitPhoneGetsTheThirtyTwoBitFiles() {
        install(modernJson(), device32)
        val a = app(javas = listOf(17), cpu = "arm")
        val input = assembler(a, device = device32, cpu = "arm").assemble(request(), surroundings).input
        assertEquals(File(paths.componentsDir, "lwjgl/3.3.3/natives/armeabi-v7a"), input.components.lwjglNativesDir)
        assertEquals("arm32-3.3.3", File(input.components.lwjglNativesDir, "liblwjgl.so").readText())
        assertEquals("arm", input.java.osArch)
        assertNull("the JNA files in the app are for 64-bit phones", input.dirs.jnaDir)
        assertFalse(paths.jnaRoot.exists())
        assertFalse(input.device.is64Bit)
        EngineCommand.build(input)
    }

    @Test fun anAppWithoutTheGraphicsLibrariesForThisPhoneSaysSo() {
        install(modernJson())
        val a = app()
        a.files.keys.removeAll { it.contains("natives/arm64-v8a") }
        val message = refused { assembler(a).assemble(request(), surroundings) }
        assertTrue(message, message.contains("arm64-v8a"))
    }

    // ---- more choices that must reach the command -------------------------------------------------------------------

    @Test fun theChosenGraphicsLayerIsUsed() {
        install(modernJson())
        val input = assembler(app()).assemble(LaunchRequest("1.20.1", "Steve", 1024, "opengles3"), surroundings).input
        assertEquals(RendererSpec.KRYPTON, input.renderer)
        val launch = EngineCommand.build(input)
        assertEquals("opengles3", launch.env["POJAV_RENDERER"])
        assertEquals("libng_gl4es.so", launch.rendererLibrary)
    }

    @Test fun aGameThatAsksForTheNewerLwjglGetsTheNewerBuild() {
        install(modernJson("1.99", libs = listOf("org.lwjgl:lwjgl:3.4.1", "org.lwjgl:lwjgl-glfw:3.4.1", "com.google.guava:guava:33.0.0-jre")))
        val input = assembler(app()).assemble(request("1.99"), surroundings).input
        assertEquals(341, input.components.lwjglVersion)
        assertEquals(File(paths.componentsDir, "lwjgl/3.4.1/natives/arm64-v8a"), input.components.lwjglNativesDir)
        assertEquals("arm64-3.4.1", File(input.components.lwjglNativesDir, "liblwjgl.so").readText())
        assertTrue(input.components.lwjglJars.any { it.name == "lwjgl-3.4.1-merged-modules.jar" })
        assertFalse("only the build the game needs is unpacked", File(paths.componentsDir, "lwjgl/3.3.3").exists())
    }

    @Test fun aPhoneInChinaGetsDnsServersThatAreReachableThere() {
        val china = device64.copy(country = "CN")
        install(modernJson(), china)
        assembler(app(), device = china).assemble(request(), surroundings)
        assertEquals("nameserver 192.168.1.1\nnameserver 223.5.5.5\nnameserver 119.29.29.29\n", paths.resolvConf.readText())
    }

    @Test fun aChangedLogConfigurationInTheAppReplacesTheOldCopy() {
        install(modernJson())
        val a = app()
        val assembler = assembler(a)
        assertEquals("<new-log4j/>", assembler.assemble(request(), surroundings).input.log4jConfig!!.readText())
        a.put("components/log4j-1.12.xml", "<newer-log4j/>")
        assertEquals("<newer-log4j/>", assembler.assemble(request(), surroundings).input.log4jConfig!!.readText())
    }

    @Test fun anAppWithoutJnaFilesStillStartsWithoutComplaint() {
        install(modernJson())
        val a = app()
        a.files.keys.removeAll { it.startsWith("runtimes/jna/") }
        val result = assembler(a).assemble(request(), surroundings)
        assertNull(result.input.dirs.jnaDir)
        assertTrue(result.notes.toString(), result.notes.isEmpty())
        assertFalse(paths.jnaRoot.exists())
    }

    @Test fun anOldGameOnANewerJavaGetsTheWindowSupportThatFitsTheJava() {
        install(legacyJson())
        val input = assembler(app(listOf(17))).assemble(request("1.8.9"), surroundings).input
        assertEquals(17, input.java.major)
        assertTrue(input.components.cacioJars.any { it.name == "cacio-agent.jar" })
        assertFalse(input.components.cacioJars.any { it.name == "ResConfHack.jar" })
    }

    @Test fun aVersionFileWithoutAGameDownloadIsRefusedWithAClearMessage() {
        val json = d("""
            {"id":"broken","type":"release","mainClass":"m","assets":"5","arguments":{"game":[],"jvm":[]},"libraries":[]}
        """)
        File(paths.gameRoot, GameLayout.versionJson("broken")).apply { parentFile.mkdirs(); writeText(json) }
        val a = app()
        val message = refused { assembler(a).assemble(request("broken"), surroundings) }
        assertTrue(message, message.contains("broken"))
        assertTrue(message, message.contains("no game download"))
        assertEquals("nothing was unpacked for a version that cannot be started", 0, a.opened)
    }

    // ---- cancelling later in the preparation ---------------------------------------------------------------------

    @Test fun cancellingWhileTheEngineFilesAreCopiedStopsTheStart() {
        install(modernJson())
        var cancelled = false
        try {
            assembler(app()).assemble(
                request(), surroundings,
                onProgress = { if (it == "Preparing game start helpers") cancelled = true },
                isCancelled = { cancelled }
            )
            fail("the start was not stopped")
        } catch (e: TaskCancelledException) {
            // right: the player cancelled
        }
        assertTrue("the Java runtime was finished before", File(paths.runtimesDir, "jre-17").isDirectory)
        assertFalse(File(paths.componentsDir, "launcher").exists())
        assertFalse(File(paths.componentsDir, "launcher.new").exists())
    }

    @Test fun cancellingWhileTheJnaFilesAreUnpackedStopsTheStart() {
        install(modernJson())
        val a = app()
        var cancelled = false
        val watching = object : AssetSource by a {
            override fun open(path: String): InputStream {
                if (path == JnaStore.VERSION_ASSET) cancelled = true
                return a.open(path)
            }
        }
        try {
            assembler(watching).assemble(request(), surroundings, isCancelled = { cancelled })
            fail("the start was not stopped")
        } catch (e: TaskCancelledException) {
            // right: the player cancelled
        }
        assertFalse(paths.jnaRoot.exists())
        assertFalse(File(tmp, "files/jna.new").exists())
    }

    // ---- reuse, progress, cancelling -----------------------------------------------------------------------------

    @Test fun aSecondStartReusesWhatTheFirstOneUnpacked() {
        install(modernJson())
        val a = app()
        val assembler = assembler(a)
        assembler.assemble(request(), surroundings)
        val firstOpened = a.openedPaths.size
        assembler.assemble(request(), surroundings)
        val second = a.openedPaths.drop(firstOpened)
        assertTrue(second.toString(), second.none { it.endsWith(".tar.xz") || it.endsWith(".jar") || it.endsWith(".so") || it.endsWith(".zip") })
        assertTrue("only version files and the log configuration are read again", second.all { it.endsWith("/version") || it.endsWith(".xml") })
    }

    @Test fun progressIsReported() {
        install(modernJson())
        val messages = ArrayList<String>()
        assembler(app()).assemble(request(), surroundings, onProgress = { messages.add(it) })
        assertTrue(messages.toString(), messages.any { it.contains("Reading 1.20.1") })
        assertTrue(messages.toString(), messages.any { it.contains("Unpacking Java 17") })
        assertTrue(messages.toString(), messages.any { it.contains("Preparing") })
    }

    @Test fun cancellingStopsWithoutBeingMistakenForAProblemOfTheGame() {
        install(modernJson())
        try {
            assembler(app()).assemble(request(), surroundings, isCancelled = { true })
            fail()
        } catch (e: TaskCancelledException) {
            // right: the player cancelled
        }
        assertFalse(File(paths.runtimesDir, "jre-17").exists())
    }

    @Test fun aBrokenAppSaysWhatIsMissing() {
        install(modernJson())
        val a = app()
        a.files.remove("components/launcher/MioLaunchWrapper.jar")
        val input = assembler(a).assemble(request(), surroundings).input
        val message = refused { EngineCommand.build(input) }
        assertTrue(message, message.contains("MioLaunchWrapper.jar"))

        val b = app()
        b.files.remove("components/launcher/version")
        val message2 = refused { assembler(b).assemble(request(), surroundings) }
        assertTrue(message2, message2.contains("incomplete"))
    }
}
