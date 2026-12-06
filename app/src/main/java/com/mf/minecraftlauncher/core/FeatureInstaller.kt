package com.mf.minecraftlauncher.core

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.Executor
import java.util.zip.ZipInputStream

enum class FeaturePhase { DOWNLOADING, INSTALLING }

/** How far an install is. [fraction] is null when the total is not known. */
data class FeatureProgress(val phase: FeaturePhase, val bytesDone: Long, val bytesTotal: Long) {
    val fraction: Float?
        get() = if (bytesTotal > 0) (bytesDone.toFloat() / bytesTotal).coerceIn(0f, 1f) else null
}

/**
 * Installs one feature from the store: downloads its package (address, size and SHA-256 come from the catalog and are
 * checked), unpacks it into a folder beside the others with path checks, compares the manifest inside with the
 * catalog, and only then moves it into place and records it. Nothing half-done is left behind.
 *
 * The screen a feature opens is code that is part of the launcher; a package carries the feature's description, icon and
 * files, and is refused when [isScreenSupported] does not know its entry screen.
 *
 * @param root the folder with all features (the same one [store] works in)
 * @param workDir where downloaded packages wait; may be a cache folder
 */
class FeatureInstaller(
    private val store: InstalledFeatures,
    private val root: File,
    private val workDir: File,
    private val downloader: FileDownloader,
    private val baseUrl: String,
    private val isScreenSupported: (String) -> Boolean,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    @Throws(FeatureException::class, DownloadCancelledException::class)
    fun install(
        entry: CatalogEntry,
        onProgress: (FeatureProgress) -> Unit = {},
        isCancelled: () -> Boolean = { false }
    ): Feature {
        if (!isScreenSupported(entry.entryScreen)) {
            throw FeatureException("${entry.name} needs a newer version of this launcher")
        }
        store.prepare()
        workDir.mkdirs()
        val zipName = "${entry.id}-${entry.version}.zip"
        val zip = File(workDir, zipName)
        val item = DownloadItem(
            ItemKind.FEATURE, baseUrl + entry.packagePath, zipName, null, entry.packageSize, entry.name,
            sha256 = entry.packageSha256
        )
        var done = 0L
        try {
            downloader.fetch(item, workDir, { n ->
                done += n
                onProgress(FeatureProgress(FeaturePhase.DOWNLOADING, done, entry.packageSize))
            }, isCancelled)
        } catch (e: DownloadCancelledException) {
            throw e
        } catch (e: IOException) {
            throw FeatureException("Could not download ${entry.name}: ${e.message}", e)
        }

        onProgress(FeatureProgress(FeaturePhase.INSTALLING, entry.packageSize, entry.packageSize))
        val fresh = File(root, "${entry.id}.new")
        try {
            FileTrees.delete(fresh)
            unpack(zip, fresh, isCancelled)
            val feature = readManifest(fresh, entry)
            val icon = File(fresh, feature.icon)
            if (!icon.isFile || icon.length() > FeatureRules.MAX_ICON_BYTES) {
                throw FeatureException("The package of ${entry.name} has no usable icon")
            }
            store.install(fresh, feature, clock())
            return feature
        } catch (e: TaskCancelledException) {
            throw DownloadCancelledException()
        } catch (e: FeatureException) {
            throw e
        } catch (e: IOException) {
            throw FeatureException("Could not install ${entry.name}: ${e.message}", e)
        } finally {
            try {
                FileTrees.delete(fresh)
            } catch (e: IOException) {
                // removed at the next start
            }
            zip.delete()
        }
    }

    private fun readManifest(dir: File, entry: CatalogEntry): Feature {
        val file = File(dir, Feature.MANIFEST)
        if (!file.isFile) throw FeatureException("The package of ${entry.name} has no manifest")
        if (file.length() > 64 * 1024) throw FeatureException("The manifest of ${entry.name} is too large")
        val feature = try {
            Feature.fromManifest(parseJsonObject(file.readText(Charsets.UTF_8)))
        } catch (e: MetadataException) {
            throw FeatureException("The manifest of ${entry.name} is damaged: ${e.message}", e)
        }
        val same = feature.id == entry.id && feature.version == entry.version && feature.entryScreen == entry.entryScreen &&
            feature.name == entry.name && feature.description == entry.description
        if (!same) throw FeatureException("The package of ${entry.name} does not match the store's list and was refused")
        return feature
    }

    private fun unpack(zip: File, dest: File, isCancelled: () -> Boolean) {
        if (!dest.mkdirs()) throw IOException("Could not create a folder for the feature")
        val names = HashSet<String>()
        var total = 0L
        val buffer = ByteArray(32 * 1024)
        ZipInputStream(FileInputStream(zip)).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                if (isCancelled()) throw TaskCancelledException()
                if (names.size >= MAX_ENTRIES) throw FeatureException("The package has too many files")
                val name = entry.name
                val bare = name.removeSuffix("/")
                if (!SafePaths.isSafeRelativePath(bare)) {
                    throw FeatureException("The package holds an unsafe file name: ${SafePaths.printable(name)}")
                }
                if (bare == Feature.DATA_DIR || bare.startsWith(Feature.DATA_DIR + "/")) {
                    throw FeatureException("The package may not contain a data folder")
                }
                if (!names.add(bare)) throw FeatureException("The package names ${SafePaths.printable(bare)} twice")
                val target = ArchiveSafety.resolveEntry(dest, bare)
                if (entry.isDirectory) {
                    if (!target.isDirectory && !target.mkdirs()) throw IOException("Could not create a folder from the package")
                    continue
                }
                target.parentFile?.mkdirs()
                var size = 0L
                FileOutputStream(target).use { out ->
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        size += n
                        total += n
                        if (size > MAX_FILE_BYTES || total > FeatureRules.MAX_PACKAGE_BYTES) {
                            throw FeatureException("The package is larger than allowed")
                        }
                        out.write(buffer, 0, n)
                    }
                }
            }
        }
    }

    private companion object {
        const val MAX_ENTRIES = 64
        const val MAX_FILE_BYTES = 4L * 1024 * 1024
    }
}

/** Fetches and keeps the small icons the store shows before a feature is installed. Each icon is checked against the catalog. */
class StoreIcons(private val downloader: FileDownloader, private val dir: File, private val baseUrl: String) {
    /** The icon file for [entry], downloading it if needed, or null when it cannot be had or does not match. */
    fun get(entry: CatalogEntry, isCancelled: () -> Boolean = { false }): File? {
        return try {
            val name = "${entry.id}-${entry.iconSha256.take(16)}.png"
            val item = DownloadItem(
                ItemKind.FEATURE, baseUrl + entry.iconPath, name, null, entry.iconSize, "the icon of ${entry.name}",
                sha256 = entry.iconSha256
            )
            downloader.fetch(item, dir, isCancelled = isCancelled)
            File(dir, name)
        } catch (e: IOException) {
            null
        }
    }
}

/** Where the one install job of the store stands. */
sealed class FeatureJobState {
    object Idle : FeatureJobState() {
        override fun toString() = "Idle"
    }

    data class Running(val id: String, val progress: FeatureProgress?, val cancelling: Boolean) : FeatureJobState()
    data class Finished(val id: String) : FeatureJobState()
    data class Failed(val id: String, val message: String) : FeatureJobState()
    data class Cancelled(val id: String) : FeatureJobState()
}

/**
 * Runs one feature installation at a time on a background thread and tells the screen where it stands. It lives as long
 * as the app's process, so turning the phone does not lose a download.
 */
class FeatureJob(
    private val run: (CatalogEntry, (FeatureProgress) -> Unit, () -> Boolean) -> Feature,
    private val executor: Executor
) {
    private val lock = Any()
    private var current: FeatureJobState = FeatureJobState.Idle
    private var listener: (() -> Unit)? = null
    private var cancelRequested = false

    val state: FeatureJobState get() = synchronized(lock) { current }

    /** [newListener] is called, on the job's thread, after every change of the state. */
    fun setListener(newListener: (() -> Unit)?) {
        synchronized(lock) { listener = newListener }
    }

    /** False when another job is running (it is not touched). */
    fun start(entry: CatalogEntry): Boolean {
        synchronized(lock) {
            if (current is FeatureJobState.Running) return false
            cancelRequested = false
            current = FeatureJobState.Running(entry.id, null, false)
        }
        notifyListener()
        executor.execute { execute(entry) }
        return true
    }

    fun cancel() {
        synchronized(lock) {
            val running = current as? FeatureJobState.Running ?: return
            cancelRequested = true
            current = running.copy(cancelling = true)
        }
        notifyListener()
    }

    /** Clears a finished, failed or cancelled job. A running job is left alone. */
    fun acknowledge() {
        synchronized(lock) {
            if (current is FeatureJobState.Running) return
            current = FeatureJobState.Idle
        }
        notifyListener()
    }

    private fun execute(entry: CatalogEntry) {
        val result: FeatureJobState = try {
            run(entry, { progress ->
                var changed = false
                synchronized(lock) {
                    val running = current as? FeatureJobState.Running
                    if (running != null) {
                        current = running.copy(progress = progress)
                        changed = true
                    }
                }
                if (changed) notifyListener()
            }, { synchronized(lock) { cancelRequested } })
            FeatureJobState.Finished(entry.id)
        } catch (e: DownloadCancelledException) {
            FeatureJobState.Cancelled(entry.id)
        } catch (e: FeatureException) {
            FeatureJobState.Failed(entry.id, e.message ?: "The installation failed")
        } catch (e: OutOfMemoryError) {
            FeatureJobState.Failed(entry.id, "The phone ran out of memory while installing ${entry.name}")
        } catch (e: Exception) {
            FeatureJobState.Failed(entry.id, "Unexpected problem while installing ${entry.name}: ${e.javaClass.simpleName}: ${e.message}")
        }
        synchronized(lock) { current = result }
        notifyListener()
    }

    private fun notifyListener() {
        val target = synchronized(lock) { listener }
        target?.invoke()
    }
}
