package com.mf.minecraftlauncher.core

import com.google.gson.JsonElement
import com.google.gson.JsonObject

/** A file the metadata tells us to download. [size] is 0 when the metadata does not say. */
data class FileRef(val url: String, val sha1: String?, val size: Long, val path: String? = null)

data class Library(
    val rawName: String,
    val name: MavenName?,
    val rules: List<Rule>,
    /** Main file, from `downloads.artifact`. Null for libraries that only have natives or only a legacy `url`. */
    val artifact: FileRef?,
    /** `downloads.classifiers`: extra files, mostly native libraries of old versions. */
    val classifiers: Map<String, FileRef>,
    /** Old-style `natives`: operating system name to classifier, for example `linux` to `natives-linux`. */
    val natives: Map<String, String>,
    /** Legacy repository address of loaders' libraries that have no `downloads` block. */
    val repositoryUrl: String?,
    /** Legacy `sha1` next to a [repositoryUrl], when the loader provides one. */
    val repositorySha1: String?,
    val repositorySize: Long
)

/** One entry of `arguments.game` / `arguments.jvm`: one or more values that apply only when [rules] allow them. */
data class ArgumentSpec(val values: List<String>, val rules: List<Rule>)

data class AssetIndexRef(val id: String, val ref: FileRef, val totalSize: Long)

data class LoggingConfig(val argument: String, val fileId: String, val ref: FileRef)

/** The parts of a Mojang `version.json` (also of a loader's, which only adds to its parent) that the launcher uses. */
data class VersionMetadata(
    val id: String,
    val type: String?,
    val inheritsFrom: String?,
    val mainClass: String?,
    /** Old versions (before 1.13): one string with all game arguments. */
    val legacyGameArguments: String?,
    val gameArguments: List<ArgumentSpec>,
    val jvmArguments: List<ArgumentSpec>,
    val libraries: List<Library>,
    val assetIndex: AssetIndexRef?,
    val assetsName: String?,
    val client: FileRef?,
    val javaMajorVersion: Int?,
    val logging: LoggingConfig?,
    /**
     * Whose game jar this version runs: the folder and file name below `versions/`. That is the version's own id, except
     * for a version that only adds to another one (a loader): it runs the jar of the version it builds on, or the one
     * its `jar` entry names.
     */
    val jarId: String = id
) {
    /**
     * This version on top of its [parent], the way loaders (Fabric, Quilt, Forge) are described: the child's own
     * values win, its libraries come first, and arguments are appended after the parent's.
     */
    fun mergedOnto(parent: VersionMetadata): VersionMetadata {
        //a library of the child replaces the parent's library of the same group, artifact and classifier (any version)
        val childKeys = libraries.map { it.name?.key ?: it.rawName }.toSet()
        val mergedLibraries = libraries + parent.libraries.filter { (it.name?.key ?: it.rawName) !in childKeys }
        return copy(
            type = type ?: parent.type,
            inheritsFrom = null,
            mainClass = mainClass ?: parent.mainClass,
            legacyGameArguments = legacyGameArguments ?: parent.legacyGameArguments,
            gameArguments = parent.gameArguments + gameArguments,
            jvmArguments = parent.jvmArguments + jvmArguments,
            libraries = mergedLibraries,
            assetIndex = assetIndex ?: parent.assetIndex,
            assetsName = assetsName ?: parent.assetsName,
            client = client ?: parent.client,
            javaMajorVersion = javaMajorVersion ?: parent.javaMajorVersion,
            logging = logging ?: parent.logging,
            // a version with a game download of its own, or one that names its jar, keeps it; otherwise the parent's jar is used
            jarId = if (client != null || jarId != id) jarId else parent.jarId
        )
    }
}

object VersionParser {
    /** @throws MetadataException when something the launcher cannot work without is missing or malformed */
    fun parse(json: JsonObject): VersionMetadata {
        val id = json.string("id") ?: throw MetadataException("The version data has no id")
        if (!VersionIds.isValid(id)) throw MetadataException("The version id contains characters that are not allowed")
        val inheritsFrom = json.string("inheritsFrom")
        if (inheritsFrom != null && !VersionIds.isValid(inheritsFrom)) {
            throw MetadataException("The parent version id contains characters that are not allowed")
        }

        val jarId = json.string("jar") ?: id
        if (!VersionIds.isValid(jarId)) throw MetadataException("The name of the game jar contains characters that are not allowed")

        val arguments = json.obj("arguments")
        val assetIndexJson = json.obj("assetIndex")
        val assetIndex = if (assetIndexJson != null) {
            val assetId = assetIndexJson.string("id") ?: throw MetadataException("The asset index has no id")
            if (!VersionIds.isValid(assetId)) throw MetadataException("The asset index id contains characters that are not allowed")
            val ref = parseFileRef(assetIndexJson) ?: throw MetadataException("The asset index has no download address")
            AssetIndexRef(assetId, ref, assetIndexJson.long("totalSize") ?: 0L)
        } else null

        return VersionMetadata(
            id = id,
            type = json.string("type"),
            inheritsFrom = inheritsFrom,
            mainClass = json.string("mainClass"),
            legacyGameArguments = json.string("minecraftArguments"),
            gameArguments = parseArguments(arguments?.get("game")),
            jvmArguments = parseArguments(arguments?.get("jvm")),
            libraries = json.array("libraries")?.mapNotNull { element ->
                if (element.isJsonObject) parseLibrary(element.asJsonObject) else null
            } ?: emptyList(),
            assetIndex = assetIndex,
            assetsName = json.string("assets"),
            client = json.obj("downloads")?.obj("client")?.let { parseFileRef(it) },
            javaMajorVersion = json.obj("javaVersion")?.long("majorVersion")?.toInt(),
            logging = parseLogging(json.obj("logging")?.obj("client")),
            jarId = jarId
        )
    }

    private fun parseFileRef(json: JsonObject): FileRef? {
        val url = json.string("url")
        if (url.isNullOrBlank()) return null
        return FileRef(url = url, sha1 = json.string("sha1"), size = json.long("size") ?: 0L, path = json.string("path"))
    }

    private fun parseLibrary(json: JsonObject): Library? {
        val rawName = json.string("name") ?: return null
        val downloads = json.obj("downloads")
        val classifiers = LinkedHashMap<String, FileRef>()
        downloads?.obj("classifiers")?.entrySet()?.forEach { (key, value) ->
            if (value.isJsonObject) parseFileRef(value.asJsonObject)?.let { classifiers[key] = it }
        }
        val natives = LinkedHashMap<String, String>()
        json.obj("natives")?.entrySet()?.forEach { (key, value) ->
            if (value.isJsonPrimitive && value.asJsonPrimitive.isString) natives[key] = value.asString
        }
        return Library(
            rawName = rawName,
            name = MavenName.parse(rawName),
            rules = Rules.parse(json.array("rules")),
            artifact = downloads?.obj("artifact")?.let { parseFileRef(it) },
            classifiers = classifiers,
            natives = natives,
            repositoryUrl = json.string("url"),
            repositorySha1 = json.string("sha1"),
            repositorySize = json.long("size") ?: 0L
        )
    }

    private fun parseArguments(element: JsonElement?): List<ArgumentSpec> {
        if (element == null || !element.isJsonArray) return emptyList()
        val result = ArrayList<ArgumentSpec>()
        for (item in element.asJsonArray) {
            when {
                item.isJsonPrimitive && item.asJsonPrimitive.isString ->
                    result.add(ArgumentSpec(listOf(item.asString), emptyList()))
                item.isJsonObject -> {
                    val entry = item.asJsonObject
                    val value = entry.get("value") ?: continue
                    val values = when {
                        value.isJsonPrimitive && value.asJsonPrimitive.isString -> listOf(value.asString)
                        value.isJsonArray -> value.asJsonArray.filter { it.isJsonPrimitive && it.asJsonPrimitive.isString }.map { it.asString }
                        else -> continue
                    }
                    result.add(ArgumentSpec(values, Rules.parse(entry.array("rules"))))
                }
            }
        }
        return result
    }

    private fun parseLogging(json: JsonObject?): LoggingConfig? {
        if (json == null) return null
        val argument = json.string("argument") ?: return null
        val file = json.obj("file") ?: return null
        val fileId = file.string("id") ?: return null
        val ref = parseFileRef(file) ?: return null
        return LoggingConfig(argument, fileId, ref)
    }
}

/** Walks `inheritsFrom` chains: [load] returns the metadata of a version id, [maxDepth] stops loops and absurd chains. */
fun resolveInheritance(version: VersionMetadata, maxDepth: Int = 5, load: (String) -> VersionMetadata): VersionMetadata {
    var current = version
    val visited = HashSet<String>()
    visited.add(version.id)
    var depth = 0
    while (current.inheritsFrom != null) {
        val parentId = current.inheritsFrom!!
        if (++depth > maxDepth) throw MetadataException("The version inherits from too many other versions")
        if (!visited.add(parentId)) throw MetadataException("The version inherits from itself")
        val parent = load(parentId)
        current = current.mergedOnto(parent).copy(inheritsFrom = parent.inheritsFrom)
    }
    return current
}
