package com.mf.minecraftlauncher.core

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * A Minecraft server's status port, on this machine, speaking the real "Server List Ping" protocol over a real TCP
 * socket. [Mode] makes it behave well or badly in the ways real servers do.
 */
class FakeMinecraftServer(@Volatile var mode: Mode = Mode.NORMAL, @Volatile var statusJson: String = DEFAULT_JSON) : AutoCloseable {
    enum class Mode {
        NORMAL, WRONG_PONG, NO_PONG, SILENT, CLOSE_AFTER_HANDSHAKE, HUGE_LENGTH, ZERO_LENGTH, GARBAGE_NUMBER,
        SLOW_DRIP, TRUNCATED, WRONG_PACKET_ID, BAD_PONG_ID
    }

    data class Handshake(val protocol: Int, val host: String, val port: Int, val nextState: Int)

    private val socket = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = socket.localPort
    val handshakes = CopyOnWriteArrayList<Handshake>()
    val connections = AtomicInteger()
    @Volatile var pongDelayMs = 0L
    @Volatile var statusDelayMs = 0L
    private val clients = CopyOnWriteArrayList<Socket>()
    private val acceptor = Thread({
        while (!socket.isClosed) {
            val client = try { socket.accept() } catch (e: IOException) { break }
            clients.add(client)
            connections.incrementAndGet()
            Thread({ serve(client) }, "fake-mc-client").apply { isDaemon = true }.start()
        }
    }, "fake-mc-accept").apply { isDaemon = true }

    init { acceptor.start() }

    private fun serve(client: Socket) {
        try {
            val input = DataInputStream(client.getInputStream().buffered())
            val output = DataOutputStream(client.getOutputStream().buffered())
            val handshake = readPacket(input)
            val h = DataInputStream(handshake.inputStream())
            h.getVarInt() // packet id
            handshakes.add(Handshake(h.getVarInt(), h.getMcString(), h.readUnsignedShort(), h.getVarInt()))
            when (mode) {
                Mode.SILENT -> { Thread.sleep(30_000); return }
                Mode.CLOSE_AFTER_HANDSHAKE -> return
                else -> {}
            }
            readPacket(input) // status request
            if (statusDelayMs > 0) Thread.sleep(statusDelayMs)
            when (mode) {
                Mode.HUGE_LENGTH -> { output.putVarInt(100_000_000); output.flush(); Thread.sleep(2_000); return }
                Mode.ZERO_LENGTH -> { output.putVarInt(0); output.flush(); Thread.sleep(2_000); return }
                Mode.GARBAGE_NUMBER -> { repeat(10) { output.writeByte(0xFF) }; output.flush(); Thread.sleep(2_000); return }
                Mode.TRUNCATED -> { output.putVarInt(50); output.write(ByteArray(10) { 1 }); output.flush(); return }
                Mode.WRONG_PACKET_ID -> { writePacket(output, 0x05) { putMcString(statusJson) }; output.flush(); Thread.sleep(2_000); return }
                Mode.SLOW_DRIP -> {
                    val bytes = packet(0x00) { putMcString(statusJson) }
                    for (b in bytes) { output.write(b.toInt()); output.flush(); Thread.sleep(300) }
                    return
                }
                else -> {}
            }
            writePacket(output, 0x00) { putMcString(statusJson) }
            output.flush()
            if (mode == Mode.NO_PONG) { Thread.sleep(30_000); return }
            val ping = DataInputStream(readPacket(input).inputStream())
            ping.getVarInt()
            val token = ping.readLong()
            if (pongDelayMs > 0) Thread.sleep(pongDelayMs)
            when (mode) {
                Mode.WRONG_PONG -> writePacket(output, 0x01) { writeLong(token + 1) }
                Mode.BAD_PONG_ID -> writePacket(output, 0x07) { writeLong(token) }
                else -> writePacket(output, 0x01) { writeLong(token) }
            }
            output.flush()
        } catch (e: EOFException) {
        } catch (e: IOException) {
        } catch (e: InterruptedException) {
        } finally {
            try { client.close() } catch (e: IOException) { }
        }
    }

    override fun close() {
        try { socket.close() } catch (e: IOException) { }
        clients.forEach { try { it.close() } catch (e: IOException) { } }
    }

    companion object {
        const val DEFAULT_JSON = """{"version":{"name":"Paper 1.21.4","protocol":769},"players":{"max":100,"online":7,"sample":[{"name":"Steve","id":"00000000-0000-0000-0000-000000000001"},{"name":"Alex_2","id":"00000000-0000-0000-0000-000000000002"}]},"description":{"text":"Welcome to the test server"},"favicon":"data:image/png;base64,AAAA"}"""

        fun json(online: Int?, max: Int?, vararg names: String, motd: String = "A server", version: String = "1.21.4"): String {
            val sample = names.joinToString(",") { """{"name":"$it","id":"00000000-0000-0000-0000-000000000000"}""" }
            val players = buildString {
                append("{")
                val parts = ArrayList<String>()
                if (max != null) parts.add("\"max\":$max")
                if (online != null) parts.add("\"online\":$online")
                if (names.isNotEmpty()) parts.add("\"sample\":[$sample]")
                append(parts.joinToString(","))
                append("}")
            }
            return """{"version":{"name":"$version","protocol":769},"players":$players,"description":"$motd"}"""
        }

        private fun readPacket(input: DataInputStream): ByteArray {
            val length = input.getVarInt()
            val bytes = ByteArray(length)
            input.readFully(bytes)
            return bytes
        }

        private fun packet(id: Int, body: DataOutputStream.() -> Unit): ByteArray {
            val inner = ByteArrayOutputStream()
            val o = DataOutputStream(inner)
            o.putVarInt(id); o.body(); o.flush()
            val out = ByteArrayOutputStream()
            val w = DataOutputStream(out)
            w.putVarInt(inner.size()); w.write(inner.toByteArray()); w.flush()
            return out.toByteArray()
        }

        private fun writePacket(output: DataOutputStream, id: Int, body: DataOutputStream.() -> Unit) = output.write(packet(id, body))
    }
}

fun DataOutputStream.putVarInt(value: Int) {
    var v = value
    while (v and 0x7F.inv() != 0) { writeByte((v and 0x7F) or 0x80); v = v ushr 7 }
    writeByte(v)
}

fun DataOutputStream.putMcString(text: String) {
    val bytes = text.toByteArray(Charsets.UTF_8)
    putVarInt(bytes.size); write(bytes)
}

fun DataInputStream.getVarInt(): Int {
    var result = 0
    for (i in 0 until 5) {
        val b = read()
        if (b < 0) throw EOFException()
        result = result or ((b and 0x7F) shl (7 * i))
        if (b and 0x80 == 0) return result
    }
    throw IOException("VarInt too long")
}

fun DataInputStream.getMcString(): String {
    val length = getVarInt()
    val bytes = ByteArray(length)
    readFully(bytes)
    return String(bytes, Charsets.UTF_8)
}
