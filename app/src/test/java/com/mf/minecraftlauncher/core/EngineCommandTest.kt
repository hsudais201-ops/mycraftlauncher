package com.mf.minecraftlauncher.core

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * Builds start-up commands for HAND-WRITTEN versions that have the shape of Mojang's files (the modern one follows what
 * the version file of Minecraft 26.3 contains: Java 25, LWJGL 3.4.3, conditional arguments, and a
 * `-Djava.library.path=${natives_directory}/java` argument) on fake engine folders. Nothing is started; the command is
 * checked for what the engine expects. In the fixtures `@{name}` stands for `${name}`.
 */
class EngineCommandTest {
    private val sha = "a".repeat(40)
    private lateinit var tmp: File

    @Before fun setUp() { tmp = Files.createTempDirectory("ec").toFile().canonicalFile }
    @After fun tearDown() { tmp.deleteRecursively() }

    private fun touch(path: String): File = File(tmp, path).also { it.parentFile.mkdirs(); it.writeText("x") }
    private fun d(json: String) = json.replace("@{", "\${")

    // ---- fixtures: versions -------------------------------------------------------------------------------------

    private fun lib(name: String): String {
        val path = MavenName.parse(name)!!.relativePath()
        return """{"name":"$name","downloads":{"artifact":{"path":"$path","sha1":"$sha","size":10,"url":"https://libraries.minecraft.net/$path"}}}"""
    }

    private fun modernJson(extraJvm: String = "", extraGame: String = "", extraLibs: String = "") = d("""
        {"id":"26.3","type":"release","mainClass":"net.minecraft.client.main.Main","assets":"34",
         "assetIndex":{"id":"34","sha1":"$sha","size":10,"totalSize":100,"url":"https://piston-meta.mojang.com/v1/packages/aa/34.json"},
         "downloads":{"client":{"sha1":"$sha","size":10,"url":"https://piston-data.mojang.com/v1/objects/aa/client.jar"}},
         "javaVersion":{"component":"java-runtime-epsilon","majorVersion":25},
         "logging":{"client":{"argument":"-Dlog4j.configurationFile=@{path}","file":{"id":"client-1.21.2.xml","sha1":"$sha","size":10,
           "url":"https://piston-data.mojang.com/v1/objects/aa/client-1.21.2.xml"},"type":"log4j2-xml"}},
         "arguments":{
          "game":["--username","@{auth_player_name}","--version","@{version_name}","--gameDir","@{game_directory}","--assetsDir","@{assets_root}",
            "--assetIndex","@{assets_index_name}","--uuid","@{auth_uuid}","--accessToken","@{auth_access_token}","--clientId","@{clientid}",
            "--xuid","@{auth_xuid}","--versionType","@{version_type}",
            {"rules":[{"action":"allow","features":{"is_demo_user":true}}],"value":"--demo"},
            {"rules":[{"action":"allow","features":{"has_custom_resolution":true}}],"value":["--width","@{resolution_width}","--height","@{resolution_height}"]},
            {"rules":[{"action":"allow","features":{"has_quick_plays_support":true}}],"value":["--quickPlayPath","@{quickPlayPath}"]}$extraGame],
          "jvm":[
            {"rules":[{"action":"allow","os":{"name":"osx"}}],"value":["-XstartOnFirstThread"]},
            {"rules":[{"action":"allow","os":{"name":"windows"}}],"value":"-XX:HeapDumpPath=MojangTricksIntelDriversForPerformance_javaw.exe_minecraft.exe.heapdump"},
            {"rules":[{"action":"allow","os":{"arch":"x86"}}],"value":"-Xss1M"},
            "-XX:StackShadowPages=32","--enable-native-access=ALL-UNNAMED","--add-exports","java.base/jdk.internal.misc=ALL-UNNAMED",
            "-Djava.library.path=@{natives_directory}/java","-Djna.tmpdir=@{natives_directory}/jna",
            "-Dorg.lwjgl.system.SharedLibraryExtractPath=@{natives_directory}/lwjgl","-Dio.netty.native.workdir=@{natives_directory}/netty",
            "-Dminecraft.launcher.brand=@{launcher_name}","-Dminecraft.launcher.version=@{launcher_version}"$extraJvm,"-cp","@{classpath}"]},
         "libraries":[${lib("org.lwjgl:lwjgl:3.4.3")},${lib("com.google.guava:guava:33.0.0-jre")},${lib("org.apache.logging.log4j:log4j-core:2.26.0")}$extraLibs]}
    """)

    private fun modern(extraJvm: String = "", extraGame: String = "", extraLibs: String = "") =
        VersionParser.parse(parseJsonObject(modernJson(extraJvm, extraGame, extraLibs)))

    /** Like Minecraft 1.8.9's file: one string of game arguments, no Java arguments, LWJGL 2, log4j 2.0-beta9, no javaVersion. */
    private fun legacy() = VersionParser.parse(parseJsonObject(d("""
        {"id":"1.8.9","type":"release","mainClass":"net.minecraft.client.main.Main","assets":"1.8",
         "minecraftArguments":"--username @{auth_player_name} --version @{version_name} --gameDir @{game_directory} --assetsDir @{assets_root} --assetIndex @{assets_index_name} --uuid @{auth_uuid} --accessToken @{auth_access_token} --userProperties @{user_properties} --userType @{user_type}",
         "assetIndex":{"id":"1.8","sha1":"$sha","size":10,"totalSize":100,"url":"https://piston-meta.mojang.com/v1/packages/aa/1.8.json"},
         "downloads":{"client":{"sha1":"$sha","size":10,"url":"https://piston-data.mojang.com/v1/objects/aa/client.jar"}},
         "libraries":[${lib("org.lwjgl.lwjgl:lwjgl:2.9.4-nightly-20150209")},${lib("com.google.guava:guava:17.0")},${lib("org.apache.logging.log4j:log4j-core:2.0-beta9")}]}
    """)))

    // ---- fixtures: phone and engine -----------------------------------------------------------------------------

    private val device = DeviceInfo("9", true, "en", "US", "Asia/Karachi", "MT6765", 4)

    private fun runtime(major: Int): Pair<RuntimeLayout, JavaRelease> {
        val home = File(tmp, "runtime/jre$major")
        val libs = if (major == 8) "lib/aarch64" else "lib"
        touch("runtime/jre$major/bin/java")
        touch("runtime/jre$major/$libs/server/libjvm.so")
        touch(if (major == 8) "runtime/jre8/lib/aarch64/jli/libjli.so" else "runtime/jre$major/lib/libjli.so")
        for (n in listOf("libjava", "libnet", "libnio", "libawt", "libverify", "libfreetype", "libawt_headless", "libfontmanager")) {
            touch("runtime/jre$major/$libs/$n.so")
        }
        val release = JavaRelease(if (major == 8) "1.8.0_442" else "$major.0.1", "aarch64", major)
        return RuntimeLayout.detect(home)!! to release
    }

    private fun components(lwjgl: Int, java: Int): EngineComponents {
        val dir = Lwjgl.versionDir(lwjgl)
        val jars = listOf("lwjgl.jar", "lwjgl-$dir-merged-modules.jar", "lwjgl-opengl.jar", "lwjgl-stb.jar", "lwjgl-lwjglx.jar")
            .map { touch("components/lwjgl/$dir/$it") }
        val natives = File(tmp, "components/lwjgl/$dir/natives/arm64-v8a").also { touch("components/lwjgl/$dir/natives/arm64-v8a/liblwjgl.so") }
        val cacio = if (java == 8) {
            listOf("ResConfHack.jar", "cacio-androidnw-1.10-SNAPSHOT.jar", "cacio-shared-1.10-SNAPSHOT.jar").map { touch("components/caciocavallo/$it") }
        } else {
            listOf("cacio-tta-1.19.1-SNAPSHOT.jar", "cacio-agent.jar", "cacio-shared-1.19.1-SNAPSHOT.jar", "version").map { touch("components/caciocavallo17/$it") }
        }
        return EngineComponents(
            lwjglVersion = lwjgl,
            lwjglJars = jars,
            lwjglNativesDir = natives,
            cacioJars = cacio,
            mioLibPatcher = touch("components/launcher/MioLibPatcher.jar"),
            mioLaunchWrapper = touch("components/launcher/MioLaunchWrapper.jar")
        )
    }

    private fun input(version: VersionMetadata, java: Int, device: DeviceInfo = this.device, jna: Boolean = true): EngineLaunchInput {
        val plan = AndroidLibraries.planner(device.ruleContext()).plan(version)
        val root = File(tmp, "games/minecraft")
        for (path in plan.classpath) touch("games/minecraft/$path")
        val (layout, release) = runtime(java)
        val dirs = EngineDirs(
            gameRoot = root,
            nativeLibDir = File(tmp, "app/lib/arm64").path,
            cacheDir = File(tmp, "app/cache"),
            externalFilesDir = File(tmp, "app/external"),
            databasesDir = File(tmp, "app/databases"),
            runtimeModDir = File(tmp, "app/runtime_mod"),
            jnaDir = if (jna) File(tmp, "games/jna_dir/jna/5.13.0") else null,
            resolvConf = File(tmp, "games/resolv.conf")
        )
        return EngineLaunchInput(
            version = version,
            plan = plan,
            profile = OfflineProfile.create("Steve"),
            instanceDir = File(tmp, "games/instances/main"),
            dirs = dirs,
            device = device,
            runtime = layout,
            java = release,
            components = components(Lwjgl.detect(version), java),
            renderer = RendererSpec.GL4ES,
            ramMb = 1024,
            screenWidth = 1280,
            screenHeight = 720,
            launcherName = "MyCraftLauncher",
            launcherVersion = "0.3",
            launcherVersionCode = 3,
            log4jConfig = File(tmp, "games/minecraft/versions/${version.id}/log4j2.xml"),
            javaVmPointer = "123456",
            applicationRef = "app-ref-1",
            systemPath = "/system/bin:/system/xbin"
        )
    }

    private fun modernInput() = input(modern(), 25)
    private fun legacyInput() = input(legacy(), 8)

    private fun List<String>.after(flag: String): String {
        val i = indexOf(flag)
        assertTrue("$flag is missing in $this", i >= 0 && i + 1 < size)
        return this[i + 1]
    }

    private fun List<String>.props(name: String): List<String> = filter { it.startsWith("-D$name=") }.map { it.substringAfter('=') }

    private fun launchError(block: () -> Unit): String {
        try { block() } catch (e: LaunchException) { return e.message ?: "" }
        fail("expected a LaunchException"); return ""
    }

    // ---- the whole command, in order ---------------------------------------------------------------------------

    @Test fun modernVersionOnJava25GivesTheExactCommandTheEngineExpects() {
        val i = modernInput()
        val launch = EngineCommand.build(i)
        val root = i.dirs.gameRoot.path
        val home = i.runtime.home.path
        val natives = i.components.lwjglNativesDir.path
        val nativeLib = i.dirs.nativeLibDir
        val cache = i.dirs.cacheDir.path
        val cacio = File(tmp, "components/caciocavallo17")
        val linker = i.runtime.libraryPath(true, i.dirs.jnaDir, i.dirs.runtimeModDir, natives, nativeLib)
        val lw = File(tmp, "components/lwjgl/3.4.1")
        val classpath = listOf(
            "$lw/lwjgl.jar", "$lw/lwjgl-3.4.1-merged-modules.jar", "$lw/lwjgl-opengl.jar", "$lw/lwjgl-stb.jar",
            "${tmp}/components/launcher/MioLaunchWrapper.jar",
            "$root/libraries/com/google/guava/guava/33.0.0-jre/guava-33.0.0-jre.jar",
            "$root/libraries/org/apache/logging/log4j/log4j-core/2.26.0/log4j-core-2.26.0.jar",
            "$root/versions/26.3/26.3.jar"
        ).joinToString(":")

        val expected = ArrayList<String>()
        expected += "$home/bin/java"
        expected += listOf(
            "-Djava.home=$home", "-Djava.io.tmpdir=$cache", "-Djna.boot.library.path=${i.dirs.jnaDir!!.path}",
            "-Duser.home=$root", "-Duser.language=en", "-Duser.country=US", "-Duser.timezone=Asia/Karachi",
            "-Dos.name=Linux", "-Dos.version=Android-9", "-Dpojav.path.minecraft=$root",
            "-Dpojav.path.private.account=${i.dirs.databasesDir.path}", "-Dorg.lwjgl.vulkan.libname=libvulkan.so",
            "-Dorg.lwjgl.librarypath=$natives", "-Dglfwstub.windowWidth=1280", "-Dglfwstub.windowHeight=720",
            "-Dglfwstub.initEgl=false", "-Dext.net.resolvPath=${i.dirs.resolvConf.path}",
            "-Dlog4j2.formatMsgNoLookups=true", "-Djava.rmi.server.useCodebaseOnly=true",
            "-Dcom.sun.jndi.rmi.object.trustURLCodebase=false", "-Dcom.sun.jndi.cosnaming.object.trustURLCodebase=false",
            "-Djdk.lang.Process.launchMechanism=FORK", "-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8",
            "-Dsun.stderr.encoding=UTF-8", "-Dcpu.name=MT6765",
            "-Xms1024M", "-Xmx1024M", "-Dorg.lwjgl.openal.libname=$nativeLib/libopenal.so",
            "-Dorg.lwjgl.freetype.libname=$natives/libfreetype.so", "-Dorg.lwjgl.spvc.libname=spirv-cross-c-shared",
            "-Dorg.lwjgl.system.allocator=system", "-XX:ActiveProcessorCount=4", "-Dorg.lwjgl.opengl.libname=libgl4es_114.so",
            "-Djava.awt.headless=false", "-Dcacio.managed.screensize=1280x720", "-Dcacio.font.fontmanager=sun.awt.X11FontManager",
            "-Dcacio.font.fontscaler=sun.font.FreetypeFontScaler", "-Dswing.defaultlaf=javax.swing.plaf.nimbus.NimbusLookAndFeel",
            "-Dawt.toolkit=com.github.caciocavallosilano.cacio.ctc.CTCToolkit",
            "-Djava.awt.graphicsenv=com.github.caciocavallosilano.cacio.ctc.CTCGraphicsEnvironment",
            "-javaagent:$cacio/cacio-agent.jar",
            "--add-exports=java.desktop/java.awt=ALL-UNNAMED", "--add-exports=java.desktop/java.awt.peer=ALL-UNNAMED",
            "--add-exports=java.desktop/sun.awt.image=ALL-UNNAMED", "--add-exports=java.desktop/sun.java2d=ALL-UNNAMED",
            "--add-exports=java.desktop/java.awt.dnd.peer=ALL-UNNAMED", "--add-exports=java.desktop/sun.awt=ALL-UNNAMED",
            "--add-exports=java.desktop/sun.awt.event=ALL-UNNAMED", "--add-exports=java.desktop/sun.awt.datatransfer=ALL-UNNAMED",
            "--add-exports=java.desktop/sun.font=ALL-UNNAMED", "--add-exports=java.base/sun.security.action=ALL-UNNAMED",
            "--add-opens=java.base/java.util=ALL-UNNAMED", "--add-opens=java.desktop/java.awt=ALL-UNNAMED",
            "--add-opens=java.desktop/sun.font=ALL-UNNAMED", "--add-opens=java.desktop/sun.java2d=ALL-UNNAMED",
            "--add-opens=java.base/java.lang.reflect=ALL-UNNAMED", "--add-opens=java.base/java.net=ALL-UNNAMED",
            "-Xbootclasspath/a:$cacio/cacio-agent.jar:$cacio/cacio-shared-1.19.1-SNAPSHOT.jar:$cacio/cacio-tta-1.19.1-SNAPSHOT.jar",
            "-javaagent:${tmp}/components/launcher/MioLibPatcher.jar",
            "-Dlog4j.configurationFile=$root/versions/26.3/log4j2.xml",
            "-Dminecraft.client.jar=$root/versions/26.3/26.3.jar",
            "-Dminecraft.launcher.brand=MyCraftLauncher", "-Dminecraft.launcher.version=0.3",
            // the version file's own Java arguments (the rules for macOS, Windows and x86 do not apply)
            "-XX:StackShadowPages=32", "--enable-native-access=ALL-UNNAMED",
            "--add-exports", "java.base/jdk.internal.misc=ALL-UNNAMED",
            "-Djava.library.path=$linker", "-Djna.tmpdir=$cache/jna", "-Dorg.lwjgl.system.SharedLibraryExtractPath=$cache/lwjgl",
            "-Dio.netty.native.workdir=$cache/netty",
            "-Dminecraft.launcher.brand=MyCraftLauncher", "-Dminecraft.launcher.version=0.3", "-cp", classpath,
            "--add-exports", "net.minecraft.client.main/net.minecraft.client.main=ALL-UNNAMED",
            "mio.Wrapper", "net.minecraft.client.main.Main",
            "--username", "Steve", "--version", "26.3", "--gameDir", "${tmp}/games/instances/main", "--assetsDir", "$root/assets",
            "--assetIndex", "34", "--uuid", OfflineProfile.create("Steve").uuidText, "--accessToken", "0",
            "--clientId", "", "--xuid", "", "--versionType", "release"
        )
        assertEquals(expected, launch.javaArgs)
        assertEquals(emptyList<String>(), launch.warnings)
        assertEquals(linker, launch.linkerPath)
    }

    // ---- version rules and substitutions -----------------------------------------------------------------------

    @Test fun rulesForOtherSystemsAndGameFeaturesAreLeftOut() {
        val args = EngineCommand.build(modernInput()).javaArgs
        for (not in listOf("-XstartOnFirstThread", "-Xss1M", "--demo", "--width", "--height", "--quickPlayPath")) {
            assertFalse("$not must not be passed", args.contains(not))
        }
        assertFalse(args.any { it.startsWith("-XX:HeapDumpPath") })
    }

    @Test fun nothingIsLeftUnfilledInTheCommandsOfKnownVersions() {
        for (i in listOf(modernInput(), legacyInput())) {
            val args = EngineCommand.build(i).javaArgs
            assertTrue(args.filter { it.contains("\${") }.toString(), args.none { it.contains("\${") })
        }
    }

    @Test fun javaLibraryPathAndWritableFoldersAreRedirected() {
        val i = modernInput()
        val args = EngineCommand.build(i).javaArgs
        val linker = EngineCommand.build(i).linkerPath
        // Mojang points the library path at a sub-folder (".../java"); the engine has a single flat search path
        assertEquals(listOf(linker), args.props("java.library.path"))
        assertFalse(args.any { it.endsWith("/java") && it.startsWith("-Djava.library.path") })
        val cache = i.dirs.cacheDir.path
        assertEquals(listOf("$cache/jna"), args.props("jna.tmpdir"))
        assertEquals(listOf("$cache/lwjgl"), args.props("org.lwjgl.system.SharedLibraryExtractPath"))
        assertEquals(listOf("$cache/netty"), args.props("io.netty.native.workdir"))
    }

    @Test fun ignoreListGetsTheVersionJarAppended() {
        val v = modern(extraJvm = ""","-DignoreList=bootstraplauncher,securejarhandler,@{version_name}.jar"""")
        val args = EngineCommand.build(input(v, 25)).javaArgs
        assertEquals(listOf("bootstraplauncher,securejarhandler,26.3.jar,26.3.jar"), args.props("ignoreList"))
    }

    @Test fun classpathIsLwjglThenLaunchHelperThenLibrariesThenGameJar() {
        val i = modernInput()
        val cp = EngineCommand.build(i).javaArgs.after("-cp").split(":")
        assertEquals(
            listOf("lwjgl.jar", "lwjgl-3.4.1-merged-modules.jar", "lwjgl-opengl.jar", "lwjgl-stb.jar", "MioLaunchWrapper.jar",
                "guava-33.0.0-jre.jar", "log4j-core-2.26.0.jar", "26.3.jar"),
            cp.map { File(it).name }
        )
        assertFalse("the engine's own LWJGL replaces the game's", cp.any { it.contains("lwjgl-3.4.3") || it.contains("lwjglx") })
    }

    @Test fun oldGamesGetTheLwjgl2BridgeAndAClassPathOfTheirOwn() {
        val i = legacyInput()
        val args = EngineCommand.build(i).javaArgs
        assertEquals("exactly one -cp", 1, args.count { it == "-cp" })
        val cp = args.after("-cp").split(":").map { File(it).name }
        assertEquals(
            listOf("lwjgl.jar", "lwjgl-3.3.3-merged-modules.jar", "lwjgl-opengl.jar", "lwjgl-stb.jar", "lwjgl-lwjglx.jar",
                "MioLaunchWrapper.jar", "guava-17.0.jar", "log4j-core-2.0-beta9.jar", "1.8.9.jar"),
            cp
        )
        // version files before 1.13 list no Java arguments, so there is no -Djava.library.path either
        assertTrue(args.props("java.library.path").isEmpty())
        assertEquals("net.minecraft.client.main.Main", args[args.indexOf("mio.Wrapper") + 1])
    }

    @Test fun oldStyleGameArgumentsAreSplitAndFilled() {
        val i = legacyInput()
        val args = EngineCommand.build(i).javaArgs
        val game = args.subList(args.indexOf("net.minecraft.client.main.Main") + 1, args.size)
        assertEquals(
            listOf("--username", "Steve", "--version", "1.8.9", "--gameDir", "${tmp}/games/instances/main",
                "--assetsDir", "${i.dirs.gameRoot.path}/assets", "--assetIndex", "1.8", "--uuid", OfflineProfile.create("Steve").uuidText,
                "--accessToken", "0", "--userProperties", "{}", "--userType", "msa"),
            game
        )
    }

    @Test fun offlinePlayerIdIsTheOneAServerDerivesFromTheName() {
        val args = EngineCommand.build(modernInput()).javaArgs
        val uuid = args.after("--uuid")
        assertEquals(32, uuid.length)
        assertTrue(uuid.all { it in "0123456789abcdef" })
        assertEquals(java.util.UUID.nameUUIDFromBytes("OfflinePlayer:Steve".toByteArray()).toString().replace("-", ""), uuid)
        assertEquals("Steve", args.after("--username"))
    }

    @Test fun unknownPlaceholdersAreReportedNotHidden() {
        val v = modern(extraGame = """,{"value":["--mystery","@{brand_new_thing}"]}""")
        val launch = EngineCommand.build(input(v, 25))
        assertEquals("passed on unchanged", "\${brand_new_thing}", launch.javaArgs.after("--mystery"))
        assertEquals(1, launch.warnings.size)
        assertTrue(launch.warnings[0], launch.warnings[0].contains("\${brand_new_thing}"))
    }

    @Test fun unknownPlaceholdersInJavaArgumentsAreReportedToo() {
        val v = modern(extraJvm = """,{"value":["-Dmystery=@{brand_new_jvm_thing}"]}""")
        val launch = EngineCommand.build(input(v, 25))
        assertTrue("passed on unchanged", launch.javaArgs.contains("-Dmystery=\${brand_new_jvm_thing}"))
        assertEquals(1, launch.warnings.size)
        assertTrue(launch.warnings[0], launch.warnings[0].contains("\${brand_new_jvm_thing}"))
    }

    @Test fun sdlOnlyGamesStopTheLaunch() {
        val v = modern(extraLibs = "," + lib("org.lwjgl:lwjgl-sdl:3.4.3"))
        val message = launchError { EngineCommand.build(input(v, 25)) }
        assertTrue(message, message.contains("SDL"))
        // the same game with a window library of the GLFW kind is left alone
        val both = modern(extraLibs = "," + lib("org.lwjgl:lwjgl-sdl:3.4.3") + "," + lib("org.lwjgl:lwjgl-glfw:3.4.3"))
        EngineCommand.build(input(both, 25))
    }

    @Test fun userGameArgumentsComeLast() {
        val i = modernInput().copy(userGameArgs = "--quickPlaySingleplayer \"My World\"")
        val args = EngineCommand.build(i).javaArgs
        assertEquals(listOf("--quickPlaySingleplayer", "My World"), args.takeLast(2))
    }

    // ---- the user's own Java arguments --------------------------------------------------------------------------

    @Test fun userArgumentsReplaceDefaultsButMemoryAndGraphicsStayWithTheLauncher() {
        val text = "-Xmx9G -Xms8G -Dfoo=bar \"-Dpath=a b\" -Duser.language=fr -XX:ActiveProcessorCount=99 " +
            "-Dorg.lwjgl.opengl.libname=evil.so -Dorg.lwjgl.freetype.libname=/pc/libfreetype.so -d32 -Xint -XX:+UseLargePages -Xss4M"
        val args = EngineCommand.build(modernInput().copy(userJvmArgs = text)).javaArgs
        assertEquals(listOf("-Xms1024M"), args.filter { it.startsWith("-Xms") })
        assertEquals(listOf("-Xmx1024M"), args.filter { it.startsWith("-Xmx") })
        assertEquals(listOf("4"), args.filter { it.startsWith("-XX:ActiveProcessorCount") }.map { it.substringAfter('=') })
        assertEquals(listOf("libgl4es_114.so"), args.props("org.lwjgl.opengl.libname"))
        assertEquals(1, args.props("org.lwjgl.freetype.libname").size)
        assertTrue(args.props("org.lwjgl.freetype.libname")[0].endsWith("natives/arm64-v8a/libfreetype.so"))
        for (gone in listOf("-d32", "-Xint", "-XX:+UseLargePages")) assertFalse(gone, args.contains(gone))
        assertTrue(args.contains("-Xss4M"))
        assertTrue(args.contains("-Dfoo=bar"))
        assertTrue("quotes keep the space", args.contains("-Dpath=a b"))
        assertEquals("the user's value replaces the default", listOf("fr"), args.props("user.language"))
        assertTrue("user arguments come first", args.indexOf("-Dfoo=bar") < args.indexOf("-Dos.name=Linux"))
    }

    @Test fun aLongerPropertyNameDoesNotCancelADefault() {
        val args = EngineCommand.build(modernInput().copy(userJvmArgs = "-Djava.home.extra=1 -Duser.home2=x")).javaArgs
        assertEquals(1, args.props("java.home").size)
        assertEquals(1, args.props("user.home").size)
        assertTrue(args.contains("-Djava.home.extra=1"))
    }

    @Test fun userCannotSwitchOffTheLog4jAndJndiProtections() {
        val text = "-Dlog4j2.formatMsgNoLookups=false -Djava.rmi.server.useCodebaseOnly=false " +
            "-Dcom.sun.jndi.rmi.object.trustURLCodebase=true -Dcom.sun.jndi.cosnaming.object.trustURLCodebase=true"
        val launch = EngineCommand.build(modernInput().copy(userJvmArgs = text))
        val args = launch.javaArgs
        assertEquals(listOf("true"), args.props("log4j2.formatMsgNoLookups"))
        assertEquals(listOf("true"), args.props("java.rmi.server.useCodebaseOnly"))
        assertEquals(listOf("false"), args.props("com.sun.jndi.rmi.object.trustURLCodebase"))
        assertEquals(listOf("false"), args.props("com.sun.jndi.cosnaming.object.trustURLCodebase"))
        assertEquals(1, launch.warnings.size)
        assertTrue(launch.warnings[0].contains("formatMsgNoLookups=false"))
    }

    @Test fun countryIsLeftOutWhenThePhoneHasNone() {
        val args = EngineCommand.build(input(modern(), 25, device.copy(country = "", language = ""))).javaArgs
        assertTrue(args.props("user.country").isEmpty())
        assertEquals(listOf("en"), args.props("user.language"))
    }

    @Test fun jnaFolderIsUsedWhenThereIsOne() {
        val withJna = EngineCommand.build(input(modern(), 25, jna = true))
        val i = input(modern(), 25, jna = false)
        val without = EngineCommand.build(i)
        assertEquals(1, withJna.javaArgs.props("jna.boot.library.path").size)
        assertTrue(withJna.javaArgs.props("jna.boot.library.path")[0].endsWith("games/jna_dir/jna/5.13.0"))
        assertTrue(withJna.linkerPath.contains("games/jna_dir/jna/5.13.0"))
        assertEquals(listOf(i.dirs.nativeLibDir), without.javaArgs.props("jna.boot.library.path"))
    }

    // ---- the AWT layer depends on the Java version ---------------------------------------------------------------

    @Test fun java8GetsTheOldAwtLayerAndNoModuleFlags() {
        val i = legacyInput()
        val args = EngineCommand.build(i).javaArgs
        assertEquals(listOf("net.java.openjdk.cacio.ctc.CTCToolkit"), args.props("awt.toolkit"))
        assertEquals(listOf("net.java.openjdk.cacio.ctc.CTCGraphicsEnvironment"), args.props("java.awt.graphicsenv"))
        val boot = args.single { it.startsWith("-Xbootclasspath/") }
        val dir = File(tmp, "components/caciocavallo")
        assertEquals("-Xbootclasspath/p:$dir/ResConfHack.jar:$dir/cacio-androidnw-1.10-SNAPSHOT.jar:$dir/cacio-shared-1.10-SNAPSHOT.jar", boot)
        assertTrue(args.none { it.startsWith("--add-exports") || it.startsWith("--add-opens") })
        assertEquals("only the patcher agent", 1, args.count { it.startsWith("-javaagent:") })
    }

    @Test fun newerJavaGetsTheAgentAndTheModuleFlags() {
        val i = input(modern(), 25)
        val args = EngineCommand.build(i).javaArgs
        assertEquals(2, args.count { it.startsWith("-javaagent:") })
        val agent = args.indexOfFirst { it.startsWith("-javaagent:") && it.endsWith("cacio-agent.jar") }
        val boot = args.indexOfFirst { it.startsWith("-Xbootclasspath/a:") }
        assertTrue(agent in 0 until boot)
        assertEquals("16 module flags between the agent and the boot class path", 16, boot - agent - 1)
        assertTrue(args.contains("--add-exports=java.desktop/java.awt=ALL-UNNAMED"))
        assertTrue(args.contains("--add-opens=java.base/java.net=ALL-UNNAMED"))
        assertFalse("not a jar of the AWT layer", args[boot].contains("/version"))
        // the patcher agent is registered after the cacio agent and before the class path
        assertTrue(agent < args.indexOfFirst { it.endsWith("MioLibPatcher.jar") })
        assertTrue(args.indexOfFirst { it.endsWith("MioLibPatcher.jar") } < args.indexOf("-cp"))
    }

    @Test fun java17AlsoGetsTheModernSetup() {
        val i = input(modern().copy(javaMajorVersion = 17), 17)
        val args = EngineCommand.build(i).javaArgs
        assertEquals(listOf("com.github.caciocavallosilano.cacio.ctc.CTCToolkit"), args.props("awt.toolkit"))
        assertEquals("net.minecraft.client.main/net.minecraft.client.main=ALL-UNNAMED", args[args.indexOf("mio.Wrapper") - 1])
    }

    // ---- environment, libraries to load, working folder ---------------------------------------------------------

    @Test fun environmentHasWhatTheNativeLayerReads() {
        val i = modernInput()
        val env = EngineCommand.build(i).env
        assertEquals(i.dirs.nativeLibDir, env["POJAV_NATIVEDIR"])
        assertEquals(i.runtime.javaHome.path, env["JAVA_HOME"])
        assertEquals(i.dirs.externalFilesDir.path, env["HOME"])
        assertEquals(i.dirs.cacheDir.path, env["TMPDIR"])
        assertEquals("${i.runtime.home.path}/bin:/system/bin:/system/xbin", env["PATH"])
        assertEquals("1280", env["AWTSTUB_WIDTH"]); assertEquals("720", env["AWTSTUB_HEIGHT"])
        assertEquals("123456", env["DALVIK_JAVAVM"]); assertEquals("app-ref-1", env["DALVIK_APPLICATION"])
        assertEquals("opensl", env["ALSOFT_DRIVERS"])
        assertEquals(i.dirs.runtimeModDir!!.path, env["MOD_ANDROID_RUNTIME"])
        assertEquals("3", env["ZALITH_VERSION_CODE"])
        val ld = env["LD_LIBRARY_PATH"]!!.split(":")
        assertEquals(i.components.lwjglNativesDir.path, ld.first())
        assertEquals(i.dirs.nativeLibDir, ld.last())
        assertTrue(ld.containsAll(listOf("/system/lib64", "/vendor/lib64", "/vendor/lib64/hw", "/system_ext/lib64")))
    }

    @Test fun smallPhonesWithoutTheStandardFoldersStillWork() {
        val i = input(modern(), 25, device.copy(is64Bit = false))
        val launch = EngineCommand.build(i)
        assertTrue(launch.env["LD_LIBRARY_PATH"]!!.split(":").containsAll(listOf("/system/lib", "/vendor/lib")))
        assertFalse(launch.env["LD_LIBRARY_PATH"]!!.contains("lib64"))
        assertFalse(launch.linkerPath.contains("lib64"))
        assertFalse("32-bit ARM is not the 32-bit PC the rule is meant for", launch.javaArgs.contains("-Xss1M"))
        val noExtras = i.copy(
            dirs = i.dirs.copy(runtimeModDir = null, jnaDir = null),
            systemPath = null
        )
        val env = EngineCommand.build(noExtras).env
        assertEquals("", env["MOD_ANDROID_RUNTIME"])
        assertEquals("${i.runtime.home.path}/bin", env["PATH"])
    }

    @Test fun rendererChoosesTheGraphicsEnvironment() {
        val gl4es = EngineCommand.build(modernInput())
        assertEquals("opengles2", gl4es.env["POJAV_RENDERER"]); assertEquals("opengles2", gl4es.env["SDL_OPENGL_LIBRARY"])
        assertEquals("2", gl4es.env["LIBGL_ES"]); assertEquals("1", gl4es.env["LIBGL_NOERROR"])
        assertNull(gl4es.env["POJAVEXEC_EGL"])
        assertEquals("libgl4es_114.so", gl4es.rendererLibrary)

        val krypton = EngineCommand.build(modernInput().copy(renderer = RendererSpec.KRYPTON))
        assertEquals("opengles3", krypton.env["POJAV_RENDERER"]); assertEquals("3", krypton.env["LIBGL_ES"])
        assertEquals("31", krypton.env["LIBGL_GL"]); assertEquals("1", krypton.env["LIBGL_USE_MC_COLOR"])
        assertEquals(listOf("libng_gl4es.so"), krypton.javaArgs.props("org.lwjgl.opengl.libname"))

        val withEgl = EngineCommand.build(modernInput().copy(renderer = RendererSpec("x", "X", "libx.so", egl = "libegl_x.so")))
        assertEquals("libegl_x.so", withEgl.env["POJAVEXEC_EGL"])
        assertEquals("${modernInput().dirs.nativeLibDir}/libegl_x.so", withEgl.env["SDL_EGL_LIBRARY"])
    }

    @Test fun extraEnvironmentWinsOverTheComputedOne() {
        val env = EngineCommand.build(modernInput().copy(extraEnv = mapOf("LIBGL_ES" to "3", "JSP" to "/x/libjsph25.so"))).env
        assertEquals("3", env["LIBGL_ES"]); assertEquals("/x/libjsph25.so", env["JSP"])
    }

    @Test fun librariesAreLoadedRuntimeFirstThenOpenAl() {
        val i = modernInput()
        val dl = EngineCommand.build(i).dlopen
        assertEquals("${i.runtime.home.path}/lib/libjli.so", dl[0])
        assertEquals("${i.runtime.home.path}/lib/server/libjvm.so", dl[1])
        assertEquals("${i.dirs.nativeLibDir}/libopenal.so", dl.last())
        assertEquals(dl.size, dl.distinct().size)
    }

    @Test fun gameStartsInItsInstanceFolder() {
        val i = modernInput()
        assertEquals(i.instanceDir, EngineCommand.build(i).workingDir)
        assertEquals("$tmp/games/instances/main", EngineCommand.build(i).javaArgs.after("--gameDir"))
    }

    @Test fun javaProgramIsFirstAndLogHidesTheAccessToken() {
        val launch = EngineCommand.build(modernInput())
        assertTrue(launch.javaArgs[0].endsWith("runtime/jre25/bin/java"))
        assertEquals("0", launch.javaArgs.after("--accessToken"))
        val shown = launch.redactedArgs()
        assertEquals("********", shown.after("--accessToken"))
        val tokenAt = launch.javaArgs.indexOf("--accessToken") + 1
        assertEquals("only the token itself is hidden", launch.javaArgs.toMutableList().also { it[tokenAt] = "********" }, shown)
    }

    @Test fun log4jConfigurationIsPassedOnlyWhenThereIsOne() {
        val none = EngineCommand.build(modernInput().copy(log4jConfig = null)).javaArgs
        assertTrue(none.props("log4j.configurationFile").isEmpty())
        assertEquals(1, EngineCommand.build(modernInput()).javaArgs.props("log4j.configurationFile").size)
    }

    // ---- refusals ------------------------------------------------------------------------------------------------

    @Test fun aJavaThatIsTooOldIsRefusedWithBothNumbers() {
        val message = launchError { EngineCommand.build(input(modern(), 17)) }
        assertTrue(message, message.contains("26.3") && message.contains("Java 25") && message.contains("17"))
    }

    @Test fun aNewerJavaThanNeededIsAccepted() {
        EngineCommand.build(input(legacy(), 17))
    }

    @Test fun missingGameFileStopsTheLaunchWithARepairHint() {
        val i = modernInput()
        File(i.dirs.gameRoot, "libraries/com/google/guava/guava/33.0.0-jre/guava-33.0.0-jre.jar").delete()
        val message = launchError { EngineCommand.build(i) }
        assertTrue(message, message.contains("guava-33.0.0-jre.jar") && message.contains("Repair"))
    }

    @Test fun anUnsafePathInThePlanIsRefused() {
        val i = modernInput()
        val bad = i.copy(plan = i.plan.copy(classpath = listOf("../outside.jar") + i.plan.classpath))
        launchError { EngineCommand.build(bad) }
    }

    @Test fun aPlanWithoutGameFilesIsRefused() {
        val i = modernInput()
        assertTrue(launchError { EngineCommand.build(i.copy(plan = i.plan.copy(classpath = emptyList()))) }.contains("no game files"))
    }

    @Test fun badSettingsAreRefused() {
        val i = modernInput()
        assertTrue(launchError { EngineCommand.build(i.copy(ramMb = 255)) }.contains("memory"))
        EngineCommand.build(i.copy(ramMb = 256))
        assertTrue(launchError { EngineCommand.build(i.copy(screenWidth = 0)) }.contains("screen"))
        assertTrue(launchError { EngineCommand.build(i.copy(screenHeight = -1)) }.contains("screen"))
        assertTrue(launchError { EngineCommand.build(i.copy(version = i.version.copy(mainClass = null))) }.contains("main class"))
    }

    @Test fun anIncompleteEngineIsReportedByName() {
        val i = modernInput()
        File(i.components.mioLaunchWrapper.path).delete()
        assertTrue(launchError { EngineCommand.build(i) }.contains("MioLaunchWrapper.jar"))

        val j = modernInput()
        File(j.components.mioLibPatcher.path).delete()
        assertTrue(launchError { EngineCommand.build(j) }.contains("MioLibPatcher.jar"))

        assertTrue(launchError { EngineCommand.build(modernInput().copy(components = modernInput().components.copy(lwjglJars = emptyList()))) }
            .contains("LWJGL"))
        assertTrue(launchError { EngineCommand.build(modernInput().copy(components = modernInput().components.copy(cacioJars = emptyList()))) }
            .contains("Caciocavallo"))
        val noAgent = modernInput().let { it.copy(components = it.components.copy(cacioJars = it.components.cacioJars.filter { f -> f.name != "cacio-agent.jar" })) }
        assertTrue(launchError { EngineCommand.build(noAgent) }.contains("cacio-agent.jar"))
    }

    // ---- small helpers -------------------------------------------------------------------------------------------

    @Test fun argumentTextSplitsLikeAShell() {
        assertEquals(listOf("-Xmx2G", "-Dx=1"), ArgumentText.split("-Xmx2G  -Dx=1"))
        assertEquals(listOf("-Dpath=a b", "-Dy"), ArgumentText.split("\"-Dpath=a b\" -Dy"))
        assertEquals(listOf("-Dpath=a b"), ArgumentText.split("-Dpath=\"a b\""))
        assertEquals(listOf("a", "b", "c"), ArgumentText.split("a\tb\nc"))
        assertEquals(listOf("-Dq=a\\\"b"), ArgumentText.split("-Dq=a\\\"b"))
        assertEquals(listOf("-Da=b c"), ArgumentText.split("-Da=\"b c"))
        assertEquals(emptyList<String>(), ArgumentText.split(""))
        assertEquals(emptyList<String>(), ArgumentText.split("   \"\"  "))
    }

    @Test fun placeholdersAreFilledOrReported() {
        val values = mapOf("a" to "1", "b_c" to "two")
        assertEquals("x1-two-\${zzz}", ArgumentText.expand("x\${a}-\${b_c}-\${zzz}", values))
        assertEquals(listOf("\${zzz}", "\${quickPlayPath}"), ArgumentText.unresolved("x\${zzz} \${quickPlayPath}"))
        assertEquals(emptyList<String>(), ArgumentText.unresolved("plain \$ text {x}"))
    }

    @Test fun nearestInstalledJavaIsChosen() {
        val all = listOf(8, 17, 21, 25)
        assertEquals(8, RuntimeChoice.pick(8, all))
        assertEquals(17, RuntimeChoice.pick(16, all))
        assertEquals(17, RuntimeChoice.pick(17, all))
        assertEquals(21, RuntimeChoice.pick(18, all))
        assertEquals(25, RuntimeChoice.pick(22, listOf(25, 8)))
        assertNull(RuntimeChoice.pick(26, all))
        assertNull(RuntimeChoice.pick(8, emptyList()))
        assertEquals(17, RuntimeChoice.pick(8, listOf(17)))
    }

    @Test fun logConfigurationDependsOnTheLog4jOfTheGame() {
        assertEquals(Log4jChoice.OLD_ASSET, Log4jChoice.assetFor(legacy()))
        assertEquals(Log4jChoice.NEW_ASSET, Log4jChoice.assetFor(modern()))
        fun withLog4j(version: String) = VersionParser.parse(parseJsonObject(
            """{"id":"x","libraries":[${lib("org.apache.logging.log4j:log4j-core:$version")}]}"""))
        assertEquals(Log4jChoice.OLD_ASSET, Log4jChoice.assetFor(withLog4j("2.0-rc1")))
        assertEquals(Log4jChoice.OLD_ASSET, Log4jChoice.assetFor(withLog4j("2.7")))
        assertEquals(Log4jChoice.NEW_ASSET, Log4jChoice.assetFor(withLog4j("2.8.1")))
        assertEquals(Log4jChoice.NEW_ASSET, Log4jChoice.assetFor(withLog4j("2.17.1")))
        assertEquals(Log4jChoice.NEW_ASSET, Log4jChoice.assetFor(withLog4j("2.100")))
        val none = VersionParser.parse(parseJsonObject("""{"id":"x","libraries":[${lib("com.google.guava:guava:17.0")}]}"""))
        assertEquals(Log4jChoice.NEW_ASSET, Log4jChoice.assetFor(none))
    }
}
