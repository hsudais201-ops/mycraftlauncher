package com.mf.minecraftlauncher.core

import java.io.File
import java.io.IOException
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** One feature the store offers. Paths are relative to the store's address and checked; the hashes are lower-case SHA-256. */
data class CatalogEntry(
    val id: String,
    val name: String,
    val description: String,
    val version: String,
    val entryScreen: String,
    val iconPath: String,
    val iconSha256: String,
    val iconSize: Long,
    val packagePath: String,
    val packageSha256: String,
    val packageSize: Long
)

/** The store's list could not be had, neither from the internet nor from the copy kept from earlier. */
class CatalogException(message: String, cause: Throwable? = null) : Exception(message, cause)

object CatalogParser {
    const val MAX_ENTRIES = 100
    const val MAX_BYTES = 256 * 1024
    const val SCHEMA = 1L

    /** @throws CatalogException when the text is not a catalog this launcher understands (nothing is half-accepted) */
    fun parse(text: String): List<CatalogEntry> {
        if (text.length > MAX_BYTES) throw CatalogException("The feature list is too large")
        val root = try {
            parseJsonObject(text)
        } catch (e: MetadataException) {
            throw CatalogException("The feature list is damaged: ${e.message}")
        }
        if (root.long("schema") != SCHEMA) throw CatalogException("The feature list is from a newer launcher version")
        val array = root.array("features") ?: throw CatalogException("The feature list has no features entry")
        if (array.size() > MAX_ENTRIES) throw CatalogException("The feature list has too many features")
        val seen = HashSet<String>()
        val entries = ArrayList<CatalogEntry>()
        for ((index, element) in array.withIndex()) {
            if (!element.isJsonObject) throw CatalogException("Feature ${index + 1} in the list is damaged")
            val e = element.asJsonObject
            val id = e.string("id")?.takeIf { FeatureRules.isValidId(it) }
                ?: throw CatalogException("Feature ${index + 1} in the list has no valid id")
            if (!seen.add(id)) throw CatalogException("The feature list names $id twice")
            fun bad(what: String): Nothing = throw CatalogException("Feature $id has no valid $what")
            val iconPath = e.string("icon")?.takeIf { isStorePath(it) && it.endsWith(".png") } ?: bad("icon address")
            val packagePath = e.string("package")?.takeIf { isStorePath(it) && it.endsWith(".zip") } ?: bad("package address")
            val iconSize = e.long("iconSize")?.takeIf { it in 1..FeatureRules.MAX_ICON_BYTES } ?: bad("icon size")
            val packageSize = e.long("packageSize")?.takeIf { it in 1..FeatureRules.MAX_PACKAGE_BYTES } ?: bad("package size")
            entries.add(
                CatalogEntry(
                    id = id,
                    name = FeatureRules.cleanLine(e.string("name"), FeatureRules.MAX_NAME) ?: bad("name"),
                    description = FeatureRules.cleanLine(e.string("description"), FeatureRules.MAX_DESCRIPTION) ?: bad("description"),
                    version = e.string("version")?.takeIf { FeatureRules.isValidVersion(it) } ?: bad("version"),
                    entryScreen = e.string("entryScreen")?.takeIf { FeatureRules.isValidScreen(it) } ?: bad("entry screen"),
                    iconPath = iconPath,
                    iconSha256 = e.string("iconSha256")?.takeIf { FeatureRules.isValidSha256(it) } ?: bad("icon checksum"),
                    iconSize = iconSize,
                    packagePath = packagePath,
                    packageSha256 = e.string("packageSha256")?.takeIf { FeatureRules.isValidSha256(it) } ?: bad("package checksum"),
                    packageSize = packageSize
                )
            )
        }
        return entries
    }

    /** A path below the store's address: safe segments only, short, plain characters. */
    fun isStorePath(path: String): Boolean =
        path.length <= 120 && SafePaths.isSafeRelativePath(path) && path.all { it.isLetterOrDigit() && it.code < 128 || it in "-_./" }
}

/**
 * Which addresses the store may use: https, the store's own host, and only below the store's own folder. A catalog (or a
 * redirect) cannot point the launcher anywhere else, not even to another folder of the same website.
 */
class StoreUrlPolicy(baseUrl: String) : UrlPolicy {
    private val base: URL = parseUrlOrNull(baseUrl)?.takeIf { it.protocol == "https" && it.path.endsWith("/") }
        ?: throw IllegalArgumentException("The store address must be an https address ending in /")

    override fun isAllowed(url: URL): Boolean {
        if (url.protocol != "https" || url.userInfo != null || url.query != null || url.ref != null) return false
        if (url.port != -1 && url.port != 443) return false
        if (!url.host.equals(base.host, ignoreCase = true)) return false
        val path = url.path
        if (path.contains("..") || path.contains('%') || path.contains('\\') || path.contains("//")) return false
        return path.startsWith(base.path) && path.length > base.path.length
    }
}

/** What [CatalogRepository.load] found. [fromCache] is true when the internet failed and the saved copy was used. */
data class CatalogResult(
    val entries: List<CatalogEntry>,
    val fromCache: Boolean,
    /** When the copy being shown was saved (milliseconds since 1970). */
    val savedAtMs: Long,
    /** Why the internet could not be used, when [fromCache] is true. */
    val problem: String?
)

/**
 * Loads the store's list from the internet and keeps the last good copy for offline use. A downloaded list replaces the
 * saved copy only after it has been fully checked, so a bad download never destroys a good copy.
 */
class CatalogRepository(
    private val cacheFile: File,
    private val stagingDir: File,
    private val downloader: FileDownloader,
    private val baseUrl: String,
    private val catalogPath: String = "catalog.json",
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    @Throws(CatalogException::class)
    fun load(isCancelled: () -> Boolean = { false }): CatalogResult {
        val problem: String = try {
            val entries = download(isCancelled)
            return CatalogResult(entries, false, clock(), null)
        } catch (e: DownloadCancelledException) {
            throw CatalogException("Cancelled")
        } catch (e: CatalogException) {
            e.message ?: "The feature list is not usable"
        } catch (e: IOException) {
            e.message ?: "No connection"
        }
        val saved = readCache()
            ?: throw CatalogException("The feature store could not be reached: $problem")
        return CatalogResult(saved.first, true, saved.second, problem)
    }

    private fun download(isCancelled: () -> Boolean): List<CatalogEntry> {
        stagingDir.mkdirs()
        val staged = File(stagingDir, "catalog.new")
        staged.delete()
        File(stagingDir, "catalog.new.part").delete()
        val item = DownloadItem(ItemKind.FEATURE, baseUrl + catalogPath, "catalog.new", null, 0, "the feature list")
        downloader.fetch(item, stagingDir, isCancelled = isCancelled)
        val text = try {
            staged.readText(Charsets.UTF_8)
        } finally {
            staged.delete()
        }
        val entries = CatalogParser.parse(text)
        saveCache(text)
        return entries
    }

    private fun saveCache(text: String) {
        cacheFile.parentFile?.mkdirs()
        val temp = File(cacheFile.path + ".tmp")
        temp.writeText(text, Charsets.UTF_8)
        Files.move(temp.toPath(), cacheFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun readCache(): Pair<List<CatalogEntry>, Long>? {
        if (!cacheFile.isFile || cacheFile.length() > CatalogParser.MAX_BYTES) return null
        return try {
            CatalogParser.parse(cacheFile.readText(Charsets.UTF_8)) to cacheFile.lastModified()
        } catch (e: Exception) {
            null
        }
    }
}
