package com.mf.minecraftlauncher.core

/** Splitting and filling in of command-line text. */
object ArgumentText {
    /**
     * Splits what the user typed into "extra arguments" like a shell would, enough for this purpose: white space
     * separates arguments, double quotes keep spaces together and are removed, a quote with a backslash in front of it
     * is an ordinary character, an unclosed quote runs to the end of the text. Empty arguments are dropped.
     */
    fun split(text: String): List<String> {
        val result = ArrayList<String>()
        val current = StringBuilder()
        var inQuotes = false
        for ((index, c) in text.withIndex()) {
            when {
                c == '"' && (index == 0 || text[index - 1] != '\\') -> inQuotes = !inQuotes
                c.isWhitespace() && !inQuotes -> {
                    if (current.isNotEmpty()) {
                        result.add(current.toString())
                        current.setLength(0)
                    }
                }
                else -> current.append(c)
            }
        }
        if (current.isNotEmpty()) result.add(current.toString())
        return result
    }

    private val PLACEHOLDER = Regex("\\$\\{([A-Za-z0-9_]+)}")

    /** Replaces every `${name}` that [values] knows; unknown ones stay as they are. */
    fun expand(text: String, values: Map<String, String>): String =
        PLACEHOLDER.replace(text) { match -> values[match.groupValues[1]] ?: match.value }

    /** The `${name}` placeholders still in [text]. */
    fun unresolved(text: String): List<String> = PLACEHOLDER.findAll(text).map { it.value }.toList()
}

/** Which of the installed Java runtimes a game gets. */
object RuntimeChoice {
    /**
     * The smallest installed Java that is at least [required]: games are only tested with the Java they ask for, and
     * a newer one is the next best thing, while an older one cannot run the game at all. Null when none is new enough.
     */
    fun pick(required: Int, installed: Collection<Int>): Int? = installed.filter { it >= required }.minOrNull()
}

/**
 * Which of the two log4j configuration files the game gets. Both switch off log4j's "message lookups" (the hole behind
 * "Log4Shell"): old games (log4j 2.0 beta, Minecraft 1.7 to 1.11) cannot take the modern switch and get a filter that
 * throws away messages containing `${...}`, newer ones use `%msg{nolookups}`.
 */
object Log4jChoice {
    const val OLD_ASSET = "components/log4j-1.7.xml"
    const val NEW_ASSET = "components/log4j-1.12.xml"

    /** Name of the engine asset to copy next to the game's version file. */
    fun assetFor(version: VersionMetadata): String {
        val log4j = version.libraries.firstNotNullOfOrNull { library ->
            library.name?.takeIf { it.group == "org.apache.logging.log4j" && it.artifact == "log4j-core" }
        } ?: return NEW_ASSET
        val pieces = log4j.version.split('.', '-')
        val major = pieces.getOrNull(0)?.toIntOrNull() ?: return NEW_ASSET
        val minor = pieces.getOrNull(1)?.toIntOrNull() ?: 0
        // 2.0-beta9 (Minecraft 1.7 - 1.11) up to 2.7 lack the "nolookups" switch; 2.8.1 came with Minecraft 1.12
        return if (major < 2 || (major == 2 && minor < 8)) OLD_ASSET else NEW_ASSET
    }
}
