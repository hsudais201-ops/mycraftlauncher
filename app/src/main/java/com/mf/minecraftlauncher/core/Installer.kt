package com.mf.minecraftlauncher.core

import com.google.gson.JsonObject
import java.io.File

/** One line of Mojang's version list. [sha1] is the checksum of the version's own JSON file. */
data class ManifestEntry(val id: String, val type: String, val url: String, val sha1: String?)

object VersionManifestParser {
    private val TYPES = setOf("release", "snapshot", "old_beta", "old_alpha")

    /** Entries with an unusual id, type or an address outside [policy] are skipped, not trusted. */
    fun parse(json: JsonObject, policy: UrlPolicy = MojangHosts.POLICY): List<ManifestEntry> {
        val versions = json.array("versions") ?: throw MetadataException("The version list has no versions")
        val result = ArrayList<ManifestEntry>(versions.size())
        for (element in versions) {
            if (!element.isJsonObject) continue
            val entry = element.asJsonObject
            val id = entry.string("id") ?: continue
            val type = entry.string("type") ?: continue
            val url = entry.string("url") ?: continue
            if (!VersionIds.isValid(id) || type !in TYPES) continue
            val parsed = parseUrlOrNull(url) ?: continue
            if (!policy.isAllowed(parsed)) continue
            val sha1 = entry.string("sha1")?.lowercase()?.takeIf { InstallPlanner.SHA1.matches(it) }
            result.add(ManifestEntry(id, type, url, sha1))
        }
        return result
    }
}

/** What an installation produced: the merged metadata and the plan the game is started from. */
data class InstallResult(val version: VersionMetadata, val plan: InstallPlan, val downloaded: Int, val alreadyPresent: Int)

class InstallException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Progress of an installation: [phase] is a short text for the user, the numbers cover the current phase. */
data class InstallProgress(val phase: String, val bytesDone: Long, val bytesTotal: Long, val filesDone: Int, val filesTotal: Int)

/**
 * Installs one Minecraft version into [root] (the game folder): version JSON, libraries, game jar, logging
 * configuration, asset index and all asset files. Every file is checked against the checksum the metadata names.
 */
class Installer(
    private val root: File,
    private val downloader: FileDownloader,
    private val planner: InstallPlanner,
    private val manifestUrl: String = MANIFEST_URL,
    private val threads: Int = 6,
    /** Extra checks on the finished plan, for example "all files of the engine's LWJGL are replaced". */
    private val adjustPlan: (VersionMetadata, InstallPlan) -> InstallPlan = { _, plan -> plan }
) {
    companion object {
        const val MANIFEST_URL = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
        private const val MANIFEST_CACHE = "versions/version_manifest_v2.json"
    }

    /** Downloads and reads the list of versions Mojang offers. */
    fun listVersions(isCancelled: () -> Boolean = { false }): List<ManifestEntry> {
        val item = DownloadItem(ItemKind.VERSION_JSON, manifestUrl, MANIFEST_CACHE, null, 0, "version list")
        try {
            downloader.fetch(item, root, isCancelled = isCancelled)
        } catch (e: DownloadException) {
            throw InstallException("Could not load the version list: ${e.message}", e)
        }
        val text = SafePaths.resolve(root, MANIFEST_CACHE).readText()
        return VersionManifestParser.parse(parseJsonObject(text), planner.urlPolicy)
    }

    fun install(
        entry: ManifestEntry,
        onProgress: (InstallProgress) -> Unit = {},
        isCancelled: () -> Boolean = { false }
    ): InstallResult {
        val sha1 = entry.sha1 ?: throw InstallException("The version list gives no checksum for ${entry.id}, so it cannot be verified")
        val jsonPath = GameLayout.versionJson(entry.id)
        onProgress(InstallProgress("Downloading version information", 0, 0, 0, 1))
        val fetchedJson = fetchOne(DownloadItem(ItemKind.VERSION_JSON, entry.url, jsonPath, sha1, 0, "version ${entry.id}"), isCancelled)
        onProgress(InstallProgress("Downloading version information", 0, 0, 1, 1))

        val version = loadMerged(entry.id)
        if (version.id != entry.id) throw InstallException("The version file names itself ${SafePaths.printable(version.id)}, not ${entry.id}")
        val plan = adjustPlan(version, try {
            planner.plan(version)
        } catch (e: PlanException) {
            throw InstallException(e.message ?: "The version cannot be installed", e)
        })

        val first = runBatch("Downloading game files", plan.items, onProgress, isCancelled)
        val indexId = plan.assetIndexId
        var assets = BatchResult(0, 0, emptyList(), false)
        if (indexId != null) {
            val indexText = SafePaths.resolve(root, GameLayout.assetIndex(indexId)).readText()
            val index = try {
                AssetIndexParser.parse(parseJsonObject(indexText))
            } catch (e: MetadataException) {
                throw InstallException(e.message ?: "The asset index is broken", e)
            }
            val assetItems = try {
                planner.planAssets(index)
            } catch (e: PlanException) {
                throw InstallException(e.message ?: "The assets cannot be installed", e)
            }
            assets = runBatch("Downloading sounds and textures", assetItems, onProgress, isCancelled)
        }
        val jsonDownloaded = if (fetchedJson) 1 else 0
        return InstallResult(
            version, plan,
            jsonDownloaded + first.downloaded + assets.downloaded,
            (1 - jsonDownloaded) + first.alreadyPresent + assets.alreadyPresent
        )
    }

    /** True when the version's JSON and all files of its plan are present and intact. Slow for big versions; reads every file. */
    fun isInstalled(versionId: String): Boolean = allFilesPresent(versionId) { fileMatches(it) }

    /**
     * Like [isInstalled] but only looks at whether each file exists and has the size the metadata names, so it takes a
     * moment even for a version with thousands of sound files. It cannot see a file whose bytes were changed without
     * changing its length; [install] (which checks every checksum) repairs those.
     */
    fun isComplete(versionId: String): Boolean = allFilesPresent(versionId) { filePresent(it) }

    private fun allFilesPresent(versionId: String, check: (DownloadItem) -> Boolean): Boolean = try {
        val version = loadMerged(versionId)
        val plan = planner.plan(version)
        if (!plan.items.all(check)) false else {
            val indexId = plan.assetIndexId
            if (indexId == null) true else {
                val index = AssetIndexParser.parse(parseJsonObject(SafePaths.resolve(root, GameLayout.assetIndex(indexId)).readText()))
                planner.planAssets(index).all(check)
            }
        }
    } catch (e: Exception) {
        false
    }

    /** Reads an installed version and everything it inherits from. */
    fun loadMerged(versionId: String): VersionMetadata {
        fun read(id: String): VersionMetadata {
            val file = SafePaths.resolve(root, GameLayout.versionJson(id))
            if (!file.isFile) throw InstallException("Version $id is not installed")
            return try {
                VersionParser.parse(parseJsonObject(file.readText()))
            } catch (e: MetadataException) {
                throw InstallException("Version $id is damaged: ${e.message}", e)
            }
        }
        return try {
            resolveInheritance(read(versionId)) { parentId -> read(parentId) }
        } catch (e: MetadataException) {
            throw InstallException(e.message ?: "The version cannot be read", e)
        }
    }

    private fun filePresent(item: DownloadItem): Boolean {
        val file = SafePaths.resolve(root, item.relativePath)
        return file.isFile && (item.size <= 0 || file.length() == item.size)
    }

    private fun fileMatches(item: DownloadItem): Boolean {
        val file = SafePaths.resolve(root, item.relativePath)
        if (!file.isFile) return false
        if (item.size > 0 && file.length() != item.size) return false
        return item.sha1 == null || sha1Hex(file).equals(item.sha1, ignoreCase = true)
    }

    private fun fetchOne(item: DownloadItem, isCancelled: () -> Boolean): Boolean {
        try {
            return downloader.fetch(item, root, isCancelled = isCancelled)
        } catch (e: DownloadCancelledException) {
            throw e
        } catch (e: DownloadException) {
            throw InstallException("Could not download ${item.label}: ${e.message}", e)
        } catch (e: java.io.IOException) {
            throw InstallException("Could not download ${item.label}: ${e.message}", e)
        }
    }

    private fun runBatch(
        phase: String,
        items: List<DownloadItem>,
        onProgress: (InstallProgress) -> Unit,
        isCancelled: () -> Boolean
    ): BatchResult {
        onProgress(InstallProgress(phase, 0, items.sumOf { it.size.coerceAtLeast(0) }, 0, items.size))
        val result = BatchDownloader(downloader, threads).run(items, root, { p ->
            onProgress(InstallProgress(phase, p.bytesDone, p.bytesTotal, p.filesDone, p.filesTotal))
        }, isCancelled)
        if (result.cancelled) throw DownloadCancelledException()
        if (result.failures.isNotEmpty()) {
            val first = result.failures.first()
            throw InstallException(
                "${result.failures.size} file(s) could not be installed; first problem: ${first.item.label}: ${first.message}"
            )
        }
        return result
    }
}
