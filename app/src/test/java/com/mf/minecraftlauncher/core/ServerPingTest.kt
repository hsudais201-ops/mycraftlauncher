package com.mf.minecraftlauncher.core

import java.net.ConnectException
import java.net.ServerSocket
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class ServerAddressTest {
    private fun ok(text: String, host: String, port: Int) {
        assertEquals(ServerAddress(host, port), ServerAddress.parse(text))
    }

    @Test fun hostsAndPortsAreRead() {
        ok("play.example.com", "play.example.com", 25565)
        ok("play.example.com:25566", "play.example.com", 25566)
        ok("  localhost  ", "localhost", 25565)
        ok("127.0.0.1:1", "127.0.0.1", 1)
        ok("a.b-c.d9:65535", "a.b-c.d9", 65535)
        ok("[::1]", "::1", 25565)
        ok("[2001:db8::1]:25570", "2001:db8::1", 25570)
        ok("MC.Example.COM", "MC.Example.COM", 25565)
        ok("pasted.example.com\n", "pasted.example.com", 25565)
    }

    @Test fun nonsenseIsRefused() {
        for (text in listOf(
            "", " ", "a b", "play.example.com:", "play.example.com:0", "play.example.com:65536", "play.example.com:-1",
            "play.example.com:12ab", "play.example.com:123456", "a:b:c", "::1", "[::1", "[::1]x", "[::1]:", "[abc]", "[zz::1]",
            ".example.com", "example..com", "example.com.", "-a.com", "a-.com", "a_b.com", "ä.com", "a/b", "http://a.com",
            "a@b.com", "a.com\nb.com", "a".repeat(64) + ".com", "x".repeat(254), "a.com:25565:1", "[]", "[:]", "play.example.com:99999999999", "play.example.com:1:1"
        )) {
            assertNull("accepted <$text>", ServerAddress.parse(text))
        }
    }

    @Test fun displayLeavesOutTheUsualPortAndKeysIgnoreCapitals() {
        assertEquals("play.example.com", ServerAddress("play.example.com", 25565).display)
        assertEquals("play.example.com:1", ServerAddress("play.example.com", 1).display)
        assertEquals("[::1]", ServerAddress("::1", 25565).display)
        assertEquals("[::1]:5", ServerAddress("::1", 5).display)
        assertEquals(ServerAddress("A.B", 1).key, ServerAddress("a.b", 1).key)
        assertNotEquals(ServerAddress("a.b", 1).key, ServerAddress("a.b", 2).key)
        for (text in listOf("play.example.com", "x.org:99", "[::1]:7", "[::1]")) {
            val address = ServerAddress.parse(text)!!
            assertEquals(address, ServerAddress.parse(address.display))
        }
    }
}

class ServerPingTest {
    private lateinit var server: FakeMinecraftServer
    private val quick = TcpServerPinger(connectTimeoutMs = 1_000, totalTimeoutMs = 1_500)

    @Before fun setUp() { server = FakeMinecraftServer() }
    @After fun tearDown() { server.close() }

    private fun address() = ServerAddress("127.0.0.1", server.port)
    private fun ping(pinger: ServerPinger = quick) = pinger.ping(address())
    private fun offline(outcome: PingOutcome): PingOutcome.Offline = outcome as? PingOutcome.Offline ?: fail("expected offline, got $outcome").let { throw AssertionError() }
    private fun online(outcome: PingOutcome): ServerStatus = (outcome as? PingOutcome.Online ?: fail("expected online, got $outcome").let { throw AssertionError() }).status

    @Test fun aHealthyServerAnswersWithEverything() {
        val s = online(ping())
        assertEquals("Paper 1.21.4", s.versionName)
        assertEquals(769, s.protocol)
        assertEquals(7, s.playersOnline)
        assertEquals(100, s.playersMax)
        assertEquals(listOf("Steve", "Alex_2"), s.sampleNames)
        assertEquals("Welcome to the test server", s.motd)
        assertFalse(s.latencyIsEstimate)
        assertTrue(s.latencyMs in 0..1000)
    }

    @Test fun theLauncherIntroducesItselfLikeTheGameDoes() {
        ping()
        val h = server.handshakes.single()
        assertEquals(-1, h.protocol)
        assertEquals("127.0.0.1", h.host)
        assertEquals(server.port, h.port)
        assertEquals("next state: status", 1, h.nextState)
    }

    @Test fun thePingTimeIsTheTimeOfTheAnswer() {
        server.pongDelayMs = 200
        val s = online(ping())
        assertTrue("took ${s.latencyMs} ms", s.latencyMs in 180..1200)
        assertFalse(s.latencyIsEstimate)
    }

    @Test fun thePingTimeDoesNotIncludeTheTimeTheStatusTook() {
        server.statusDelayMs = 600 // a slow status, a quick ping
        val s = online(quick.let { TcpServerPinger(connectTimeoutMs = 1_000, totalTimeoutMs = 3_000) }.ping(address()))
        assertFalse(s.latencyIsEstimate)
        assertTrue("ping took ${s.latencyMs} ms but only the ping packet counts", s.latencyMs < 300)
    }

    @Test fun aServerThatDoesNotAnswerThePingIsStillOnlineWithAnEstimate() {
        server.mode = FakeMinecraftServer.Mode.NO_PONG
        server.statusDelayMs = 100
        val s = online(ping())
        assertTrue(s.latencyIsEstimate)
        assertTrue("estimate is the status time: ${s.latencyMs}", s.latencyMs in 80..1200)
        assertEquals(7, s.playersOnline)
    }

    @Test fun aWrongPingAnswerGivesAnEstimateToo() {
        for (mode in listOf(FakeMinecraftServer.Mode.WRONG_PONG, FakeMinecraftServer.Mode.BAD_PONG_ID)) {
            server.mode = mode
            assertTrue(mode.name, online(ping()).latencyIsEstimate)
        }
    }

    @Test fun aClosedPortIsReportedAsRefused() {
        val closed = ServerSocket(0).use { it.localPort }
        val o = offline(quick.ping(ServerAddress("127.0.0.1", closed)))
        assertEquals(PingFailure.REFUSED, o.reason)
    }

    @Test fun anUnknownNameIsReported() {
        val o = offline(quick.ping(ServerAddress("no-such-host.invalid", 25565)))
        assertEquals(o.detail, PingFailure.UNKNOWN_HOST, o.reason)
        assertTrue(o.detail.contains("no-such-host.invalid"))
    }

    @Test fun theTotalTimeIsEnforcedEvenWhenTheClockJumps() {
        var now = 0L
        val jumpy = TcpServerPinger(connectTimeoutMs = 1_000, totalTimeoutMs = 1_000, nanoTime = { now += 1_500_000_000L; now })
        val o = offline(jumpy.ping(address()))
        assertEquals(o.detail, PingFailure.TIMED_OUT, o.reason)
    }

    @Test fun aServerThatSaysNothingTimesOutInTime() {
        server.mode = FakeMinecraftServer.Mode.SILENT
        val start = System.nanoTime()
        val o = offline(ping())
        val took = (System.nanoTime() - start) / 1_000_000
        assertEquals(PingFailure.TIMED_OUT, o.reason)
        assertTrue("took $took ms", took in 1_000..4_000)
    }

    @Test fun aServerThatDripsBytesCannotHoldTheCheckForever() {
        server.mode = FakeMinecraftServer.Mode.SLOW_DRIP
        val start = System.nanoTime()
        val o = offline(ping())
        val took = (System.nanoTime() - start) / 1_000_000
        assertEquals(PingFailure.TIMED_OUT, o.reason)
        assertTrue("took $took ms", took < 3_500)
    }

    @Test fun aServerThatHangsUpIsReported() {
        server.mode = FakeMinecraftServer.Mode.CLOSE_AFTER_HANDSHAKE
        assertEquals(PingFailure.CLOSED, offline(ping()).reason)
        server.mode = FakeMinecraftServer.Mode.TRUNCATED
        assertEquals(PingFailure.CLOSED, offline(ping()).reason)
    }

    @Test fun answersThatAreNotTheProtocolAreRefused() {
        for (mode in listOf(
            FakeMinecraftServer.Mode.HUGE_LENGTH, FakeMinecraftServer.Mode.ZERO_LENGTH,
            FakeMinecraftServer.Mode.GARBAGE_NUMBER, FakeMinecraftServer.Mode.WRONG_PACKET_ID
        )) {
            server.mode = mode
            val o = offline(ping())
            assertEquals(mode.name, PingFailure.BAD_RESPONSE, o.reason)
        }
    }

    @Test fun aSizeThatCannotBeRightIsSaidSo() {
        for (mode in listOf(FakeMinecraftServer.Mode.HUGE_LENGTH, FakeMinecraftServer.Mode.ZERO_LENGTH)) {
            server.mode = mode
            val o = offline(ping())
            assertEquals(mode.name, PingFailure.BAD_RESPONSE, o.reason)
            assertTrue(o.detail, o.detail.contains("unexpected size"))
        }
    }

    @Test fun aStatusThatIsNotJsonIsRefused() {
        for (json in listOf("not json", "[1,2]", "\"text\"", "", "{")) {
            server.statusJson = json
            assertEquals(json, PingFailure.BAD_RESPONSE, offline(ping()).reason)
        }
    }

    @Test fun aStatusWithMissingPartsStillWorks() {
        server.statusJson = "{}"
        val s = online(ping())
        assertNull(s.versionName); assertNull(s.protocol); assertNull(s.playersOnline); assertNull(s.playersMax)
        assertEquals(emptyList<String>(), s.sampleNames)
        assertEquals("", s.motd)
    }

    @Test fun serversAreAskedOneAfterTheOtherWithoutLeakingConnections() {
        repeat(5) { online(ping()) }
        assertEquals(5, server.connections.get())
    }

    @Test fun theFavouriteIconOfALargeStatusIsNotAProblem() {
        val big = "data:image/png;base64," + "A".repeat(100_000)
        server.statusJson = """{"version":{"name":"x","protocol":1},"players":{"max":1,"online":0},"description":"d","favicon":"$big"}"""
        assertEquals("x", online(ping()).versionName)
    }

    @Test fun aStatusBiggerThanTheLimitIsRefused() {
        server.statusJson = """{"description":"${"A".repeat(600_000)}"}"""
        assertEquals(PingFailure.BAD_RESPONSE, offline(ping()).reason)
    }
}

class StatusParsingTest {
    private fun parse(json: String) = TcpServerPinger.parseStatus(json, 5)

    @Test fun theMessageOfTheDayInAllItsForms() {
        assertEquals("Plain text", parse("""{"description":"Plain text"}""").motd)
        assertEquals("Object text", parse("""{"description":{"text":"Object text"}}""").motd)
        assertEquals("Hello big world", parse("""{"description":{"text":"Hello ","extra":[{"text":"big "},"world"]}}""").motd)
        assertEquals("Colourful", parse("""{"description":"§aColour§lful"}""").motd)
        assertEquals("two lines here", parse("""{"description":"two lines\nhere"}""").motd)
        assertEquals("", parse("""{"description":5}""").motd.let { if (it == "5") "" else it })
        assertEquals("", parse("""{"description":[]}""").motd)
        assertEquals("", parse("""{"description":null}""").motd)
    }

    @Test fun aHostileMessageOfTheDayIsCut() {
        var nest = "\"deep\""
        repeat(50) { nest = """{"text":"x","extra":[$nest]}""" }
        assertTrue(parse("""{"description":$nest}""").motd.length <= 200)
        assertEquals(200, parse("""{"description":"${"a".repeat(5000)}"}""").motd.length)
    }

    @Test fun playerNumbersAreOnlyTakenWhenSensible() {
        assertEquals(5, parse("""{"players":{"online":5,"max":10}}""").playersOnline)
        assertNull(parse("""{"players":{"online":-1,"max":-5}}""").playersOnline)
        assertNull(parse("""{"players":{"online":-1,"max":-5}}""").playersMax)
        assertNull(parse("""{"players":{"online":"5","max":10.5}}""").playersOnline)
        assertNull(parse("""{"players":{"online":99999999999}}""").playersOnline)
        assertNull(parse("""{"players":[]}""").playersOnline)
        assertEquals(0, parse("""{"players":{"online":0,"max":0}}""").playersMax)
    }

    @Test fun theListOfNamesIsCleanedAndLimited() {
        val names = (1..300).joinToString(",") { """{"name":"P$it"}""" }
        assertEquals(100, parse("""{"players":{"sample":[$names]}}""").sampleNames.size)
        val s = parse("""{"players":{"sample":[{"name":"Steve"},{"name":"Steve"},{"name":""},{"name":"   "},5,"x",null,{"id":"no name"},{"name":"§cRed"},{"name":"${"n".repeat(100)}"}]}}""")
        assertEquals(listOf("Steve", "Red", "n".repeat(40)), s.sampleNames)
        assertEquals(emptyList<String>(), parse("""{"players":{"sample":"nope"}}""").sampleNames)
    }

    @Test fun theVersionIsCleanedToo() {
        assertEquals("Spigot 1.8", parse("""{"version":{"name":"§aSpigot 1.8","protocol":47}}""").versionName)
        assertEquals(60, parse("""{"version":{"name":"${"v".repeat(200)}"}}""").versionName!!.length)
        assertNull(parse("""{"version":{"name":"   "}}""").versionName)
        assertEquals(-1, parse("""{"version":{"protocol":-1}}""").protocol)
        assertNull(parse("""{"version":{"protocol":-2}}""").protocol)
        assertNull(parse("""{"version":"1.8"}""").versionName)
    }

    @Test fun connectionProblemsAreToldApart() {
        assertEquals(PingFailure.REFUSED, TcpServerPinger.connectFailure(ConnectException("Connection refused")).reason)
        assertEquals(PingFailure.REFUSED, TcpServerPinger.connectFailure(ConnectException("failed to connect: ECONNREFUSED (Connection REFUSED)")).reason)
        val unreachable = TcpServerPinger.connectFailure(ConnectException("Network is unreachable"))
        assertEquals(PingFailure.UNREACHABLE, unreachable.reason)
        assertTrue(unreachable.detail, unreachable.detail.contains("Network is unreachable"))
        assertEquals(PingFailure.UNREACHABLE, TcpServerPinger.connectFailure(ConnectException()).reason)
    }

    @Test fun theLatencyIsNeverNegative() {
        assertEquals(0, TcpServerPinger.parseStatus("{}", -7).latencyMs)
    }
}
