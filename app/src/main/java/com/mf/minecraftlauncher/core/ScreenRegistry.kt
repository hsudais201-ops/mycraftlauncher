package com.mf.minecraftlauncher.core

/**
 * Which screen belongs to which `entryScreen` name of a feature. Adding a feature means registering one more name here (in
 * the app, one line); the menu, the store and the installer do not change. [H] is what a screen is built from, [S] the
 * screen itself.
 */
class ScreenRegistry<H, S> {
    private val factories = LinkedHashMap<String, (H) -> S>()

    /** @throws IllegalArgumentException for a name the catalog could not carry, or one that is already taken */
    @Synchronized
    fun register(entryScreen: String, factory: (H) -> S) {
        require(FeatureRules.isValidScreen(entryScreen)) { "'$entryScreen' is not a valid screen name" }
        require(entryScreen !in factories) { "The screen '$entryScreen' is already registered" }
        factories[entryScreen] = factory
    }

    @Synchronized
    fun supports(entryScreen: String): Boolean = entryScreen in factories

    @Synchronized
    fun names(): List<String> = factories.keys.toList()

    /** Builds the screen, or null when no screen has that name. */
    fun create(entryScreen: String, host: H): S? {
        val factory = synchronized(this) { factories[entryScreen] } ?: return null
        return factory(host)
    }
}
