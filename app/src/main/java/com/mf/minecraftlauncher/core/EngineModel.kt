package com.mf.minecraftlauncher.core

import java.io.File

/**
 * What the start-up command depends on, kept as plain data so that the command can be built (and tested) without an
 * Android phone. The Android code fills these in from the real device; the tests make up values.
 */

/** Facts about the phone that end up in the game's command line. */
data class DeviceInfo(
    /** `Build.VERSION.RELEASE`, for example `9`. */
    val androidRelease: String,
    val is64Bit: Boolean,
    /** Language and country of the phone, for example `en` and `US`; the country may be empty. */
    val language: String,
    val country: String,
    /** For example `Asia/Karachi`. */
    val timezone: String,
    /** Chip name (`ro.soc.model`, or `Build.HARDWARE` when the phone does not tell). */
    val socName: String,
    /** Number of CPU cores that are really usable (`availableProcessors`). */
    val processors: Int
) {
    /** The `os.arch` value Mojang's rules are matched against. */
    val osArch: String get() = if (is64Bit) "aarch64" else "arm"

    /** The rules context of this phone: the engine runs the Linux build of the game, no launcher features are on. */
    fun ruleContext(): RuleContext = RuleContext(osNames = setOf("linux"), osArch = osArch)
}

/** Folders of the app the command refers to. */
data class EngineDirs(
    /** The shared game folder with `versions/`, `libraries/` and `assets/`. */
    val gameRoot: File,
    /** `ApplicationInfo.nativeLibraryDir`: where Android put the app's `.so` files. */
    val nativeLibDir: String,
    val cacheDir: File,
    val externalFilesDir: File,
    /** Where the game may keep its account database (`<app data>/databases`). */
    val databasesDir: File,
    /** Folder for libraries that mods bring along; may not exist on every phone. */
    val runtimeModDir: File?,
    /** Folder with the JNA native library that matches the game's JNA version, when there is one. */
    val jnaDir: File?,
    /** The `resolv.conf` that tells the game's Java which DNS servers to ask. */
    val resolvConf: File
)

/** Files of the game engine (unpacked from the APK) that the command points to. */
data class EngineComponents(
    /** LWJGL version the game asks for as digits (3.3.3 → 333), see [Lwjgl.detect]; 0 when unknown. */
    val lwjglVersion: Int,
    /** All `.jar` files of the chosen LWJGL build. [Lwjgl.classpath] puts them in the order the game needs. */
    val lwjglJars: List<File>,
    /** Folder with `liblwjgl.so` and friends for this phone. */
    val lwjglNativesDir: File,
    /** The jars of the AWT layer: Caciocavallo for Java 8, Caciocavallo 17 (with `cacio-agent.jar`) for newer Java. */
    val cacioJars: List<File>,
    val mioLibPatcher: File,
    val mioLaunchWrapper: File
)

/** A graphics translation layer the engine can use (OpenGL calls of the game → what the phone offers). */
data class RendererSpec(
    /** Name the native engine and SDL know it by (`POJAV_RENDERER`). */
    val id: String,
    val displayName: String,
    /** File name of the renderer's `.so`, found in the app's native library folder. */
    val library: String,
    /** Name of an EGL library the renderer wants, if any. */
    val egl: String? = null,
    /** Environment variables the renderer needs. */
    val env: Map<String, String> = emptyMap()
) {
    companion object {
        /** GL4ES 1.1.4 on OpenGL ES 2: the renderer with the lowest requirements, so the default. */
        val GL4ES = RendererSpec(
            id = "opengles2",
            displayName = "GL4ES",
            library = "libgl4es_114.so",
            env = mapOf(
                "LIBGL_ES" to "2",
                "LIBGL_MIPMAP" to "3",
                "LIBGL_NOERROR" to "1",
                "LIBGL_NOINTOVLHACK" to "1",
                "LIBGL_NORMALIZE" to "1"
            )
        )

        /** The next-generation GL4ES ("Krypton Wrapper"): faster on newer phones, needs OpenGL ES 3. */
        val KRYPTON = RendererSpec(
            id = "opengles3",
            displayName = "Krypton Wrapper",
            library = "libng_gl4es.so",
            env = mapOf(
                "LIBGL_USE_MC_COLOR" to "1",
                "LIBGL_GL" to "31",
                "LIBGL_ES" to "3",
                "LIBGL_NORMALIZE" to "1",
                "LIBGL_NOERROR" to "1"
            )
        )

        val ALL: List<RendererSpec> = listOf(GL4ES, KRYPTON)
    }
}

/** Everything needed to build the start-up command of one game. */
data class EngineLaunchInput(
    /** The version with its parents merged ([resolveInheritance]). */
    val version: VersionMetadata,
    /** The plan of this version ([InstallPlanner.plan]); its class path says which game files go on the class path. */
    val plan: InstallPlan,
    val profile: OfflineProfile,
    /** The game folder of this instance (worlds, settings, mods); the game runs with it as working folder. */
    val instanceDir: File,
    val dirs: EngineDirs,
    val device: DeviceInfo,
    val runtime: RuntimeLayout,
    val java: JavaRelease,
    val components: EngineComponents,
    val renderer: RendererSpec,
    val ramMb: Int,
    val screenWidth: Int,
    val screenHeight: Int,
    val launcherName: String,
    val launcherVersion: String,
    val launcherVersionCode: Int,
    /** The log4j configuration file to use (the Android side writes it, see [Log4jChoice]); null for none. */
    val log4jConfig: File?,
    /** Address of the Java VM of the app process and a reference to the app context, as text (the native layer needs both). */
    val javaVmPointer: String,
    val applicationRef: String,
    /** The app's own `PATH` environment variable, if any. */
    val systemPath: String?,
    /** Text the user typed into "extra Java arguments" / "extra game arguments". */
    val userJvmArgs: String = "",
    val userGameArgs: String = "",
    /** More environment variables for the engine (for example from plug-ins); they win over the computed ones. */
    val extraEnv: Map<String, String> = emptyMap()
)

/** The finished start-up command and everything that must be set up before the Java VM is started. */
data class EngineLaunch(
    /** The arguments for the Java launcher; the first one is the `java` program. */
    val javaArgs: List<String>,
    /** Environment variables to set in the app process before the VM starts. */
    val env: Map<String, String>,
    /** The library search path to tell the native layer (`setLdLibraryPath`). */
    val linkerPath: String,
    /** Libraries to load, in order, before the VM starts (full paths). */
    val dlopen: List<String>,
    /** File name of the renderer library; the Android side loads it by name and, if that fails, from the search path. */
    val rendererLibrary: String,
    /** Folder to switch to before the game starts. */
    val workingDir: File,
    /** Things that are not wrong enough to stop the launch but that the user should see in the game log. */
    val warnings: List<String>
) {
    /** The command for the log: the value after `--accessToken` is hidden. */
    fun redactedArgs(): List<String> {
        val result = ArrayList<String>(javaArgs.size)
        var hideNext = false
        for (arg in javaArgs) {
            if (hideNext) {
                result.add("********")
                hideNext = false
            } else {
                result.add(arg)
                if (arg == "--accessToken") hideNext = true
            }
        }
        return result
    }
}
