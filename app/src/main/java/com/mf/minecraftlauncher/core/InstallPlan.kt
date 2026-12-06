package com.mf.minecraftlauncher.core

import com.google.gson.JsonObject

/** Folder layout inside the game folder; the same names the official launcher uses. */
object GameLayout {
    fun versionJson(id: String) = "versions/$id/$id.json"
    fun clientJar(id: String) = "versions/$id/$id.jar"
    fun library(path: String) = "libraries/$path"
    fun assetIndex(id: String) = "assets/indexes/$id.json"
    fun assetObject(hash: String) = "assets/objects/${hash.substring(0, 2)}/$hash"
    fun logConfig(fileId: String) = "assets/log_configs/$fileId"
}

enum class ItemKind { VERSION_JSON, CLIENT, LIBRARY, NATIVE, ASSET_INDEX, ASSET, LOGGING, FEATURE }

/** One file to fetch: [relativePath] is below the game folder, [sha1] and [size] are what it must have afterwards. */
data class DownloadItem(
    val kind: ItemKind,
    val url: String,
    val relativePath: String,
    val sha1: String?,
    val size: Long,
    val label: String,
    /** Optional second check for files whose publisher gives a SHA-256 (feature packages). */
    val sha256: String? = null
)

/** The metadata asks for something the launcher refuses or cannot do. The message is shown to the user. */
class PlanException(message: String) : Exception(message)

data class InstallPlan(
    val versionId: String,
    val items: List<DownloadItem>,
    /** Paths below the game folder in launch order: libraries first, the game jar last. */
    val classpath: List<String>,
    val assetIndexId: String?,
    val javaMajorVersion: Int?,
    /** Path of the log configuration file below the game folder, with the JVM argument that points to it. */
    val loggingPath: String?,
    val loggingArgument: String?
) {
    val totalBytes: Long get() = items.sumOf { it.size.coerceAtLeast(0L) }
}

data class AssetObject(val name: String, val hash: String, val size: Long)

data class AssetIndex(val objects: List<AssetObject>, val virtual: Boolean, val mapToResources: Boolean)

object AssetIndexParser {
    private const val MAX_OBJECTS = 200_000

    fun parse(json: JsonObject): AssetIndex {
        val objects = json.obj("objects") ?: throw MetadataException("The asset index has no objects")
        if (objects.size() > MAX_OBJECTS) throw MetadataException("The asset index is unreasonably large")
        val result = ArrayList<AssetObject>(objects.size())
        for ((name, value) in objects.entrySet()) {
            if (!value.isJsonObject) throw MetadataException("The asset index entry for ${SafePaths.printable(name)} is malformed")
            val entry = value.asJsonObject
            val hash = entry.string("hash")?.lowercase()
            if (hash == null || !InstallPlanner.SHA1.matches(hash)) {
                throw MetadataException("The asset index entry for ${SafePaths.printable(name)} has no valid hash")
            }
            result.add(AssetObject(name, hash, entry.long("size") ?: 0L))
        }
        return AssetIndex(result, json.bool("virtual") ?: false, json.bool("map_to_resources") ?: false)
    }
}

/**
 * Turns version metadata into the list of files that must be on the phone. Nothing is downloaded here, and nothing is
 * accepted that is not hosted where [urlPolicy] allows, has an unsafe path, or (with [requireSha1]) lacks a checksum.
 *
 * @param includeNatives also plan the old-style native libraries (before Minecraft 1.19); an engine that brings its own
 *   LWJGL does not need them
 * @param libraryFilter lets an engine leave out libraries it replaces, for example LWJGL
 */
class InstallPlanner(
    private val rules: RuleContext = RuleContext(),
    val urlPolicy: UrlPolicy = MojangHosts.POLICY,
    private val includeNatives: Boolean = false,
    private val requireSha1: Boolean = true,
    private val libraryFilter: (Library) -> Boolean = { true },
    /** Lets an engine swap a library for another file (for example a newer JNA) before it is planned. */
    private val libraryMapper: (Library) -> Library = { it },
    /** Where asset files are served from; only tests use another address. */
    private val assetHostUrl: String = ASSET_HOST_URL
) {
    companion object {
        val SHA1 = Regex("^[0-9a-f]{40}$")
        const val DEFAULT_LIBRARY_REPOSITORY = "https://libraries.minecraft.net/"
        const val ASSET_HOST_URL = "https://resources.download.minecraft.net/"
    }

    fun plan(version: VersionMetadata): InstallPlan {
        val client = version.client ?: throw PlanException("Version ${version.id} has no game download")
        val items = LinkedHashMap<String, DownloadItem>()
        val classpath = ArrayList<String>()

        fun add(item: DownloadItem) {
            items.putIfAbsent(item.relativePath, item)
        }

        for (original in version.libraries) {
            val library = libraryMapper(original)
            if (!Rules.allows(library.rules, rules) || !libraryFilter(library)) continue

            val nativeClassifier = library.natives.entries
                .firstOrNull { it.key in rules.osNames }?.value?.replace("\${arch}", "64")
            if (nativeClassifier != null && includeNatives) {
                library.classifiers[nativeClassifier]?.let { ref ->
                    val path = ref.path
                        ?: library.name?.copy(classifier = nativeClassifier)?.relativePath()
                        ?: throw PlanException("Library ${SafePaths.printable(library.rawName)} has no usable name")
                    add(makeItem(ItemKind.NATIVE, "native library ${library.rawName}", ref, GameLayout.library(path)))
                }
            }

            val artifact = library.artifact ?: legacyArtifact(library)
            if (artifact != null) {
                val path = artifact.path
                    ?: library.name?.relativePath()
                    ?: throw PlanException("Library ${SafePaths.printable(library.rawName)} has no usable name")
                val relative = GameLayout.library(path)
                add(makeItem(ItemKind.LIBRARY, "library ${library.rawName}", artifact, relative))
                if (relative !in classpath) classpath.add(relative)
            }
        }

        // a loader that only adds to another version runs the game jar of that version
        val clientPath = GameLayout.clientJar(version.jarId)
        add(makeItem(ItemKind.CLIENT, "game jar of ${version.jarId}", client, clientPath))
        classpath.add(clientPath)

        var loggingPath: String? = null
        var loggingArgument: String? = null
        version.logging?.let { logging ->
            val path = GameLayout.logConfig(logging.fileId)
            add(makeItem(ItemKind.LOGGING, "logging configuration", logging.ref, path))
            loggingPath = path
            loggingArgument = logging.argument
        }

        val assetIndex = version.assetIndex
        if (assetIndex != null) {
            add(makeItem(ItemKind.ASSET_INDEX, "asset index ${assetIndex.id}", assetIndex.ref, GameLayout.assetIndex(assetIndex.id)))
        }

        return InstallPlan(
            versionId = version.id,
            items = items.values.toList(),
            classpath = classpath,
            assetIndexId = assetIndex?.id,
            javaMajorVersion = version.javaMajorVersion,
            loggingPath = loggingPath,
            loggingArgument = loggingArgument
        )
    }

    /** The asset files listed in a downloaded asset index. Legacy "virtual" indexes (before 1.7.3) are not supported. */
    fun planAssets(index: AssetIndex): List<DownloadItem> {
        if (index.virtual || index.mapToResources) {
            throw PlanException("This version uses the legacy asset layout, which is not supported yet")
        }
        val items = LinkedHashMap<String, DownloadItem>()
        for (asset in index.objects) {
            if (asset.hash in items) continue
            val ref = FileRef(url = assetHostUrl + asset.hash.substring(0, 2) + "/" + asset.hash, sha1 = asset.hash, size = asset.size)
            items[asset.hash] = makeItem(ItemKind.ASSET, "asset ${SafePaths.printable(asset.name)}", ref, GameLayout.assetObject(asset.hash))
        }
        return items.values.toList()
    }

    /** Libraries of loaders list only a name and a repository address; the file is where Maven puts it. */
    private fun legacyArtifact(library: Library): FileRef? {
        val name = library.name ?: return null
        if (library.artifact == null && library.classifiers.isNotEmpty() && library.repositoryUrl == null) return null
        val base = (library.repositoryUrl ?: DEFAULT_LIBRARY_REPOSITORY).let { if (it.endsWith("/")) it else "$it/" }
        return FileRef(url = base + name.relativePath(), sha1 = library.repositorySha1, size = library.repositorySize)
    }

    private fun makeItem(kind: ItemKind, label: String, ref: FileRef, relativePath: String): DownloadItem {
        val url = parseUrlOrNull(ref.url)
        if (url == null || !urlPolicy.isAllowed(url)) {
            throw PlanException("The $label is not hosted on a trusted server: ${SafePaths.printable(ref.url)}")
        }
        if (!SafePaths.isSafeRelativePath(relativePath)) {
            throw PlanException("The $label has an unsafe file path: ${SafePaths.printable(relativePath)}")
        }
        val sha1 = ref.sha1?.lowercase()
        if (sha1 != null && !SHA1.matches(sha1)) throw PlanException("The $label has a malformed checksum")
        if (sha1 == null && requireSha1) throw PlanException("The $label has no checksum, so its download could not be verified")
        if (ref.size < 0) throw PlanException("The $label has a negative size")
        return DownloadItem(kind, ref.url, relativePath, sha1, ref.size, label)
    }
}
