package com.mf.minecraftlauncher.core

import java.io.File
import java.net.MalformedURLException
import java.net.URL

/** Decides which addresses the launcher may download from. Everything not allowed is refused, never "tried anyway". */
fun interface UrlPolicy {
    fun isAllowed(url: URL): Boolean
}

/** Parses [text] as a URL, or returns null when it is not one. */
fun parseUrlOrNull(text: String): URL? = try {
    URL(text)
} catch (_: MalformedURLException) {
    null
}

/**
 * Only https, only the given host names (exact match, no sub-domains), no user info, no unusual port.
 * Look-alikes such as `libraries.minecraft.net.evil.example` or `evil.example/#@libraries.minecraft.net` are refused.
 */
class HttpsHostAllowList(hosts: Set<String>) : UrlPolicy {
    private val hosts: Set<String> = hosts.map { it.lowercase() }.toSet()

    override fun isAllowed(url: URL): Boolean =
        url.protocol == "https" &&
            url.userInfo == null &&
            (url.port == -1 || url.port == 443) &&
            url.host.lowercase() in hosts

    operator fun plus(moreHosts: Set<String>): HttpsHostAllowList = HttpsHostAllowList(hosts + moreHosts)
}

/** The hosts Mojang uses for version metadata, game files, libraries and assets. */
object MojangHosts {
    val HOSTS: Set<String> = setOf(
        "piston-meta.mojang.com",
        "piston-data.mojang.com",
        "launchermeta.mojang.com",
        "launcher.mojang.com",
        "libraries.minecraft.net",
        "resources.download.minecraft.net"
    )

    val POLICY: HttpsHostAllowList = HttpsHostAllowList(HOSTS)
}

/** File-name rules shared by every place that turns text from the internet into a path on this phone. */
object SafePaths {
    fun isSafeSegment(name: String): Boolean =
        name.isNotEmpty() && name != "." && name != ".." &&
            name.none { it == '/' || it == '\\' || it == '\u0000' }

    /** A relative path made only of safe segments separated by `/`: no leading slash, no `..`, no empty parts. */
    fun isSafeRelativePath(path: String): Boolean =
        path.isNotEmpty() && path.split('/').all { isSafeSegment(it) }

    /**
     * Resolves [relative] below [root] and proves the result stays inside it, also after symbolic links are resolved.
     * @throws IllegalArgumentException if the path is unsafe
     */
    fun resolve(root: File, relative: String): File {
        require(isSafeRelativePath(relative)) { "Unsafe file path: ${printable(relative)}" }
        val rootCanonical = root.canonicalFile
        val resolved = File(rootCanonical, relative).canonicalFile
        require(resolved.path.startsWith(rootCanonical.path + File.separator)) {
            "File path leaves the game folder: ${printable(relative)}"
        }
        return resolved
    }

    /** Text from outside, made safe to put into an error message. */
    fun printable(text: String): String = text.take(200).map { if (it.isISOControl()) '?' else it }.joinToString("")
}
