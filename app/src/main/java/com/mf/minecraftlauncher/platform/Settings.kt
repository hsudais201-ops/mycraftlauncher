package com.mf.minecraftlauncher.platform

import android.content.Context
import android.content.SharedPreferences
import com.mf.minecraftlauncher.core.EngineCommand
import com.mf.minecraftlauncher.core.LaunchRequest
import com.mf.minecraftlauncher.core.OfflineProfile
import com.mf.minecraftlauncher.core.RamPolicy
import com.mf.minecraftlauncher.core.RendererSpec
import com.mf.minecraftlauncher.core.SettingRanges

/**
 * What the player chose, kept in the app's private storage. Only the launcher screen reads it; the game screen runs in a
 * process of its own and gets what it needs inside its start request.
 */
class Settings(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("mycraft_settings", Context.MODE_PRIVATE)

    /** The offline player name; may be empty or invalid until the player has typed one. */
    var playerName: String
        get() = prefs.getString("player", "") ?: ""
        set(value) = prefs.edit().putString("player", value).apply()

    var selectedVersion: String?
        get() = prefs.getString("version", null)
        set(value) = prefs.edit().putString("version", value).apply()

    /** 0 means "what suits this phone" ([RamPolicy.defaultMb]). */
    var ramMb: Int
        get() = prefs.getInt("ram", 0)
        set(value) = prefs.edit().putInt("ram", value).apply()

    var rendererId: String
        get() {
            val saved = prefs.getString("renderer", null)
            return RendererSpec.ALL.firstOrNull { it.id == saved }?.id ?: RendererSpec.GL4ES.id
        }
        set(value) = prefs.edit().putString("renderer", value).apply()

    /** 0 means "the version that fits the game". */
    var javaMajor: Int
        get() = prefs.getInt("java", 0)
        set(value) = prefs.edit().putInt("java", value).apply()

    var jvmArgs: String
        get() = prefs.getString("jvmArgs", "") ?: ""
        set(value) = prefs.edit().putString("jvmArgs", value).apply()

    var gameArgs: String
        get() = prefs.getString("gameArgs", "") ?: ""
        set(value) = prefs.edit().putString("gameArgs", value).apply()

    var resolutionPercent: Int
        get() = SettingRanges.resolution(prefs.getInt("resolution", SettingRanges.RESOLUTION_DEFAULT))
        set(value) = prefs.edit().putInt("resolution", SettingRanges.resolution(value)).apply()

    var sensitivityPercent: Int
        get() = SettingRanges.sensitivity(prefs.getInt("sensitivity", SettingRanges.SENSITIVITY_DEFAULT))
        set(value) = prefs.edit().putInt("sensitivity", SettingRanges.sensitivity(value)).apply()

    /** The memory to give the game on a phone with [totalRamMb], inside what that phone can give. */
    fun effectiveRamMb(totalRamMb: Int): Int {
        val chosen = ramMb
        return if (chosen <= 0) RamPolicy.defaultMb(totalRamMb) else RamPolicy.clamp(chosen, totalRamMb)
    }

    /** @return null when the player name is not usable yet */
    fun launchRequest(versionId: String, totalRamMb: Int): LaunchRequest? {
        if (!OfflineProfile.isValidName(playerName)) return null
        return LaunchRequest(
            versionId = versionId,
            playerName = playerName,
            ramMb = effectiveRamMb(totalRamMb).coerceAtLeast(EngineCommand.MIN_RAM_MB),
            rendererId = rendererId,
            userJvmArgs = jvmArgs,
            userGameArgs = gameArgs,
            javaMajor = javaMajor.takeIf { it > 0 }
        )
    }
}
