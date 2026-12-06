package com.mf.minecraftlauncher.core

import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * An offline (no Microsoft account) player. The id is the one a game server in offline mode derives from the name,
 * so the same name always gives the same id. Offline players cannot join servers that check accounts.
 */
data class OfflineProfile(val name: String, val uuid: UUID) {
    /** The id without dashes, as the game's `--uuid` argument wants it. */
    val uuidText: String get() = uuid.toString().replace("-", "")

    companion object {
        private val NAME = Regex("^[A-Za-z0-9_]{3,16}$")

        fun isValidName(name: String): Boolean = NAME.matches(name)

        /** @throws IllegalArgumentException for names the game would not accept */
        fun create(name: String): OfflineProfile {
            require(isValidName(name)) { "A player name has 3 to 16 letters, digits or underscores" }
            val id = UUID.nameUUIDFromBytes("OfflinePlayer:$name".toByteArray(StandardCharsets.UTF_8))
            return OfflineProfile(name, id)
        }
    }
}
