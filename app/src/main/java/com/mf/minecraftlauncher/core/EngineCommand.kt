package com.mf.minecraftlauncher.core

import java.io.File

/**
 * Builds the command that starts Minecraft inside the app's own process through the game engine (an embedded Java
 * runtime plus LWJGL and a graphics translation layer), the way the Pojav/Zalith family of launchers does it.
 *
 * The recipe (which options, in which order, which environment variables, which libraries to load first) was taken
 * over from Zalith Launcher 2 (GPL-3.0), because the engine's native code and Java helpers expect exactly this. Where the
 * original cut corners it is stricter here: version rules are evaluated instead of ignored, missing files stop the launch
 * with a clear message instead of a crash later, and a user's own arguments cannot switch off the protections against the
 * log4j / JNDI remote-code-execution holes.
 *
 * Nothing here touches Android: see [EngineLaunchInput].
 */
object EngineCommand {
    const val MIN_RAM_MB = 256

    /** Properties that keep attackers from running code through log messages or JNDI; user arguments cannot replace them. */
    private val PROTECTED_PROPERTIES = listOf(
        "log4j2.formatMsgNoLookups",
        "java.rmi.server.useCodebaseOnly",
        "com.sun.jndi.rmi.object.trustURLCodebase",
        "com.sun.jndi.cosnaming.object.trustURLCodebase"
    )

    /** User arguments with these beginnings are removed: the launcher decides memory, core count and graphics libraries. */
    private val PURGED_PREFIXES = listOf(
        "-Xms", "-Xmx", "-d32", "-d64", "-Xint",
        "-XX:+UseTransparentHugePages", "-XX:+UseLargePagesInMetaspace", "-XX:+UseLargePages",
        "-Dorg.lwjgl.opengl.libname",
        // a Freetype built for a PC does not run on Android
        "-Dorg.lwjgl.freetype.libname",
        // replaced by the real number of cores
        "-XX:ActiveProcessorCount"
    )

    private val CACIO_17_EXPORTS = listOf(
        "--add-exports=java.desktop/java.awt=ALL-UNNAMED",
        "--add-exports=java.desktop/java.awt.peer=ALL-UNNAMED",
        "--add-exports=java.desktop/sun.awt.image=ALL-UNNAMED",
        "--add-exports=java.desktop/sun.java2d=ALL-UNNAMED",
        "--add-exports=java.desktop/java.awt.dnd.peer=ALL-UNNAMED",
        "--add-exports=java.desktop/sun.awt=ALL-UNNAMED",
        "--add-exports=java.desktop/sun.awt.event=ALL-UNNAMED",
        "--add-exports=java.desktop/sun.awt.datatransfer=ALL-UNNAMED",
        "--add-exports=java.desktop/sun.font=ALL-UNNAMED",
        "--add-exports=java.base/sun.security.action=ALL-UNNAMED",
        "--add-opens=java.base/java.util=ALL-UNNAMED",
        "--add-opens=java.desktop/java.awt=ALL-UNNAMED",
        "--add-opens=java.desktop/sun.font=ALL-UNNAMED",
        "--add-opens=java.desktop/sun.java2d=ALL-UNNAMED",
        "--add-opens=java.base/java.lang.reflect=ALL-UNNAMED",
        // lets the DNS helper of the engine reach into java.net on Java 9+
        "--add-opens=java.base/java.net=ALL-UNNAMED"
    )

    /** @throws LaunchException when the game cannot be started with what is there; the message is meant for the user */
    fun build(input: EngineLaunchInput): EngineLaunch {
        val version = input.version
        val dirs = input.dirs
        val warnings = ArrayList<String>()

        EngineSupport.problem(version, input.device.ruleContext())?.let { throw LaunchException(it) }
        val mainClass = version.mainClass ?: throw LaunchException("Version ${version.id} has no main class")
        if (input.ramMb < MIN_RAM_MB) throw LaunchException("The memory limit is too small to start the game")
        if (input.screenWidth <= 0 || input.screenHeight <= 0) throw LaunchException("The screen size is not known")
        val neededJava = version.javaMajorVersion ?: input.plan.javaMajorVersion ?: 8
        if (input.java.major < neededJava) {
            throw LaunchException(
                "Minecraft ${version.id} needs Java $neededJava or newer, but the selected Java is ${input.java.major}"
            )
        }
        requireFile(input.components.mioLaunchWrapper, "the game engine's launch helper")
        requireFile(input.components.mioLibPatcher, "the game engine's library patcher")

        val gameFiles = input.plan.classpath.map { relative ->
            val file = try {
                SafePaths.resolve(dirs.gameRoot, relative)
            } catch (e: IllegalArgumentException) {
                throw LaunchException(e.message ?: "A game file has an unsafe path")
            }
            if (!file.isFile) {
                throw LaunchException("The game file ${SafePaths.printable(relative)} is missing. Repair or reinstall ${version.id}.")
            }
            file
        }
        if (gameFiles.isEmpty()) throw LaunchException("Version ${version.id} has no game files")
        val clientJar = gameFiles.last()

        val lwjglJars = Lwjgl.classpath(input.components.lwjglJars, input.components.lwjglVersion)
        if (lwjglJars.isEmpty()) throw LaunchException("The graphics libraries (LWJGL) of the game engine are missing")
        val classpath = (lwjglJars + input.components.mioLaunchWrapper + gameFiles).joinToString(":") { it.path }

        val linkerPath = input.runtime.libraryPath(
            is64Bit = input.device.is64Bit,
            jnaDir = dirs.jnaDir,
            runtimeModDir = dirs.runtimeModDir,
            lwjglNativesDir = input.components.lwjglNativesDir.path,
            nativeLibDir = dirs.nativeLibDir
        )

        val args = ArrayList<String>()
        args.addAll(userAndSystemArguments(input, warnings))
        args.addAll(engineArguments(input, clientJar))
        args.addAll(versionJvmArguments(input, classpath, linkerPath, warnings))

        if (input.java.major > 8) {
            val pkg = mainClass.substringBeforeLast('.', "")
            if (pkg.isNotEmpty()) {
                args.add("--add-exports")
                args.add("$pkg/$pkg=ALL-UNNAMED")
            }
        }
        args.add("mio.Wrapper")
        args.add(mainClass)
        args.addAll(gameArguments(input, warnings))
        args.addAll(ArgumentText.split(input.userGameArgs))

        val javaArgs = listOf(input.runtime.javaExecutable) + args
        return EngineLaunch(
            javaArgs = javaArgs,
            env = environment(input),
            linkerPath = linkerPath,
            dlopen = input.runtime.dlopenList() + "${dirs.nativeLibDir}/libopenal.so",
            rendererLibrary = input.renderer.library,
            workingDir = input.instanceDir,
            warnings = warnings
        )
    }

    private fun requireFile(file: File, what: String) {
        if (!file.isFile) throw LaunchException("The game engine is incomplete: $what (${file.name}) is missing")
    }

    // ---- the part that comes first: the user's arguments, the system properties and the launcher's own settings ------

    private fun userAndSystemArguments(input: EngineLaunchInput, warnings: MutableList<String>): List<String> {
        val user = ArrayList(ArgumentText.split(input.userJvmArgs))
        val protectedHits = user.filter { arg -> PROTECTED_PROPERTIES.any { arg.startsWith("-D$it") } }
        if (protectedHits.isNotEmpty()) {
            user.removeAll(protectedHits.toSet())
            warnings.add("Ignored the Java arguments ${protectedHits.joinToString(" ")}: they switch off a security protection")
        }

        val properties = systemProperties(input).filter { (name, _) ->
            // a user's own -Dname=... replaces the launcher's default for that property
            user.none { it == "-D$name" || it.startsWith("-D$name=") }
        }.map { (name, value) -> "-D$name=$value" }

        val args = ArrayList<String>(user.size + properties.size + 12)
        args.addAll(user)
        args.addAll(properties)
        args.removeAll { arg -> PURGED_PREFIXES.any { arg.startsWith(it) } }

        val ram = input.ramMb
        args.add("-Xms${ram}M")
        args.add("-Xmx${ram}M")
        args.add("-Dorg.lwjgl.openal.libname=${input.dirs.nativeLibDir}/libopenal.so")
        args.add("-Dorg.lwjgl.freetype.libname=${File(input.components.lwjglNativesDir, "libfreetype.so").path}")
        // the engine's spirv-cross is built as a shared library
        args.add("-Dorg.lwjgl.spvc.libname=spirv-cross-c-shared")
        // there is no jemalloc in the engine's LWJGL; this avoids error messages in the log
        args.add("-Dorg.lwjgl.system.allocator=system")
        // some phones report the wrong number of cores
        args.add("-XX:ActiveProcessorCount=${maxOf(1, input.device.processors)}")
        args.add("-Dorg.lwjgl.opengl.libname=${input.renderer.library}")
        return args
    }

    private fun systemProperties(input: EngineLaunchInput): Map<String, String> {
        val dirs = input.dirs
        val device = input.device
        val map = LinkedHashMap<String, String>()
        map["java.home"] = input.runtime.javaHome.path
        map["java.io.tmpdir"] = dirs.cacheDir.path
        map["jna.boot.library.path"] = dirs.jnaDir?.path ?: dirs.nativeLibDir
        map["user.home"] = dirs.gameRoot.path
        map["user.language"] = device.language.ifEmpty { "en" }
        if (device.country.isNotEmpty()) map["user.country"] = device.country
        map["user.timezone"] = device.timezone
        map["os.name"] = "Linux"
        map["os.version"] = "Android-${device.androidRelease}"
        map["pojav.path.minecraft"] = dirs.gameRoot.path
        map["pojav.path.private.account"] = dirs.databasesDir.path
        map["org.lwjgl.vulkan.libname"] = "libvulkan.so"
        map["org.lwjgl.librarypath"] = input.components.lwjglNativesDir.path
        map["glfwstub.windowWidth"] = input.screenWidth.toString()
        map["glfwstub.windowHeight"] = input.screenHeight.toString()
        map["glfwstub.initEgl"] = "false"
        map["ext.net.resolvPath"] = dirs.resolvConf.path
        // protections against remote code execution through log4j / JNDI (see PROTECTED_PROPERTIES)
        map["log4j2.formatMsgNoLookups"] = "true"
        map["java.rmi.server.useCodebaseOnly"] = "true"
        map["com.sun.jndi.rmi.object.trustURLCodebase"] = "false"
        map["com.sun.jndi.cosnaming.object.trustURLCodebase"] = "false"
        // Android has no posix_spawn helper for the game's Java
        map["jdk.lang.Process.launchMechanism"] = "FORK"
        map["file.encoding"] = "UTF-8"
        map["sun.stdout.encoding"] = "UTF-8"
        map["sun.stderr.encoding"] = "UTF-8"
        map["cpu.name"] = device.socName
        return map
    }

    // ---- AWT layer, patcher agent, log configuration ----------------------------------------------------------------

    private fun engineArguments(input: EngineLaunchInput, clientJar: File): List<String> {
        val args = ArrayList<String>(cacioArguments(input))
        // must be registered after the cacio agent and before -cp
        args.add("-javaagent:${input.components.mioLibPatcher.path}")
        input.log4jConfig?.let { args.add("-Dlog4j.configurationFile=${it.path}") }
        args.add("-Dminecraft.client.jar=${clientJar.path}")
        args.add("-Dminecraft.launcher.brand=${input.launcherName}")
        args.add("-Dminecraft.launcher.version=${input.launcherVersion}")
        return args
    }

    /** Caciocavallo gives the game a (virtual) AWT/Swing; some games and mods show Swing windows. */
    private fun cacioArguments(input: EngineLaunchInput): List<String> {
        val isJava8 = input.java.major == 8
        val jars = input.components.cacioJars.filter { it.name.endsWith(".jar") }.sortedBy { it.name }
        if (jars.isEmpty()) throw LaunchException("The game engine is incomplete: the AWT support files (Caciocavallo) are missing")

        val args = ArrayList<String>()
        args.add("-Djava.awt.headless=false")
        args.add("-Dcacio.managed.screensize=${input.screenWidth}x${input.screenHeight}")
        args.add("-Dcacio.font.fontmanager=sun.awt.X11FontManager")
        args.add("-Dcacio.font.fontscaler=sun.font.FreetypeFontScaler")
        args.add("-Dswing.defaultlaf=javax.swing.plaf.nimbus.NimbusLookAndFeel")
        if (isJava8) {
            args.add("-Dawt.toolkit=net.java.openjdk.cacio.ctc.CTCToolkit")
            args.add("-Djava.awt.graphicsenv=net.java.openjdk.cacio.ctc.CTCGraphicsEnvironment")
        } else {
            val agent = jars.firstOrNull { it.name == "cacio-agent.jar" }
                ?: throw LaunchException("The game engine is incomplete: cacio-agent.jar is missing")
            args.add("-Dawt.toolkit=com.github.caciocavallosilano.cacio.ctc.CTCToolkit")
            args.add("-Djava.awt.graphicsenv=com.github.caciocavallosilano.cacio.ctc.CTCGraphicsEnvironment")
            args.add("-javaagent:${agent.path}")
            args.addAll(CACIO_17_EXPORTS)
        }
        args.add("-Xbootclasspath/${if (isJava8) "p" else "a"}" + jars.joinToString("") { ":${it.path}" })
        return args
    }

    // ---- the arguments Mojang's version file lists for the Java VM --------------------------------------------------

    private fun versionJvmArguments(
        input: EngineLaunchInput,
        classpath: String,
        linkerPath: String,
        warnings: MutableList<String>
    ): List<String> {
        val version = input.version
        val rules = input.device.ruleContext()
        val values = mapOf(
            "classpath_separator" to ":",
            "library_directory" to File(input.dirs.gameRoot, "libraries").path,
            "version_name" to version.id,
            "natives_directory" to linkerPath,
            "launcher_name" to input.launcherName,
            "launcher_version" to input.launcherVersion,
            "version_type" to (version.type ?: "release"),
            "classpath" to classpath
        )
        val cache = input.dirs.cacheDir.path

        var usesClasspath = false
        val result = ArrayList<String>()
        for (spec in version.jvmArguments) {
            if (!Rules.allows(spec.rules, rules)) continue
            for (raw in spec.values) {
                var argument = raw
                when {
                    // since Minecraft 26.2 this points at a sub-folder; the engine has one flat search path
                    argument.startsWith("-Djava.library.path=") -> argument = "-Djava.library.path=\${natives_directory}"
                    argument.startsWith("-DignoreList=") -> argument = "$argument,${version.id}.jar"
                    // these folders must be writable, the (read-only) library folder is not
                    argument.contains("-Dio.netty.native.workdir") ||
                        argument.contains("-Djna.tmpdir") ||
                        argument.contains("-Dorg.lwjgl.system.SharedLibraryExtractPath") ->
                        argument = argument.replace("\${natives_directory}", cache)
                }
                if (argument.contains("\${classpath}")) usesClasspath = true
                val expanded = ArgumentText.expand(argument, values)
                ArgumentText.unresolved(expanded).forEach {
                    warnings.add("The version file uses $it, which the launcher does not know; it was passed on unchanged")
                }
                result.add(expanded)
            }
        }
        // versions before 1.13 list no Java arguments at all, and some loaders forget the class path
        if (!usesClasspath) {
            result.add("-cp")
            result.add(classpath)
        }
        return result
    }

    // ---- the arguments for the game itself --------------------------------------------------------------------------

    private fun gameArguments(input: EngineLaunchInput, warnings: MutableList<String>): List<String> {
        val version = input.version
        val assets = File(input.dirs.gameRoot, "assets").path
        val values = mapOf(
            "auth_session" to "0",
            "auth_access_token" to "0",
            "auth_player_name" to input.profile.name,
            "auth_uuid" to input.profile.uuidText,
            // an empty value means "not available" to the game (offline players have neither)
            "auth_xuid" to "",
            "clientid" to "",
            "assets_root" to assets,
            "game_assets" to assets,
            "assets_index_name" to (input.plan.assetIndexId ?: version.assetsName ?: "legacy"),
            "game_directory" to input.instanceDir.path,
            "user_properties" to "{}",
            "user_type" to "msa",
            "version_name" to version.id,
            "version_type" to (version.type ?: "release"),
            "launcher_name" to input.launcherName,
            "launcher_version" to input.launcherVersion
        )
        val rules = input.device.ruleContext()
        val raw: List<String> = if (version.gameArguments.isNotEmpty()) {
            version.gameArguments.filter { Rules.allows(it.rules, rules) }.flatMap { it.values }
        } else {
            (version.legacyGameArguments ?: "").split(' ').filter { it.isNotEmpty() }
        }
        return raw.map { argument ->
            val expanded = ArgumentText.expand(argument, values)
            ArgumentText.unresolved(expanded).forEach {
                warnings.add("The version file uses $it, which the launcher does not know; it was passed on unchanged")
            }
            expanded
        }
    }

    // ---- environment ------------------------------------------------------------------------------------------------

    private fun environment(input: EngineLaunchInput): Map<String, String> {
        val dirs = input.dirs
        val natives = input.components.lwjglNativesDir.path
        val libs = if (input.device.is64Bit) "lib64" else "lib"
        val env = LinkedHashMap<String, String>()
        env["POJAV_NATIVEDIR"] = dirs.nativeLibDir
        env["JAVA_HOME"] = input.runtime.javaHome.path
        env["HOME"] = dirs.externalFilesDir.path
        env["TMPDIR"] = dirs.cacheDir.path
        env["LD_LIBRARY_PATH"] = listOfNotNull(
            natives, "/system/$libs", "/vendor/$libs", "/vendor/$libs/hw", "/system_ext/$libs",
            dirs.runtimeModDir?.path, dirs.nativeLibDir
        ).joinToString(":")
        env["PATH"] = listOfNotNull("${input.runtime.home.path}/bin", input.systemPath).joinToString(":")
        env["AWTSTUB_WIDTH"] = input.screenWidth.toString()
        env["AWTSTUB_HEIGHT"] = input.screenHeight.toString()
        env["MOD_ANDROID_RUNTIME"] = dirs.runtimeModDir?.path ?: ""
        env["DALVIK_JAVAVM"] = input.javaVmPointer
        env["DALVIK_APPLICATION"] = input.applicationRef
        env["ALSOFT_DRIVERS"] = "opensl"

        val renderer = input.renderer
        env["SDL_OPENGL_LIBRARY"] = renderer.id
        env.putAll(renderer.env)
        renderer.egl?.let { egl ->
            env["POJAVEXEC_EGL"] = egl
            env["SDL_EGL_LIBRARY"] = "${dirs.nativeLibDir}/$egl"
        }
        env["POJAV_RENDERER"] = renderer.id
        // read by helper libraries of the engine that were built for the launcher this engine comes from
        env["ZALITH_VERSION_CODE"] = input.launcherVersionCode.toString()
        env.putAll(input.extraEnv)
        return env
    }
}
