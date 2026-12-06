package com.mf.minecraftlauncher.core

import java.io.File
import java.io.IOException

/** What the app knows about itself. */
data class LauncherInfo(val name: String, val version: String, val versionCode: Int)

/** Facts about the moment of the start that only the Android side can tell. */
data class StartSurroundings(
    val screenWidth: Int,
    val screenHeight: Int,
    /** The address of the app's Java VM as decimal text (`ZLBridge.getJavaVMPointer()`). */
    val javaVmPointer: String,
    /** A global reference to the application object as text (`ZLBridge.jObjectToString(application)`). */
    val applicationRef: String,
    val systemPath: String?,
    /** The phone's DNS servers as text; only the IPv4 ones are used, see [ResolvConf.servers]. */
    val systemDnsServers: List<String>
)

/** The finished input of the command builder and things worth telling the player that did not stop the start. */
data class AssembledLaunch(val input: EngineLaunchInput, val notes: List<String>)

/**
 * Gathers everything one game start needs from the state of the app: the installed version, the Java runtime (unpacked
 * on first use), the engine's files (unpacked on first use), the settings files of the game. Nothing here starts a
 * process; the result goes to [EngineCommand.build].
 *
 * @param totalRamMb the phone's total memory; the memory the game gets is limited by it ([RamPolicy])
 */
class LaunchAssembler(
    private val paths: EnginePaths,
    private val device: DeviceInfo,
    private val totalRamMb: Int,
    private val launcher: LauncherInfo,
    private val assets: AssetSource,
    private val installer: Installer,
    private val components: ComponentStore,
    private val runtimes: RuntimeInstaller,
    private val jna: JnaStore,
    private val planner: InstallPlanner = AndroidLibraries.planner(device.ruleContext())
) {
    init {
        require(totalRamMb > 0) { "The phone's memory size must be known" }
    }

    /** @throws LaunchException when the game cannot be started; the message is meant for the player */
    @Throws(LaunchException::class, TaskCancelledException::class)
    fun assemble(
        request: LaunchRequest,
        surroundings: StartSurroundings,
        onProgress: (String) -> Unit = {},
        isCancelled: () -> Boolean = { false }
    ): AssembledLaunch {
        try {
            return assembleUnchecked(request, surroundings, onProgress, isCancelled)
        } catch (e: TaskCancelledException) {
            throw e
        } catch (e: LaunchException) {
            throw e
        } catch (e: InstallException) {
            throw LaunchException("Minecraft ${request.versionId} cannot be started: ${e.message}")
        } catch (e: PlanException) {
            throw LaunchException("Minecraft ${request.versionId} cannot be started: ${e.message}")
        } catch (e: IOException) {
            throw LaunchException(e.message ?: "A file needed for the start could not be prepared")
        }
    }

    private fun assembleUnchecked(
        request: LaunchRequest,
        surroundings: StartSurroundings,
        onProgress: (String) -> Unit,
        isCancelled: () -> Boolean
    ): AssembledLaunch {
        val notes = ArrayList<String>()
        if (surroundings.screenWidth <= 0 || surroundings.screenHeight <= 0) throw LaunchException("The screen size is not known")
        val profile = try {
            OfflineProfile.create(request.playerName)
        } catch (e: IllegalArgumentException) {
            throw LaunchException(e.message ?: "The player name is not valid")
        }
        val renderer = RendererSpec.ALL.firstOrNull { it.id == request.rendererId }
            ?: throw LaunchException("The graphics layer ${SafePaths.printable(request.rendererId)} is not known")

        onProgress("Reading ${request.versionId}")
        val version = installer.loadMerged(request.versionId)
        EngineSupport.problem(version, device.ruleContext())?.let { throw LaunchException(it) }
        val plan = planner.plan(version)

        val neededJava = version.javaMajorVersion ?: plan.javaMajorVersion ?: 8
        val runtime = runtimes.ensure(chooseJava(request.javaMajor, neededJava), onProgress, isCancelled)

        val lwjglVersion = Lwjgl.detect(version)
        val lwjgl = Components.lwjgl(lwjglVersion)
        val cacio = if (runtime.release.major == 8) Components.CACIOCAVALLO else Components.CACIOCAVALLO_17
        for (component in listOf(Components.LAUNCHER, cacio, lwjgl)) {
            onProgress("Preparing ${component.label}")
            components.ensure(component, isCancelled)
        }
        val launcherDir = components.dir(Components.LAUNCHER)
        val lwjglDir = components.dir(lwjgl)
        val abi = if (device.is64Bit) "arm64-v8a" else "armeabi-v7a"
        val natives = File(lwjglDir, "natives/$abi")
        if (!natives.isDirectory) throw LaunchException("The graphics libraries of the game engine are missing for this phone ($abi)")
        val engine = EngineComponents(
            lwjglVersion = lwjglVersion,
            lwjglJars = jarsIn(lwjglDir),
            lwjglNativesDir = natives,
            cacioJars = jarsIn(components.dir(cacio)),
            mioLibPatcher = File(launcherDir, "MioLibPatcher.jar"),
            mioLaunchWrapper = File(launcherDir, "MioLaunchWrapper.jar")
        )

        val jnaDir = jnaFolderFor(version, notes, isCancelled)

        val log4jAsset = Log4jChoice.assetFor(version)
        val log4jConfig = paths.log4jConfig(log4jAsset)
        copyAsset(log4jAsset, log4jConfig)

        val ram = RamPolicy.clamp(request.ramMb, totalRamMb)
        if (ram < request.ramMb) notes.add("The memory for the game was lowered from ${request.ramMb} MB to $ram MB, the most this phone can give")

        val instanceDir = paths.instanceDir(version.id)
        if (!instanceDir.isDirectory && !instanceDir.mkdirs()) throw LaunchException("Could not create the game folder")
        val optionsFile = File(instanceDir, "options.txt")
        val options = OptionsFile.load(optionsFile)
        AndroidOptions.apply(options, surroundings.screenWidth, surroundings.screenHeight, legacyKeys = version.gameArguments.isEmpty())
        options.save(optionsFile)
        ResolvConf.write(paths.resolvConf, ResolvConf.servers(surroundings.systemDnsServers, device.country))

        val input = EngineLaunchInput(
            version = version,
            plan = plan,
            profile = profile,
            instanceDir = instanceDir,
            dirs = paths.engineDirs(jnaDir),
            device = device,
            runtime = runtime.layout,
            java = runtime.release,
            components = engine,
            renderer = renderer,
            ramMb = ram,
            screenWidth = surroundings.screenWidth,
            screenHeight = surroundings.screenHeight,
            launcherName = launcher.name,
            launcherVersion = launcher.version,
            launcherVersionCode = launcher.versionCode,
            log4jConfig = log4jConfig,
            javaVmPointer = surroundings.javaVmPointer,
            applicationRef = surroundings.applicationRef,
            systemPath = surroundings.systemPath,
            userJvmArgs = request.userJvmArgs,
            userGameArgs = request.userGameArgs
        )
        return AssembledLaunch(input, notes)
    }

    /** The Java the game gets: the one the player fixed (if it is good enough) or the smallest bundled one that is. */
    private fun chooseJava(wanted: Int?, needed: Int): Int {
        val bundled = runtimes.bundledMajors()
        if (bundled.isEmpty()) throw LaunchException("This build of the launcher contains no Java for this phone")
        if (wanted != null) {
            if (wanted < needed) throw LaunchException("Java $wanted is too old for this version, it needs Java $needed or newer")
            if (wanted !in bundled) throw LaunchException("This build of the launcher does not contain Java $wanted")
            return wanted
        }
        return RuntimeChoice.pick(needed, bundled)
            ?: throw LaunchException("This version needs Java $needed, but this build of the launcher only contains Java ${bundled.joinToString(", ")}")
    }

    private fun jarsIn(dir: File): List<File> =
        dir.listFiles { f -> f.isFile && f.name.endsWith(".jar") }?.sortedBy { it.name } ?: emptyList()

    /** The folder with the native JNA part that matches the game's JNA, or null (then the engine's own copy is used). */
    private fun jnaFolderFor(version: VersionMetadata, notes: MutableList<String>, isCancelled: () -> Boolean): File? {
        // the unpacked files are for 64-bit ARM phones only
        if (!device.is64Bit || !jna.isBundled()) return null
        val wanted = JnaStore.versionUsedBy(version) ?: return null
        try {
            jna.ensure(isCancelled)
        } catch (e: TaskCancelledException) {
            throw e
        } catch (e: IOException) {
            // JNA only serves a few helper features of the game, so this is a note, not a reason to stop
            notes.add("The JNA files could not be prepared (${e.message}); the engine's own one is used")
            return null
        }
        val dir = jna.dirFor(wanted)
        if (dir == null) notes.add("This build has no native part for JNA $wanted; the engine's own one is used")
        return dir
    }

    private fun copyAsset(assetPath: String, target: File) {
        val bytes = assets.open(assetPath).use { it.readBytes() }
        if (target.isFile && target.readBytes().contentEquals(bytes)) return
        target.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw IOException("Could not create ${it.name}") }
        target.writeBytes(bytes)
    }
}
