package com.mf.minecraftlauncher.core

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** A feature that is on this phone: its details, when it was installed, and its own folder (files and data). */
data class InstalledFeature(val feature: Feature, val installedAtMs: Long, val dir: File) {
    val iconFile: File get() = File(dir, feature.icon)

    /** The folder a feature keeps its own data in. Removing the feature removes it with everything else. */
    val dataDir: File get() = File(dir, Feature.DATA_DIR)
}

/** What [InstalledFeatures.remove] did. [leftover] is true when a hidden remainder could not be deleted yet; it is retried at the next start. */
data class FeatureRemoval(val id: String, val leftover: Boolean)

/**
 * The features on this phone. The list is kept in `installed.json` below [root] and every feature has a folder named
 * after its id, holding its files in `manifest.json`, its icon, and its data in `data/`. The list on disk is checked
 * against the folders each time it is read: a feature whose folder or manifest is gone is not listed.
 */
class InstalledFeatures(private val root: File) {
    private val listFile = File(root, "installed.json")
    private var cache: LinkedHashMap<String, InstalledFeature>? = null

    /** All features, sorted by name. */
    @Synchronized
    fun list(): List<InstalledFeature> =
        loaded().values.sortedWith(compareBy({ it.feature.name.lowercase() }, { it.feature.id }))

    @Synchronized
    fun get(id: String): InstalledFeature? = loaded()[id]

    @Synchronized
    fun isInstalled(id: String): Boolean = loaded().containsKey(id)

    /**
     * Reads the list and cleans up leftovers of an interrupted install or removal. Call it before an install starts: the
     * first read deletes folders such as `<id>.new`, which must not happen while one is being filled.
     */
    @Synchronized
    fun prepare() {
        loaded()
    }

    /** The version of [id] that is on the phone, or null. */
    @Synchronized
    fun versionOf(id: String): String? = loaded()[id]?.feature?.version

    /**
     * Puts a finished feature folder ([fresh], made beside the others) in place and records it. An older copy of the same
     * feature is replaced, but its `data/` folder is kept, so an update does not lose what the player saved.
     */
    @Synchronized
    @Throws(IOException::class)
    fun install(fresh: File, feature: Feature, atMs: Long) {
        val state = loaded()
        val target = File(root, feature.id)
        val old = File(root, ".${feature.id}.old")
        FileTrees.delete(old)
        if (target.exists()) {
            val oldData = File(target, Feature.DATA_DIR)
            if (oldData.isDirectory && !oldData.renameTo(File(fresh, Feature.DATA_DIR))) {
                throw IOException("Could not keep the data of ${feature.name}")
            }
            if (!target.renameTo(old)) throw IOException("Could not replace ${feature.name}")
            if (!fresh.renameTo(target)) {
                old.renameTo(target)
                throw IOException("Could not install ${feature.name}")
            }
        } else if (!fresh.renameTo(target)) {
            throw IOException("Could not install ${feature.name}")
        }
        state[feature.id] = InstalledFeature(feature, atMs, target)
        save(state)
        try {
            FileTrees.delete(old)
        } catch (e: IOException) {
            // hidden leftover; removed at the next start
        }
    }

    /**
     * Removes a feature: its folder with files and data is deleted and it leaves the list at once. The folder is first
     * renamed out of the way, so the feature is gone even if deleting a big folder is cut short; what is left is removed
     * at the next start.
     */
    @Synchronized
    @Throws(FeatureException::class)
    fun remove(id: String): FeatureRemoval {
        val state = loaded()
        if (!state.containsKey(id)) throw FeatureException("That feature is not installed")
        val dir = File(root, id)
        val gone = File(root, ".$id.deleting")
        try {
            FileTrees.delete(gone)
            if (dir.exists() && !dir.renameTo(gone)) throw IOException("The feature's folder is in use")
        } catch (e: IOException) {
            throw FeatureException("Could not delete the feature: ${e.message}", e)
        }
        state.remove(id)
        try {
            save(state)
        } catch (e: IOException) {
            // The folder is already gone, so the feature really is removed; the list on disk is corrected when it is read again.
        }
        val leftover = try {
            FileTrees.delete(gone)
            false
        } catch (e: IOException) {
            true
        }
        return FeatureRemoval(id, leftover)
    }

    /** The folder for [id]; fails for anything that is not a valid feature id. */
    fun dirFor(id: String): File {
        require(FeatureRules.isValidId(id)) { "Not a valid feature id" }
        return File(root, id)
    }

    // ---- reading and writing the list ------------------------------------------------------------------------------

    private fun loaded(): LinkedHashMap<String, InstalledFeature> {
        cache?.let { return it }
        removeLeftovers()
        val result = LinkedHashMap<String, InstalledFeature>()
        var changed = false
        val saved = readSaved()
        for ((id, at) in saved) {
            val feature = readManifest(id)
            if (feature == null) changed = true else result[id] = InstalledFeature(feature, at, File(root, id))
        }
        cache = result
        if (changed) {
            try {
                save(result)
            } catch (e: IOException) {
                // the corrected list is written the next time anything changes
            }
        }
        return result
    }

    private fun readSaved(): List<Pair<String, Long>> {
        if (!listFile.isFile) return emptyList()
        return try {
            val json = parseJsonObject(listFile.readText(Charsets.UTF_8))
            val array = json.array("features") ?: return emptyList()
            val out = ArrayList<Pair<String, Long>>()
            for (element in array) {
                if (!element.isJsonObject) continue
                val item = element.asJsonObject
                val id = item.string("id")?.takeIf { FeatureRules.isValidId(it) } ?: continue
                if (out.any { it.first == id }) continue
                out.add(id to (item.long("installedAtMs") ?: 0L).coerceAtLeast(0))
            }
            out
        } catch (e: Exception) {
            // A damaged list is kept aside (never deleted) and the features on disk are not listed from it.
            try {
                Files.move(listFile.toPath(), File(root, "installed.json.broken").toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (ignored: IOException) {
            }
            emptyList()
        }
    }

    private fun readManifest(id: String): Feature? {
        val file = File(File(root, id), Feature.MANIFEST)
        if (!file.isFile || file.length() > 64 * 1024) return null
        return try {
            Feature.fromManifest(parseJsonObject(file.readText(Charsets.UTF_8))).takeIf { it.id == id }
        } catch (e: Exception) {
            null
        }
    }

    private fun save(state: Map<String, InstalledFeature>) {
        val array = JsonArray()
        for (item in state.values) {
            val entry = JsonObject()
            entry.addProperty("id", item.feature.id)
            entry.addProperty("installedAtMs", item.installedAtMs)
            array.add(entry)
        }
        val json = JsonObject()
        json.addProperty("schema", 1)
        json.add("features", array)
        root.mkdirs()
        val temp = File(root, "installed.json.tmp")
        temp.writeText(json.toString(), Charsets.UTF_8)
        Files.move(temp.toPath(), listFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun removeLeftovers() {
        val names = root.list() ?: return
        for (name in names) {
            if (name.endsWith(".new") || (name.startsWith(".") && (name.endsWith(".deleting") || name.endsWith(".old")))) {
                try {
                    FileTrees.delete(File(root, name))
                } catch (e: IOException) {
                    // tried again at the next start
                }
            }
        }
    }
}
