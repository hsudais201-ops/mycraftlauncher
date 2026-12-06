package com.mf.minecraftlauncher.platform

import android.system.ErrnoException
import android.system.Os
import com.mf.minecraftlauncher.core.EngineCommand
import com.mf.minecraftlauncher.core.EngineLaunch
import com.mf.minecraftlauncher.core.LaunchException
import com.mf.minecraftlauncher.core.LaunchRequest
import com.mf.minecraftlauncher.core.StartSurroundings
import com.mf.minecraftlauncher.core.TaskCancelledException
import com.movtery.zalithlauncher.bridge.LoggerBridge
import com.movtery.zalithlauncher.bridge.ZLBridge
import com.oracle.dalvik.VMLauncher
import java.io.File
import org.lwjgl.glfw.CallbackBridge

/** A game that is ready to be started: the finished command and the facts the start needs besides it. */
class PreparedGame(val request: LaunchRequest, val launch: EngineLaunch, val usesInputQueue: Boolean)

/**
 * Starts one game inside the current process. Only the game process uses this, and only once: a Java VM cannot be created
 * a second time in the same process, which is why every game gets a fresh process (see GameActivity).
 */
class GameRunner(private val services: Services) {
    /**
     * Gets everything ready: the log, the files the engine needs, the start command. Takes a while on the first start
     * because the Java runtime is unpacked. [onProgress] gets short texts for the player.
     */
    @Throws(LaunchException::class, TaskCancelledException::class)
    fun prepare(
        request: LaunchRequest,
        windowWidth: Int,
        windowHeight: Int,
        onProgress: (String) -> Unit,
        isCancelled: () -> Boolean
    ): PreparedGame {
        val paths = services.paths
        if (!paths.logsDir.isDirectory && !paths.logsDir.mkdirs()) throw LaunchException("Could not create the log folder")
        try {
            // the engine opens the log file without creating it, so it has to exist (and starts out empty)
            paths.gameLog.writeText("")
            LoggerBridge.start(paths.gameLog.path)
        } catch (e: UnsatisfiedLinkError) {
            throw LaunchException("The game engine could not be loaded: ${e.message}")
        } catch (e: java.io.IOException) {
            throw LaunchException("The game log could not be created: ${e.message}")
        }
        val launcher = services.launcherInfo
        LoggerBridge.appendTitle("${launcher.name} ${launcher.version} (unofficial modified version)")
        val device = services.device
        LoggerBridge.appendInfo(
            "Android ${device.androidRelease}, ${if (device.is64Bit) "64-bit" else "32-bit"}, ${device.processors} cores, " +
                "${services.totalRamMb} MB memory, chip ${device.socName}"
        )
        LoggerBridge.appendInfo("Version ${request.versionId}, ${request.ramMb} MB for the game, graphics ${request.rendererId}, window ${windowWidth}x$windowHeight")

        val surroundings = StartSurroundings(
            screenWidth = windowWidth,
            screenHeight = windowHeight,
            javaVmPointer = ZLBridge.getJavaVMPointer().toString(),
            applicationRef = ZLBridge.jObjectToString(services.context),
            systemPath = System.getenv("PATH"),
            systemDnsServers = DeviceProbe.dnsServers(services.context)
        )
        val assembled = services.assembler().assemble(request, surroundings, onProgress, isCancelled)
        for (note in assembled.notes) LoggerBridge.appendInfo("Note: $note")

        val launch = EngineCommand.build(assembled.input)
        for (warning in launch.warnings) LoggerBridge.appendInfo("Warning: $warning")
        LoggerBridge.appendTitle("Command")
        for (arg in launch.redactedArgs()) LoggerBridge.appendInfo(arg)
        return PreparedGame(request, launch, assembled.input.version.gameArguments.isNotEmpty())
    }

    /**
     * Starts the Java VM and does not return until the game's VM has ended. The window must already have been handed to
     * the engine (`ZLBridge.setupBridgeWindow`).
     * @return the exit code of the VM
     */
    @Throws(LaunchException::class)
    fun run(game: PreparedGame): Int {
        val launch = game.launch
        CallbackBridge.setUseInputStackQueue(game.usesInputQueue)

        ZLBridge.setLdLibraryPath(launch.linkerPath)

        LoggerBridge.appendTitle("Environment")
        for ((name, value) in launch.env) {
            try {
                Os.setenv(name, value, true)
            } catch (e: ErrnoException) {
                throw LaunchException("Could not set up the environment of the game ($name)")
            }
            LoggerBridge.appendInfo("$name=$value")
        }

        LoggerBridge.appendTitle("Loading libraries")
        for (library in launch.dlopen) {
            val loaded = ZLBridge.dlopen(library)
            LoggerBridge.appendInfo("${if (loaded) "loaded" else "NOT loaded"}: $library")
        }
        loadRenderer(launch)

        ZLBridge.setupExitMethod(services.context)
        ZLBridge.initializeGameExitHook()
        if (ZLBridge.chdir(launch.workingDir.path) != 0) {
            LoggerBridge.appendInfo("Warning: could not change to ${launch.workingDir.path}")
        }

        LoggerBridge.appendTitle("Java")
        val code = VMLauncher.launchJVM(launch.javaArgs.toTypedArray())
        LoggerBridge.append("Java exit code: $code")
        return code
    }

    private fun loadRenderer(launch: EngineLaunch) {
        val name = launch.rendererLibrary
        var loaded = ZLBridge.dlopen(name)
        if (!loaded) {
            for (dir in launch.linkerPath.split(':')) {
                if (dir.isEmpty()) continue
                val candidate = File(dir, name)
                if (candidate.isFile && ZLBridge.dlopen(candidate.path)) {
                    loaded = true
                    break
                }
            }
        }
        LoggerBridge.appendInfo("${if (loaded) "loaded" else "NOT loaded"} graphics layer: $name")
        if (!loaded) throw LaunchException("The graphics layer ($name) could not be loaded on this phone")
    }
}
