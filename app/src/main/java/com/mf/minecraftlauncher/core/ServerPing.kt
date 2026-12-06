package com.mf.minecraftlauncher.core

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** The server answered, but not the way the status protocol says. */
internal class BadServerResponse(message: String) : IOException(message)

/** Where a Minecraft server listens. [host] is a name or an IP address (IPv6 without brackets). */
data class ServerAddress(val host: String, val port: Int) {
    /** What is shown and what the player can type again: the port is left out when it is the usual one. */
    val display: String
        get() {
            val shown = if (host.contains(':')) "[$host]" else host
            return if (port == DEFAULT_PORT) shown else "$shown:$port"
        }

    /** The same server always has the same key, whatever its capitalisation. */
    val key: String get() = "${host.lowercase()}:$port"

    companion object {
        const val DEFAULT_PORT = 25565
        private val LABEL = Regex("^[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?$")
        private val IPV6 = Regex("^[0-9A-Fa-f:.]{2,45}$")

        /** Reads `host`, `host:port`, `[ipv6]` or `[ipv6]:port`. Null when it is none of these. */
        fun parse(text: String): ServerAddress? {
            val input = text.trim()
            if (input.isEmpty() || input.length > 260 || input.any { it.isWhitespace() || it.isISOControl() }) return null
            val host: String
            val portText: String?
            if (input.startsWith("[")) {
                val close = input.indexOf(']')
                if (close < 0) return null
                host = input.substring(1, close)
                val rest = input.substring(close + 1)
                if (rest.isEmpty()) portText = null
                else if (rest.startsWith(":")) portText = rest.substring(1)
                else return null
                if (!host.contains(':') || !IPV6.matches(host)) return null
            } else {
                val colons = input.count { it == ':' }
                if (colons > 1) return null
                if (colons == 1) {
                    host = input.substringBefore(':')
                    portText = input.substringAfter(':')
                } else {
                    host = input
                    portText = null
                }
                if (!isHostName(host)) return null
            }
            val port = if (portText == null) {
                DEFAULT_PORT
            } else {
                if (portText.isEmpty() || portText.length > 5 || !portText.all { it in '0'..'9' }) return null
                portText.toInt()
            }
            if (port !in 1..65535) return null
            return ServerAddress(host, port)
        }

        private fun isHostName(host: String): Boolean {
            if (host.isEmpty() || host.length > 253) return false
            return host.split('.').all { LABEL.matches(it) }
        }
    }
}

/** What a server said about itself. */
data class ServerStatus(
    val versionName: String?,
    val protocol: Int?,
    val playersOnline: Int?,
    val playersMax: Int?,
    /** The names the server lists as players (at most a part of them; many servers list none). */
    val sampleNames: List<String>,
    val motd: String,
    /** The time one ping packet took there and back, in milliseconds. */
    val latencyMs: Long,
    /** True when the server did not answer the ping packet, so [latencyMs] is the time of the status request instead. */
    val latencyIsEstimate: Boolean = false
)

enum class PingFailure { UNKNOWN_HOST, REFUSED, TIMED_OUT, UNREACHABLE, CLOSED, BAD_RESPONSE }

sealed class PingOutcome {
    data class Online(val status: ServerStatus) : PingOutcome()
    data class Offline(val reason: PingFailure, val detail: String) : PingOutcome()
}

fun interface ServerPinger {
    /** Asks the server for its status. Blocks; never call it on the screen's thread. Never throws. */
    fun ping(address: ServerAddress): PingOutcome
}

/**
 * Asks a Minecraft Java server for its status the way the game's server list does ("Server List Ping", Minecraft 1.7
 * and newer): a handshake, a status request, and a ping whose answer gives the time there and back.
 * It reads at most [maxResponseBytes] and gives up after [totalTimeoutMs] in all, however slowly a server answers.
 */
class TcpServerPinger(
    private val connectTimeoutMs: Int = 4_000,
    private val totalTimeoutMs: Int = 8_000,
    private val maxResponseBytes: Int = 512 * 1024,
    private val nanoTime: () -> Long = { System.nanoTime() }
) : ServerPinger {
    override fun ping(address: ServerAddress): PingOutcome {
        val startedAt = nanoTime()
        val socket = Socket()
        try {
            val target = InetSocketAddress(address.host, address.port)
            if (target.isUnresolved) return PingOutcome.Offline(PingFailure.UNKNOWN_HOST, "The address ${address.display} was not found")
            socket.tcpNoDelay = true
            socket.connect(target, connectTimeoutMs)
            val input = DataInputStream(socket.getInputStream().buffered())
            val output = DataOutputStream(socket.getOutputStream().buffered())

            fun remainingMs(): Int {
                val left = totalTimeoutMs - (nanoTime() - startedAt) / 1_000_000
                if (left <= 0) throw SocketTimeoutException("The server answered too slowly")
                return left.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            }

            // handshake (next state: status) and status request
            output.writePacket(0x00) {
                writeVarInt(-1)
                writeMcString(address.host)
                writeShort(address.port)
                writeVarInt(1)
            }
            output.writePacket(0x00) { }
            val requestSentAt = nanoTime()
            output.flush()

            socket.soTimeout = remainingMs()
            val statusPacket = readPacket(input, ::remainingMs, socket)
            val statusMs = (nanoTime() - requestSentAt) / 1_000_000
            val cursor = Cursor(statusPacket)
            if (cursor.varInt() != 0x00) throw BadServerResponse("The server did not answer the status request")
            val json = cursor.string(maxResponseBytes)
            // parsed before the ping, so a status that is not understood is reported as it is
            val status = parseStatus(json, statusMs)

            // ping: the answer carries the same number back. Some servers and proxies do not answer it; the status
            // they gave is still true, so then the time of the status request stands in, and it is marked as such.
            val measured = try {
                val token = nanoTime() xor 0x5DEECE66DL
                val sentAt = nanoTime()
                output.writePacket(0x01) { writeLong(token) }
                output.flush()
                socket.soTimeout = remainingMs()
                val pong = Cursor(readPacket(input, ::remainingMs, socket))
                val latency = (nanoTime() - sentAt) / 1_000_000
                if (pong.varInt() != 0x01 || pong.long() != token) null else latency
            } catch (e: IOException) {
                null
            }
            return PingOutcome.Online(
                if (measured != null) status.copy(latencyMs = measured.coerceAtLeast(0), latencyIsEstimate = false)
                else status.copy(latencyIsEstimate = true)
            )
        } catch (e: UnknownHostException) {
            return PingOutcome.Offline(PingFailure.UNKNOWN_HOST, "The address ${address.display} was not found")
        } catch (e: SocketTimeoutException) {
            return PingOutcome.Offline(PingFailure.TIMED_OUT, "No answer in time")
        } catch (e: ConnectException) {
            return connectFailure(e)
        } catch (e: NoRouteToHostException) {
            return PingOutcome.Offline(PingFailure.UNREACHABLE, "No route to the server")
        } catch (e: EOFException) {
            return PingOutcome.Offline(PingFailure.CLOSED, "The server closed the connection")
        } catch (e: BadServerResponse) {
            return PingOutcome.Offline(PingFailure.BAD_RESPONSE, e.message ?: "The answer was not understood")
        } catch (e: SocketException) {
            return PingOutcome.Offline(PingFailure.CLOSED, "The connection was lost: ${SafePaths.printable(e.message ?: "")}")
        } catch (e: IOException) {
            return PingOutcome.Offline(PingFailure.BAD_RESPONSE, "Network problem: ${SafePaths.printable(e.message ?: "")}")
        } catch (e: RuntimeException) {
            return PingOutcome.Offline(PingFailure.BAD_RESPONSE, "The answer was not understood")
        } finally {
            try {
                socket.close()
            } catch (ignored: IOException) {
            }
        }
    }

    private fun readPacket(input: DataInputStream, remainingMs: () -> Int, socket: Socket): ByteArray {
        val length = readVarInt(input, remainingMs, socket)
        if (length <= 0 || length > maxResponseBytes) throw BadServerResponse("The server sent an answer of an unexpected size")
        val bytes = ByteArray(length)
        var read = 0
        while (read < length) {
            socket.soTimeout = remainingMs()
            val n = input.read(bytes, read, length - read)
            if (n < 0) throw EOFException()
            read += n
        }
        return bytes
    }

    private fun readVarInt(input: DataInputStream, remainingMs: () -> Int, socket: Socket): Int {
        var result = 0
        for (i in 0 until 5) {
            socket.soTimeout = remainingMs()
            val b = input.read()
            if (b < 0) throw EOFException()
            result = result or ((b and 0x7F) shl (7 * i))
            if (b and 0x80 == 0) return result
        }
        throw BadServerResponse("The server sent a number that is too long")
    }

    companion object {
        /** A connection that could not be made: "refused" when the machine answered that nothing listens there, else unreachable. */
        internal fun connectFailure(e: ConnectException): PingOutcome.Offline {
            val refused = e.message?.contains("refused", ignoreCase = true) == true
            return if (refused) PingOutcome.Offline(PingFailure.REFUSED, "The server refused the connection")
            else PingOutcome.Offline(PingFailure.UNREACHABLE, "Could not connect: ${SafePaths.printable(e.message ?: "")}")
        }

        /** Turns the JSON a server sends as its status into [ServerStatus]; anything it leaves out stays null. */
        internal fun parseStatus(json: String, latencyMs: Long): ServerStatus {
            val root: JsonObject = try {
                val element = JsonParser.parseString(json)
                if (!element.isJsonObject) throw BadServerResponse("The status is not a JSON object")
                element.asJsonObject
            } catch (e: BadServerResponse) {
                throw e
            } catch (e: Exception) {
                throw BadServerResponse("The status is not valid JSON")
            }
            val version = root.obj("version")
            val players = root.obj("players")
            val names = ArrayList<String>()
            players?.array("sample")?.let { sample ->
                for (item in sample) {
                    if (names.size >= MAX_SAMPLE) break
                    if (!item.isJsonObject) continue
                    val name = plain(item.asJsonObject.string("name"), 40) ?: continue
                    if (name !in names) names.add(name)
                }
            }
            return ServerStatus(
                versionName = plain(version?.string("name"), 60),
                protocol = version?.long("protocol")?.takeIf { it in -1..Int.MAX_VALUE }?.toInt(),
                playersOnline = players?.long("online")?.takeIf { it in 0..MAX_PLAYERS }?.toInt(),
                playersMax = players?.long("max")?.takeIf { it in 0..MAX_PLAYERS }?.toInt(),
                sampleNames = names,
                motd = motdText(root.get("description")),
                latencyMs = latencyMs.coerceAtLeast(0)
            )
        }

        private const val MAX_SAMPLE = 100
        private const val MAX_PLAYERS = 10_000_000L

        /** [text] without colour codes and control characters, or null when nothing is left. */
        internal fun plain(text: String?, max: Int): String? {
            if (text == null) return null
            val clean = stripFormatting(text).trim()
            return if (clean.isEmpty()) null else clean.take(max)
        }

        /** Takes out `§x` colour/format codes and turns line breaks and other control characters into spaces. */
        internal fun stripFormatting(text: String): String {
            val out = StringBuilder()
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (c == '§') {
                    i += 2
                    continue
                }
                out.append(if (c.isISOControl()) ' ' else c)
                i++
            }
            return out.toString().replace(Regex(" {2,}"), " ")
        }

        /** A server's description is a text or a nested "chat component"; this flattens it to plain text. */
        internal fun motdText(element: JsonElement?): String {
            val out = StringBuilder()
            collect(element, out, 0)
            return plain(out.toString(), 200) ?: ""
        }

        private fun collect(element: JsonElement?, out: StringBuilder, depth: Int) {
            if (element == null || depth > 8 || out.length > 1000) return
            when {
                element.isJsonPrimitive -> out.append(element.asString)
                element.isJsonArray -> element.asJsonArray.forEach { collect(it, out, depth + 1) }
                element.isJsonObject -> {
                    val o = element.asJsonObject
                    o.string("text")?.let { out.append(it) }
                    collect(o.get("extra"), out, depth + 1)
                }
            }
        }
    }
}

// ---- packet writing and reading helpers ----------------------------------------------------------------------------------------

private fun DataOutputStream.writeVarInt(value: Int) {
    var v = value
    while (v and 0x7F.inv() != 0) {
        writeByte((v and 0x7F) or 0x80)
        v = v ushr 7
    }
    writeByte(v)
}

private fun DataOutputStream.writeMcString(text: String) {
    val bytes = text.toByteArray(Charsets.UTF_8)
    writeVarInt(bytes.size)
    write(bytes)
}

/** Writes one packet: its length, then [id] and whatever [body] writes. */
private fun DataOutputStream.writePacket(id: Int, body: DataOutputStream.() -> Unit) {
    val buffer = ByteArrayOutputStream()
    val inner = DataOutputStream(buffer)
    inner.writeVarInt(id)
    inner.body()
    inner.flush()
    writeVarInt(buffer.size())
    write(buffer.toByteArray())
}

/** Reads the fields of one packet's bytes. */
private class Cursor(private val bytes: ByteArray) {
    private var pos = 0

    fun varInt(): Int {
        var result = 0
        for (i in 0 until 5) {
            if (pos >= bytes.size) throw BadServerResponse("The packet ends too early")
            val b = bytes[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F) shl (7 * i))
            if (b and 0x80 == 0) return result
        }
        throw BadServerResponse("A number in the packet is too long")
    }

    fun long(): Long {
        if (bytes.size - pos < 8) throw BadServerResponse("The packet ends too early")
        var v = 0L
        repeat(8) { v = (v shl 8) or (bytes[pos++].toLong() and 0xFF) }
        return v
    }

    fun string(maxBytes: Int): String {
        val length = varInt()
        if (length < 0 || length > maxBytes || length > bytes.size - pos) throw BadServerResponse("A text in the packet has the wrong length")
        val text = String(bytes, pos, length, Charsets.UTF_8)
        pos += length
        return text
    }
}
