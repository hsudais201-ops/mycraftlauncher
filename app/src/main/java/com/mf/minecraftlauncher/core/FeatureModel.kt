package com.mf.minecraftlauncher.core

import com.google.gson.JsonObject

/** A problem with a feature (catalog, package, install, removal). The message is meant to be shown to the player. */
class FeatureException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The rules every text from outside (catalog, package manifest) must follow before the launcher uses it. */
object FeatureRules {
    const val MAX_NAME = 40
    const val MAX_DESCRIPTION = 300
    const val MAX_ICON_BYTES = 256L * 1024
    const val MAX_PACKAGE_BYTES = 8L * 1024 * 1024

    private val ID = Regex("^[a-z0-9][a-z0-9-]{0,31}$")
    private val VERSION = Regex("^[0-9]{1,4}(\\.[0-9]{1,4}){1,3}$")
    private val SCREEN = Regex("^[a-z0-9][a-z0-9_]{0,39}$")
    private val ICON = Regex("^[a-z0-9][a-z0-9_-]{0,31}\\.png$")
    private val SHA256 = Regex("^[0-9a-f]{64}$")

    fun isValidId(id: String): Boolean = ID.matches(id)
    fun isValidVersion(version: String): Boolean = VERSION.matches(version)
    fun isValidScreen(screen: String): Boolean = SCREEN.matches(screen)
    fun isValidIconName(name: String): Boolean = ICON.matches(name)
    fun isValidSha256(hash: String): Boolean = SHA256.matches(hash)

    /** [text] when it is a non-blank single line of at most [max] characters without control characters, else null. */
    fun cleanLine(text: String?, max: Int): String? {
        if (text == null) return null
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed.length > max) return null
        if (trimmed.any { it.isISOControl() }) return null
        return trimmed
    }

    /** Compares two versions such as "1.2.10" and "1.10.0" number by number. */
    fun compareVersions(a: String, b: String): Int {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }
}

/**
 * What a feature is: the model both the store and the launcher's feature list work with.
 *
 * @property entryScreen the name of the screen the launcher opens for it; the registry on the phone must know that name
 * @property icon the file name of the icon inside the feature's own folder
 */
data class Feature(
    val id: String,
    val name: String,
    val description: String,
    val version: String,
    val entryScreen: String,
    val icon: String
) {
    companion object {
        const val MANIFEST = "manifest.json"
        const val DATA_DIR = "data"

        /** Reads the `manifest.json` of a feature package. Every field is checked; nothing is guessed. */
        fun fromManifest(json: JsonObject): Feature {
            val id = json.string("id")?.takeIf { FeatureRules.isValidId(it) }
                ?: throw FeatureException("The feature has no valid id")
            val name = FeatureRules.cleanLine(json.string("name"), FeatureRules.MAX_NAME)
                ?: throw FeatureException("The feature $id has no valid name")
            val description = FeatureRules.cleanLine(json.string("description"), FeatureRules.MAX_DESCRIPTION)
                ?: throw FeatureException("The feature $id has no valid description")
            val version = json.string("version")?.takeIf { FeatureRules.isValidVersion(it) }
                ?: throw FeatureException("The feature $id has no valid version")
            val screen = json.string("entryScreen")?.takeIf { FeatureRules.isValidScreen(it) }
                ?: throw FeatureException("The feature $id has no valid entry screen")
            val icon = json.string("icon")?.takeIf { FeatureRules.isValidIconName(it) }
                ?: throw FeatureException("The feature $id has no valid icon")
            return Feature(id, name, description, version, screen, icon)
        }
    }
}
