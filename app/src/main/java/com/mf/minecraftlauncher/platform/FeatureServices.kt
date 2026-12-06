package com.mf.minecraftlauncher.platform

import android.content.Context
import com.mf.minecraftlauncher.core.AgeText
import com.mf.minecraftlauncher.core.CatalogParser
import com.mf.minecraftlauncher.core.CatalogRepository
import com.mf.minecraftlauncher.core.FeatureInstaller
import com.mf.minecraftlauncher.core.FeatureJob
import com.mf.minecraftlauncher.core.FeatureJobState
import com.mf.minecraftlauncher.core.FeatureStoreController
import com.mf.minecraftlauncher.core.FeaturesMenu
import com.mf.minecraftlauncher.core.FileDownloader
import com.mf.minecraftlauncher.core.InstalledFeatures
import com.mf.minecraftlauncher.core.ServerPinger
import com.mf.minecraftlauncher.core.StoreIcons
import com.mf.minecraftlauncher.core.StoreUrlPolicy
import com.mf.minecraftlauncher.core.TcpServerPinger
import com.mf.minecraftlauncher.features.FeatureRegistry
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory

/**
 * Everything the feature system needs, built once per process: the list of installed features, the store, the one install
 * job (it outlives the screens, so leaving the store does not lose a download) and the threads they work on.
 */
class FeatureServices private constructor(appContext: Context) {
    companion object {
        /** Where the store is published: `catalog.json`, `packages/` and `icons/` below this address. */
        const val STORE_BASE_URL = "https://raw.githubusercontent.com/hsudais201-ops/mycraftlauncher-/main/store/"

        @Volatile
        private var instance: FeatureServices? = null

        fun get(context: Context): FeatureServices =
            instance ?: synchronized(this) {
                instance ?: FeatureServices(context.applicationContext ?: context).also { instance = it }
            }

        private fun daemons(name: String) = ThreadFactory { runnable -> Thread(runnable, name).apply { isDaemon = true } }
    }

    val services: Services = Services(appContext)
    private val context: Context = services.context

    val root: File = File(context.filesDir, "features")
    val installed: InstalledFeatures = InstalledFeatures(root)

    /** Reads files, loads icons and the catalog, and checks servers. Small on purpose: this is for phones with 1 GB of memory. */
    val io: ExecutorService = Executors.newFixedThreadPool(3, daemons("feature-io"))

    /** Server checks get their own threads so that a slow server cannot hold up the icons. */
    val network: ExecutorService = Executors.newFixedThreadPool(4, daemons("feature-net"))

    private val downloader = FileDownloader(
        StoreUrlPolicy(STORE_BASE_URL),
        userAgent = "MyCraftLauncher/${services.launcherInfo.version}",
        unknownSizeLimit = CatalogParser.MAX_BYTES.toLong()
    )

    private val catalog = CatalogRepository(
        cacheFile = File(root, "catalog-cache.json"),
        stagingDir = File(context.cacheDir, "features/catalog"),
        downloader = downloader,
        baseUrl = STORE_BASE_URL
    )

    private val installer = FeatureInstaller(
        store = installed,
        root = root,
        workDir = File(context.cacheDir, "features/packages"),
        downloader = downloader,
        baseUrl = STORE_BASE_URL,
        isScreenSupported = FeatureRegistry::supports
    )

    val icons: StoreIcons = StoreIcons(downloader, File(context.cacheDir, "features/icons"), STORE_BASE_URL)

    val job: FeatureJob = FeatureJob(
        run = { entry, onProgress, isCancelled -> installer.install(entry, onProgress, isCancelled) },
        executor = Executors.newSingleThreadExecutor(daemons("feature-install"))
    )

    val pinger: ServerPinger = TcpServerPinger()

    /** The list behind the "Features" button. */
    fun menu(): FeaturesMenu = FeaturesMenu(installed) { (job.state as? FeatureJobState.Running)?.id }

    /** The logic of one opening of the store screen. */
    fun storeController(): FeatureStoreController = FeatureStoreController(
        loadCatalog = { isCancelled -> catalog.load(isCancelled) },
        installed = installed,
        job = job,
        executor = io,
        describeAge = { savedAtMs -> AgeText.describe(savedAtMs, System.currentTimeMillis()) }
    )
}
