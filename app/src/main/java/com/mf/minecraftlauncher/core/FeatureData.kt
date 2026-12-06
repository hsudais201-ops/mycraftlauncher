package com.mf.minecraftlauncher.core

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executor

// What the two built-in features keep on the phone, and the logic that turns server answers into what the screens show.
// Each list is one small file inside the feature's own data folder, so deleting the feature deletes it with the rest.

private fun writeAtomically(file: File, text: String) {
    file.parentFile?.mkdirs()
    val temp = File(file.path + ".tmp")
    temp.writeText(text, Charsets.UTF_8)
    Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
}

/** Reads a list file; a damaged one is kept aside as `.broken` (never deleted) and counts as empty. */
private fun readListFile(file: File, key: String): JsonArray {
    if (!file.isFile || file.length() > 256 * 1024) return JsonArray()
    return try {
        parseJsonObject(file.readText(Charsets.UTF_8)).array(key) ?: JsonArray()
    } catch (e: Exception) {
        try {
            Files.move(file.toPath(), File(file.path + ".broken").toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (ignored: IOException) {
        }
        JsonArray()
    }
}

// ---- saved servers (Server Stats, and the servers Social Hub looks at) -----------------------------------------------------------

data class SavedServer(val name: String, val address: ServerAddress) {
    val key: String get() = address.key
}

class SavedServers(private val file: File) {
    companion object {
        const val MAX_SERVERS = 30
        const val MAX_NAME = 32
    }

    @Synchronized
    fun list(): List<SavedServer> {
        val out = ArrayList<SavedServer>()
        for (element in readListFile(file, "servers")) {
            if (!element.isJsonObject) continue
            val item = element.asJsonObject
            val host = item.string("host") ?: continue
            val port = item.long("port")?.takeIf { it in 1..65535 }?.toInt() ?: continue
            val address = ServerAddress.parse(ServerAddress(host, port).display) ?: continue
            val name = FeatureRules.cleanLine(item.string("name"), MAX_NAME) ?: address.display
            if (out.none { it.key == address.key } && out.size < MAX_SERVERS) out.add(SavedServer(name, address))
        }
        return out
    }

    /** Saves a server; a blank [name] becomes the address. @throws FeatureException with a message for the player */
    @Synchronized
    @Throws(FeatureException::class)
    fun add(name: String, addressText: String): SavedServer {
        val address = ServerAddress.parse(addressText)
            ?: throw FeatureException("That server address is not valid. Use host or host:port, for example play.example.com:25565")
        val cleanName = if (name.isBlank()) address.display else FeatureRules.cleanLine(name, MAX_NAME)
            ?: throw FeatureException("The name may have at most $MAX_NAME characters and no line breaks")
        val current = list()
        if (current.any { it.key == address.key }) throw FeatureException("That server is already in the list")
        if (current.size >= MAX_SERVERS) throw FeatureException("You can save up to $MAX_SERVERS servers")
        val added = SavedServer(cleanName, address)
        save(current + added)
        return added
    }

    /** True when a server was removed. */
    @Synchronized
    fun remove(key: String): Boolean {
        val current = list()
        val kept = current.filter { it.key != key }
        if (kept.size == current.size) return false
        save(kept)
        return true
    }

    private fun save(servers: List<SavedServer>) {
        val array = JsonArray()
        for (server in servers) {
            val item = JsonObject()
            item.addProperty("name", server.name)
            item.addProperty("host", server.address.host)
            item.addProperty("port", server.address.port)
            array.add(item)
        }
        val json = JsonObject()
        json.addProperty("schema", 1)
        json.add("servers", array)
        try {
            writeAtomically(file, json.toString())
        } catch (e: IOException) {
            throw FeatureException("Could not save the list: ${e.message}", e)
        }
    }
}

// ---- friends (Social Hub) --------------------------------------------------------------------------------------------------------

class FriendList(private val file: File) {
    companion object {
        const val MAX_FRIENDS = 200
    }

    /** The friends' names, sorted without regard to capitals. */
    @Synchronized
    fun list(): List<String> {
        val out = ArrayList<String>()
        for (element in readListFile(file, "friends")) {
            if (!element.isJsonPrimitive || !element.asJsonPrimitive.isString) continue
            val name = element.asString
            if (OfflineProfile.isValidName(name) && out.none { it.equals(name, ignoreCase = true) } && out.size < MAX_FRIENDS) out.add(name)
        }
        return out.sortedBy { it.lowercase() }
    }

    /** @throws FeatureException with a message for the player */
    @Synchronized
    @Throws(FeatureException::class)
    fun add(name: String): String {
        val clean = name.trim()
        if (!OfflineProfile.isValidName(clean)) {
            throw FeatureException("A player name has 3 to 16 letters, digits or underscores")
        }
        val current = list()
        if (current.any { it.equals(clean, ignoreCase = true) }) throw FeatureException("$clean is already in your friends list")
        if (current.size >= MAX_FRIENDS) throw FeatureException("You can keep up to $MAX_FRIENDS friends")
        save(current + clean)
        return clean
    }

    @Synchronized
    fun remove(name: String): Boolean {
        val current = list()
        val kept = current.filter { !it.equals(name, ignoreCase = true) }
        if (kept.size == current.size) return false
        save(kept)
        return true
    }

    private fun save(names: List<String>) {
        val array = JsonArray()
        names.forEach { array.add(it) }
        val json = JsonObject()
        json.addProperty("schema", 1)
        json.add("friends", array)
        try {
            writeAtomically(file, json.toString())
        } catch (e: IOException) {
            throw FeatureException("Could not save the list: ${e.message}", e)
        }
    }
}

/** What Social Hub can honestly say about a friend. */
sealed class Presence {
    /** The friend's name is in the player list of these servers. */
    data class Seen(val servers: List<String>) : Presence()

    /** At least one server that lists its players does not list the friend. This is not proof that the friend is offline. */
    object NotSeen : Presence()

    data class Unknown(val reason: UnknownReason) : Presence()
}

enum class UnknownReason { NO_SERVERS, NONE_ANSWERED, LISTS_HIDDEN }

/** A saved server and what it answered the last time it was asked. */
data class ServerCheck(val serverName: String, val outcome: PingOutcome)

object FriendPresence {
    /**
     * A friend is "seen" when a server's player list contains the name (capitals ignored). A friend who is not in a list
     * is "not seen" only if some server really gave a usable list: one that names its players, or says nobody is on.
     */
    fun compute(friends: List<String>, checks: List<ServerCheck>): Map<String, Presence> {
        val answered = checks.mapNotNull { check -> (check.outcome as? PingOutcome.Online)?.let { check.serverName to it.status } }
        val result = LinkedHashMap<String, Presence>()
        for (friend in friends) {
            val where = answered.filter { (_, status) -> status.sampleNames.any { it.equals(friend, ignoreCase = true) } }.map { it.first }
            result[friend] = when {
                where.isNotEmpty() -> Presence.Seen(where)
                checks.isEmpty() -> Presence.Unknown(UnknownReason.NO_SERVERS)
                answered.isEmpty() -> Presence.Unknown(UnknownReason.NONE_ANSWERED)
                answered.any { (_, status) -> status.sampleNames.isNotEmpty() || status.playersOnline == 0 } -> Presence.NotSeen
                else -> Presence.Unknown(UnknownReason.LISTS_HIDDEN)
            }
        }
        return result
    }
}

// ---- asking many servers ---------------------------------------------------------------------------------------------------------

/** One saved server as the screen shows it: the last answer (if any) and whether a new question is on its way. */
data class ServerView(val server: SavedServer, val checking: Boolean, val last: PingOutcome?, val lastAtMs: Long?)

/**
 * Asks the saved servers for their status, all at once on [executor], and remembers the last answer of each. A new
 * [refresh] makes older, slower answers irrelevant. The screen calls [views] to draw and is told through [onChange].
 */
class ServerWatcher(
    private val pinger: ServerPinger,
    private val executor: Executor,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private class Entry(val server: SavedServer) {
        var checking = false
        var last: PingOutcome? = null
        var lastAtMs: Long? = null
        var token = 0
    }

    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>()
    private var onChange: (() -> Unit)? = null

    fun setListener(listener: (() -> Unit)?) {
        synchronized(lock) { onChange = listener }
    }

    /** Sets which servers to watch. Answers already known for servers that stay are kept. */
    fun setServers(servers: List<SavedServer>) {
        synchronized(lock) {
            val keep = servers.map { it.key }.toSet()
            entries.keys.retainAll(keep)
            for (server in servers) {
                val existing = entries[server.key]
                if (existing == null) entries[server.key] = Entry(server)
                else if (existing.server != server) {
                    val replacement = Entry(server)
                    replacement.last = existing.last
                    replacement.lastAtMs = existing.lastAtMs
                    entries[server.key] = replacement
                }
            }
            // keep the player's order
            val ordered = LinkedHashMap<String, Entry>()
            servers.forEach { ordered[it.key] = entries[it.key]!! }
            entries.clear()
            entries.putAll(ordered)
        }
        notifyChange()
    }

    /** Asks every server again. */
    fun refresh() {
        val jobs = ArrayList<Pair<Entry, Int>>()
        synchronized(lock) {
            for (entry in entries.values) {
                entry.token++
                entry.checking = true
                jobs.add(entry to entry.token)
            }
        }
        notifyChange()
        for ((entry, token) in jobs) {
            executor.execute {
                val outcome = try {
                    pinger.ping(entry.server.address)
                } catch (e: Exception) {
                    PingOutcome.Offline(PingFailure.BAD_RESPONSE, "The check failed: ${e.javaClass.simpleName}")
                }
                var changed = false
                synchronized(lock) {
                    if (entry.token == token && entries[entry.server.key] === entry) {
                        entry.last = outcome
                        entry.lastAtMs = clock()
                        entry.checking = false
                        changed = true
                    }
                }
                if (changed) notifyChange()
            }
        }
    }

    fun views(): List<ServerView> = synchronized(lock) {
        entries.values.map { ServerView(it.server, it.checking, it.last, it.lastAtMs) }
    }

    /** True while any server has a question on its way. */
    fun isChecking(): Boolean = synchronized(lock) { entries.values.any { it.checking } }

    /** The latest answers as [ServerCheck]s, for [FriendPresence]. */
    fun checks(): List<ServerCheck> = synchronized(lock) {
        entries.values.mapNotNull { entry -> entry.last?.let { ServerCheck(entry.server.name, it) } }
    }

    private fun notifyChange() {
        val target = synchronized(lock) { onChange }
        target?.invoke()
    }
}
