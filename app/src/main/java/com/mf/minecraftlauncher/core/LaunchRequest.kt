package com.mf.minecraftlauncher.core

import com.google.gson.JsonObject

/**
 * What the main screen hands to the game screen, which runs in a process of its own: everything needed to start one
 * game, as plain text. The text is checked again when it is read, so a made-up request from another app cannot make the
 * launcher do something the main screen would not have allowed.
 */
data class LaunchRequest(
    val versionId: String,
    val playerName: String,
    val ramMb: Int,
    val rendererId: String,
    val userJvmArgs: String = "",
    val userGameArgs: String = "",
    /** A fixed Java version, or null for the one the game asks for. */
    val javaMajor: Int? = null
) {
    fun toJson(): String {
        val json = JsonObject()
        json.addProperty("version", versionId)
        json.addProperty("player", playerName)
        json.addProperty("ramMb", ramMb)
        json.addProperty("renderer", rendererId)
        json.addProperty("jvmArgs", userJvmArgs)
        json.addProperty("gameArgs", userGameArgs)
        javaMajor?.let { json.addProperty("java", it) }
        return json.toString()
    }

    companion object {
        const val MAX_ARGUMENT_CHARS = 4000
        const val MAX_RAM_MB = 65536

        /** @throws LaunchException when the text is not a valid request; the message is meant for the user */
        fun fromJson(text: String): LaunchRequest {
            val json = try {
                parseJsonObject(text)
            } catch (e: MetadataException) {
                throw LaunchException("The start request is damaged")
            }
            val version = json.string("version") ?: throw LaunchException("The start request names no version")
            if (!VersionIds.isValid(version)) throw LaunchException("The start request names an invalid version")
            val player = json.string("player") ?: throw LaunchException("The start request names no player")
            if (!OfflineProfile.isValidName(player)) throw LaunchException("The player name is not valid")
            val ram = json.exactLong("ramMb") ?: throw LaunchException("The start request has no valid memory size")
            if (ram < EngineCommand.MIN_RAM_MB || ram > MAX_RAM_MB) throw LaunchException("The memory size is not valid")
            val renderer = json.string("renderer") ?: throw LaunchException("The start request names no graphics layer")
            if (RendererSpec.ALL.none { it.id == renderer }) throw LaunchException("The graphics layer is not known")
            val jvmArgs = json.optionalText("jvmArgs")
            val gameArgs = json.optionalText("gameArgs")
            if (jvmArgs.length > MAX_ARGUMENT_CHARS || gameArgs.length > MAX_ARGUMENT_CHARS) {
                throw LaunchException("The extra arguments are too long")
            }
            val java = if (json.has("java")) {
                val value = json.exactLong("java")
                if (value == null || value !in 8..99) throw LaunchException("The Java version is not valid")
                value.toInt()
            } else null
            return LaunchRequest(version, player, ram.toInt(), renderer, jvmArgs, gameArgs, java)
        }
    }
}

/** A whole number from the JSON object; null for anything else (text, fractions, numbers too big for a Long). */
private fun JsonObject.exactLong(name: String): Long? {
    val element = get(name) ?: return null
    if (!element.isJsonPrimitive || !element.asJsonPrimitive.isNumber) return null
    return try {
        element.asBigDecimal.longValueExact()
    } catch (e: ArithmeticException) {
        null
    }
}

/** A text field that may be left out; present but not text is a damaged request. */
private fun JsonObject.optionalText(name: String): String {
    val element = get(name) ?: return ""
    if (element.isJsonNull) return ""
    if (!element.isJsonPrimitive || !element.asJsonPrimitive.isString) throw LaunchException("The start request is damaged")
    return element.asString
}
