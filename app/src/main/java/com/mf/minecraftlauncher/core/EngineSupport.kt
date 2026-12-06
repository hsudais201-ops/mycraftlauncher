package com.mf.minecraftlauncher.core

/**
 * Whether the game engine can run a version at all. Asked before anything is downloaded (so that the player is not
 * made to wait for hundreds of megabytes of a game that cannot start) and again before the start-up command is built.
 */
object EngineSupport {
    /**
     * @return null when the engine can run [version]; otherwise one sentence for the player that says why not.
     * [rules] is the context of this phone, see [DeviceInfo.ruleContext].
     */
    fun problem(version: VersionMetadata, rules: RuleContext): String? {
        val names = version.libraries.filter { Rules.allows(it.rules, rules) }.map { it.rawName }
        val usesSdl = names.any { it.startsWith("org.lwjgl:lwjgl-sdl:") }
        val usesGlfw = names.any { it.startsWith("org.lwjgl:lwjgl-glfw:") }
        if (usesSdl && !usesGlfw) {
            return "Minecraft ${version.id} opens its window through SDL 3. This launcher cannot do that yet and only runs " +
                "versions that use GLFW. Choose an older version."
        }
        return null
    }
}
