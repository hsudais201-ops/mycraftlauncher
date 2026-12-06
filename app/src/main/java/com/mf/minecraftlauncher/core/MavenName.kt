package com.mf.minecraftlauncher.core

/** A library name such as `org.ow2.asm:asm:9.3`, `org.lwjgl:lwjgl:3.3.1:natives-linux` or `a.b:c:1.0@zip`. */
data class MavenName(
    val group: String,
    val artifact: String,
    val version: String,
    val classifier: String?,
    val extension: String
) {
    /** Identifies a library regardless of its version: the newer one replaces the older one. */
    val key: String get() = "$group:$artifact" + (if (classifier != null) ":$classifier" else "")

    /** Where the file lives below a `libraries` folder, also on Mojang's and the loaders' servers. */
    fun relativePath(): String {
        val file = "$artifact-$version" + (if (classifier != null) "-$classifier" else "") + ".$extension"
        return group.replace('.', '/') + "/$artifact/$version/$file"
    }

    companion object {
        private val PART = Regex("^[A-Za-z0-9_.+\\-]+$")

        /** Returns null for anything that is not a plain, well-formed name. */
        fun parse(text: String): MavenName? {
            val extension = if ('@' in text) text.substringAfter('@') else "jar"
            val coordinates = text.substringBefore('@')
            val parts = coordinates.split(':')
            if (parts.size !in 3..4) return null
            if (!PART.matches(extension)) return null
            if (parts.any { !PART.matches(it) }) return null
            val group = parts[0]
            if (group.split('.').any { it.isEmpty() || it == ".." }) return null
            if (parts.any { it == "." || it == ".." }) return null
            return MavenName(group, parts[1], parts[2], parts.getOrNull(3), extension)
        }
    }
}
