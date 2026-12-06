package com.mf.minecraftlauncher.platform

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import com.mf.minecraftlauncher.core.AndroidLibraries
import com.mf.minecraftlauncher.core.AssetSource
import com.mf.minecraftlauncher.core.ComponentStore
import com.mf.minecraftlauncher.core.DeviceInfo
import com.mf.minecraftlauncher.core.EnginePaths
import com.mf.minecraftlauncher.core.EngineSupport
import com.mf.minecraftlauncher.core.ExitReport
import com.mf.minecraftlauncher.core.FileDownloader
import com.mf.minecraftlauncher.core.InstallException
import com.mf.minecraftlauncher.core.Installer
import com.mf.minecraftlauncher.core.JnaStore
import com.mf.minecraftlauncher.core.LaunchAssembler
import com.mf.minecraftlauncher.core.LauncherInfo
import com.mf.minecraftlauncher.core.RunMarker
import com.mf.minecraftlauncher.core.RuntimeInstaller
import java.io.File
import java.io.IOException
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream

/**
 * Puts the launcher's parts together with what Android provides. One of these exists per process: the launcher screen
 * and the game screen each build their own.
 */
class Services(appContext: Context) {
    val context: Context = appContext.applicationContext ?: appContext

    val paths: EnginePaths = EnginePaths(
        filesDir = context.filesDir,
        cacheDir = context.cacheDir,
        externalFilesDir = context.getExternalFilesDir(null) ?: context.filesDir,
        databasesDir = File(context.applicationInfo.dataDir, "databases"),
        nativeLibDir = context.applicationInfo.nativeLibraryDir
    )

    val device: DeviceInfo by lazy { DeviceProbe.info() }
    val totalRamMb: Int by lazy { DeviceProbe.totalRamMb(context) }
    val assets: AssetSource = AndroidAssets(context.assets)
    val settings: Settings by lazy { Settings(context) }

    val launcherInfo: LauncherInfo by lazy {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        @Suppress("DEPRECATION")
        LauncherInfo("MyCraftLauncher", info.versionName ?: "0", info.versionCode)
    }

    val runMarker: RunMarker = RunMarker(File(paths.logsDir, "run.marker"))
    val exitReport: ExitReport = ExitReport(File(paths.logsDir, "last-exit"))

    /** The installer: downloads versions and refuses, before downloading any game file, one that the engine cannot run. */
    val installer: Installer by lazy {
        val rules = device.ruleContext()
        Installer(
            root = paths.gameRoot,
            downloader = FileDownloader(AndroidLibraries.POLICY, userAgent = "MyCraftLauncher/${launcherInfo.version}"),
            planner = AndroidLibraries.planner(rules),
            adjustPlan = { version, plan ->
                EngineSupport.problem(version, rules)?.let { throw InstallException(it) }
                plan
            }
        )
    }

    private val runtimes: RuntimeInstaller by lazy {
        RuntimeInstaller(
            assets = assets,
            root = paths.runtimesDir,
            nativeLibDir = paths.nativeLibDir,
            cpuFamily = if (device.is64Bit) "arm64" else "arm",
            openArchive = { XZCompressorInputStream(it) },
            createLink = { target, link ->
                try {
                    Os.symlink(target, link.path)
                } catch (e: ErrnoException) {
                    throw IOException("Could not create a link in the Java runtime: ${e.message}", e)
                }
            },
            unpack200 = { pack, jar -> Unpack200(paths.nativeLibDir).run(pack, jar) }
        )
    }

    /** The Java versions this build of the app carries a runtime for on this phone, smallest first. */
    fun bundledJavaMajors(): List<Int> = runtimes.bundledMajors()

    /** Prepares a game start; only the game process uses it. */
    fun assembler(): LaunchAssembler = LaunchAssembler(
        paths = paths,
        device = device,
        totalRamMb = totalRamMb,
        launcher = launcherInfo,
        assets = assets,
        installer = installer,
        components = ComponentStore(assets, paths.componentsDir),
        runtimes = runtimes,
        jna = JnaStore(assets, paths.jnaRoot)
    )
}
