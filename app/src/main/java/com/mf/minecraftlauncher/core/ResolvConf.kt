package com.mf.minecraftlauncher.core

import java.io.File
import java.io.IOException

/**
 * The DNS settings file for the game's Java. Android has no `/etc/resolv.conf`, and Minecraft looks up the address of
 * servers that use a "SRV record" (`_minecraft._tcp.<host>`) with Java's own DNS code, which reads such a file. The engine
 * is told where ours is (`ext.net.resolvPath`).
 */
object ResolvConf {
    private val IPV4 = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")

    /** The public servers asked after the phone's own ones; phones in China get servers that are reachable there. */
    private val PUBLIC_DEFAULT = listOf("1.1.1.1", "8.8.8.8")
    private val PUBLIC_CHINA = listOf("223.5.5.5", "119.29.29.29")

    fun isIpv4(text: String): Boolean {
        val match = IPV4.matchEntire(text) ?: return false
        return match.groupValues.drop(1).all { it.toInt() in 0..255 }
    }

    /**
     * The phone's own DNS servers first (IPv4 only: Java's DNS code cannot read an IPv6 address from this file), then two
     * public ones as a fallback, no address twice.
     */
    fun servers(systemServers: List<String>, country: String): List<String> {
        val fallback = if (country.equals("CN", ignoreCase = true)) PUBLIC_CHINA else PUBLIC_DEFAULT
        return (systemServers.map { it.trim() }.filter { isIpv4(it) } + fallback).distinct()
    }

    fun text(servers: List<String>): String = servers.joinToString("") { "nameserver $it\n" }

    /** Writes the file when it is missing or different. @return true when it was written */
    @Throws(IOException::class)
    fun write(file: File, servers: List<String>): Boolean {
        val wanted = text(servers)
        if (file.isFile && file.readText(Charsets.UTF_8) == wanted) return false
        file.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) throw IOException("Could not create ${it.name}") }
        file.writeText(wanted, Charsets.UTF_8)
        return true
    }
}
