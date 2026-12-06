package com.mf.minecraftlauncher.core

import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.util.ArrayDeque
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

private fun tempDir(): File = Files.createTempDirectory("feature-data").toFile()

private fun status(online: Int?, vararg names: String) =
    ServerStatus("1.21", 769, online, 20, names.toList(), "", 12)

private fun up(online: Int?, vararg names: String): PingOutcome = PingOutcome.Online(status(online, *names))
private fun down(reason: PingFailure = PingFailure.REFUSED): PingOutcome = PingOutcome.Offline(reason, "no answer")

class SavedServersTest {
    private lateinit var dir: File
    private lateinit var file: File

    @Before fun setUp() { dir = tempDir(); file = File(dir, "data/servers.json") }
    @After fun tearDown() { dir.deleteRecursively() }

    @Test fun startsEmpty() {
        assertEquals(emptyList<SavedServer>(), SavedServers(file).list())
        assertFalse("reading must not create files", file.exists())
    }

    @Test fun savedServersAreThereAfterARestart() {
        val first = SavedServers(file)
        first.add("Hypixel", "mc.hypixel.net")
        first.add("Mine", "192.168.1.5:25570")
        val after = SavedServers(file).list()
        assertEquals(listOf("Hypixel", "Mine"), after.map { it.name })
        assertEquals(ServerAddress("mc.hypixel.net", 25565), after[0].address)
        assertEquals(ServerAddress("192.168.1.5", 25570), after[1].address)
        assertFalse("no temp file left", File(file.path + ".tmp").exists())
    }

    @Test fun aBlankNameBecomesTheAddress() {
        val saved = SavedServers(file).add("   ", "play.example.com:25566")
        assertEquals("play.example.com:25566", saved.name)
        assertEquals("  Spaced  ".trim(), SavedServers(file).add("  Spaced  ", "other.example.com").name)
    }

    @Test fun badInputIsExplained() {
        val servers = SavedServers(file)
        assertTrue(runCatching { servers.add("x", "not a server") }.exceptionOrNull()!!.message!!.contains("not valid"))
        assertTrue(runCatching { servers.add("x".repeat(33), "a.example.com") }.exceptionOrNull()!!.message!!.contains("32"))
        assertTrue(runCatching { servers.add("two\nlines", "a.example.com") }.exceptionOrNull()!!.message!!.contains("line breaks"))
        assertEquals(emptyList<SavedServer>(), servers.list())
        assertFalse(file.exists())
    }

    @Test fun theSameServerIsNotAddedTwice() {
        val servers = SavedServers(file)
        servers.add("A", "Play.Example.com")
        assertTrue(runCatching { servers.add("B", "play.example.com:25565") }.exceptionOrNull()!!.message!!.contains("already"))
        servers.add("C", "play.example.com:25566")
        assertEquals(2, servers.list().size)
    }

    @Test fun thereIsALimit() {
        val servers = SavedServers(file)
        repeat(SavedServers.MAX_SERVERS) { servers.add("s$it", "host$it.example.com") }
        val e = runCatching { servers.add("one more", "extra.example.com") }.exceptionOrNull()
        assertTrue(e is FeatureException && e.message!!.contains("30"))
        assertEquals(SavedServers.MAX_SERVERS, SavedServers(file).list().size)
    }

    @Test fun removingByKey() {
        val servers = SavedServers(file)
        val a = servers.add("A", "a.example.com")
        val b = servers.add("B", "b.example.com")
        assertTrue(servers.remove(a.key))
        assertFalse(servers.remove(a.key))
        assertFalse(servers.remove("nothing"))
        assertEquals(listOf(b), SavedServers(file).list())
        assertTrue(servers.remove(b.key))
        assertEquals(emptyList<SavedServer>(), SavedServers(file).list())
    }

    @Test fun aDamagedFileIsKeptAsideNotDeleted() {
        file.parentFile.mkdirs()
        file.writeText("{ this is not json")
        val servers = SavedServers(file)
        assertEquals(emptyList<SavedServer>(), servers.list())
        assertTrue(File(file.path + ".broken").isFile)
        assertEquals("{ this is not json", File(file.path + ".broken").readText())
        servers.add("New", "new.example.com")
        assertEquals(1, SavedServers(file).list().size)
    }

    @Test fun aHandEditedFileIsCleaned() {
        file.parentFile.mkdirs()
        file.writeText(
            """{"schema":1,"servers":[
                {"name":"Good","host":"good.example.com","port":25565},
                {"name":"Dup","host":"GOOD.example.com","port":25565},
                {"name":"NoPort","host":"a.example.com"},
                {"name":"BadPort","host":"b.example.com","port":70000},
                {"name":"ZeroPort","host":"c.example.com","port":0},
                {"name":"WrapsAround","host":"wrap.example.com","port":4294967297},
                {"name":"BadHost","host":"not a host","port":25565},
                {"name":"NoHost","port":25565},
                "text", 5, null, [],
                {"name":"","host":"blank.example.com","port":25566},
                {"name":"${"n".repeat(50)}","host":"long.example.com","port":25565}
            ]}"""
        )
        val list = SavedServers(file).list()
        assertEquals(listOf("Good", "blank.example.com:25566", "long.example.com"), list.map { it.name })
        assertTrue("a damaged entry is not a damaged file", !File(file.path + ".broken").exists())
    }

    @Test fun aFileWithTooManyServersIsCut() {
        file.parentFile.mkdirs()
        val items = (1..80).joinToString(",") { """{"name":"s$it","host":"h$it.example.com","port":25565}""" }
        file.writeText("""{"servers":[$items]}""")
        assertEquals(SavedServers.MAX_SERVERS, SavedServers(file).list().size)
    }

    @Test fun anAbsurdlyBigFileIsNotRead() {
        file.parentFile.mkdirs()
        file.writeText("""{"servers":[{"name":"A","host":"a.example.com","port":25565}],"junk":"${"x".repeat(300_000)}"}""")
        assertEquals("a file this big is not what the launcher wrote", emptyList<SavedServer>(), SavedServers(file).list())
        assertTrue("big file left alone", file.length() > 256 * 1024)
    }

    @Test fun aFolderThatCannotBeWrittenGivesAClearError() {
        File(dir, "data").writeText("I am a file, not a folder")
        val e = runCatching { SavedServers(file).add("A", "a.example.com") }.exceptionOrNull()
        assertTrue("got $e", e is FeatureException && e.message!!.startsWith("Could not save the list"))
    }
}

class FriendListTest {
    private lateinit var dir: File
    private lateinit var file: File

    @Before fun setUp() { dir = tempDir(); file = File(dir, "data/friends.json") }
    @After fun tearDown() { dir.deleteRecursively() }

    @Test fun friendsAreSortedAndSurviveARestart() {
        val friends = FriendList(file)
        friends.add("zed_1"); friends.add("Alex"); friends.add("bob_2")
        assertEquals(listOf("Alex", "bob_2", "zed_1"), FriendList(file).list())
    }

    @Test fun namesAreCheckedLikeTheGameDoes() {
        val friends = FriendList(file)
        for (bad in listOf("", "ab", "a".repeat(17), "has space", "dash-ed", "dot.ted", "ünï", "a\nb", "名前名前名")) {
            val e = runCatching { friends.add(bad) }.exceptionOrNull()
            assertTrue("accepted <$bad>", e is FeatureException && e.message!!.contains("3 to 16"))
        }
        assertEquals("abc", friends.add("  abc  "))
        assertEquals("a".repeat(16), friends.add("a".repeat(16)))
        assertEquals(2, friends.list().size)
    }

    @Test fun capitalsDoNotMakeANewFriend() {
        val friends = FriendList(file)
        friends.add("Steve")
        assertTrue(runCatching { friends.add("sTEVE") }.exceptionOrNull()!!.message!!.contains("already"))
        assertEquals(listOf("Steve"), friends.list())
    }

    @Test fun thereIsALimit() {
        val friends = FriendList(file)
        repeat(FriendList.MAX_FRIENDS) { friends.add("friend%03d".format(it)) }
        assertTrue(runCatching { friends.add("onemore") }.exceptionOrNull()!!.message!!.contains("200"))
        assertEquals(FriendList.MAX_FRIENDS, FriendList(file).list().size)
    }

    @Test fun removingIgnoresCapitalsAndPersists() {
        val friends = FriendList(file)
        friends.add("Steve"); friends.add("Alex")
        assertTrue(friends.remove("STEVE"))
        assertFalse(friends.remove("Steve"))
        assertEquals(listOf("Alex"), FriendList(file).list())
    }

    @Test fun aDamagedFileIsKeptAside() {
        file.parentFile.mkdirs()
        file.writeText("[[[")
        assertEquals(emptyList<String>(), FriendList(file).list())
        assertEquals("[[[", File(file.path + ".broken").readText())
        assertEquals("Steve", FriendList(file).add("Steve"))
    }

    @Test fun aHandEditedFileIsCleaned() {
        file.parentFile.mkdirs()
        file.writeText("""{"friends":["Steve","steve","x",5,null,{"a":1},"bad name","Alex_9",""]}""")
        assertEquals(listOf("Alex_9", "Steve"), FriendList(file).list())
    }
}

class FriendPresenceTest {
    private fun check(name: String, outcome: PingOutcome) = ServerCheck(name, outcome)

    @Test fun aFriendInAPlayerListIsSeenOnThatServer() {
        val r = FriendPresence.compute(listOf("Steve", "Alex"), listOf(check("Home", up(2, "steve", "Bob")), check("Far", up(1, "Alex"))))
        assertEquals(Presence.Seen(listOf("Home")), r["Steve"])
        assertEquals(Presence.Seen(listOf("Far")), r["Alex"])
    }

    @Test fun aFriendOnTwoServersIsSeenOnBoth() {
        val r = FriendPresence.compute(listOf("Steve"), listOf(check("A", up(1, "Steve")), check("B", down()), check("C", up(3, "STEVE", "x"))))
        assertEquals(Presence.Seen(listOf("A", "C")), r["Steve"])
    }

    @Test fun noServersMeansUnknownBecauseThereIsNowhereToLook() {
        val r = FriendPresence.compute(listOf("Steve"), emptyList())
        assertEquals(Presence.Unknown(UnknownReason.NO_SERVERS), r["Steve"])
    }

    @Test fun serversThatDoNotAnswerMeanUnknown() {
        val r = FriendPresence.compute(listOf("Steve"), listOf(check("A", down()), check("B", down(PingFailure.TIMED_OUT))))
        assertEquals(Presence.Unknown(UnknownReason.NONE_ANSWERED), r["Steve"])
    }

    @Test fun anEmptyServerOrAListWithoutTheFriendMeansNotSeen() {
        assertEquals(Presence.NotSeen, FriendPresence.compute(listOf("Steve"), listOf(check("A", up(0))))["Steve"])
        assertEquals(Presence.NotSeen, FriendPresence.compute(listOf("Steve"), listOf(check("A", up(5, "Bob", "Eve"))))["Steve"])
    }

    @Test fun aServerThatHidesItsPlayersProvesNothing() {
        // 5 online, no names given: the friend may be one of them
        assertEquals(Presence.Unknown(UnknownReason.LISTS_HIDDEN), FriendPresence.compute(listOf("Steve"), listOf(check("A", up(5))))["Steve"])
        assertEquals(Presence.Unknown(UnknownReason.LISTS_HIDDEN), FriendPresence.compute(listOf("Steve"), listOf(check("A", up(null))))["Steve"])
    }

    @Test fun oneUsefulListIsEnoughToSayNotSeen() {
        val r = FriendPresence.compute(listOf("Steve"), listOf(check("Hidden", up(9)), check("Open", up(1, "Bob")), check("Off", down())))
        assertEquals(Presence.NotSeen, r["Steve"])
    }

    @Test fun everyFriendGetsAnAnswerInOrder() {
        val r = FriendPresence.compute(listOf("c_c", "a_a", "b_b"), listOf(check("A", up(0))))
        assertEquals(listOf("c_c", "a_a", "b_b"), r.keys.toList())
        assertTrue(r.values.all { it == Presence.NotSeen })
        assertEquals(emptyMap<String, Presence>(), FriendPresence.compute(emptyList(), listOf(check("A", up(0)))))
    }
}

private class QueueExecutor : Executor {
    private val tasks = ArrayDeque<Runnable>()
    override fun execute(command: Runnable) { tasks.add(command) }
    fun pending() = tasks.size
    fun runNext() { tasks.poll()!!.run() }
    fun runAll() { while (tasks.isNotEmpty()) runNext() }
}

class ServerWatcherTest {
    private fun server(name: String, host: String, port: Int = 25565) = SavedServer(name, ServerAddress(host, port))
    private val a = server("A", "a.example.com")
    private val b = server("B", "b.example.com")

    @Test fun nothingIsAskedUntilRefresh() {
        val calls = AtomicInteger()
        val queue = QueueExecutor()
        val w = ServerWatcher({ calls.incrementAndGet(); up(1) }, queue)
        w.setServers(listOf(a, b))
        assertEquals(0, queue.pending())
        assertEquals(0, calls.get())
        assertEquals(listOf(a, b), w.views().map { it.server })
        assertTrue(w.views().all { !it.checking && it.last == null && it.lastAtMs == null })
        assertFalse(w.isChecking())
    }

    @Test fun refreshAsksEveryServerAndShowsWorkInProgress() {
        val queue = QueueExecutor()
        var now = 1_000L
        val w = ServerWatcher({ if (it.host == "a.example.com") up(3, "Steve") else down() }, queue, { now })
        w.setServers(listOf(a, b))
        w.refresh()
        assertEquals(2, queue.pending())
        assertTrue(w.isChecking())
        assertTrue(w.views().all { it.checking && it.last == null })
        now = 1_250
        queue.runNext()
        assertTrue("one still on its way", w.isChecking())
        queue.runNext()
        assertFalse(w.isChecking())
        val views = w.views()
        assertTrue(views[0].last is PingOutcome.Online && !views[0].checking && views[0].lastAtMs == 1_250L)
        assertTrue(views[1].last is PingOutcome.Offline)
    }

    @Test fun theScreenIsTold() {
        val queue = QueueExecutor()
        val w = ServerWatcher({ up(1) }, queue)
        val changes = AtomicInteger()
        w.setListener { changes.incrementAndGet() }
        w.setServers(listOf(a, b))
        assertEquals(1, changes.get())
        w.refresh()
        assertEquals(2, changes.get())
        queue.runAll()
        assertEquals(4, changes.get())
        w.setListener(null)
        w.refresh(); queue.runAll()
        assertEquals(4, changes.get())
    }

    @Test fun anOlderSlowerAnswerDoesNotOverwriteTheNewerOne() {
        val queue = QueueExecutor()
        val n = AtomicInteger()
        val w = ServerWatcher({ up(n.incrementAndGet()) }, queue)
        w.setServers(listOf(a))
        w.refresh()      // question 1 (will be answered last)
        w.refresh()      // question 2
        queue.runNext()  // question 1 is answered: it is old now
        assertTrue("still waiting for the newest", w.views()[0].checking && w.views()[0].last == null)
        queue.runNext()
        val last = w.views()[0].last as PingOutcome.Online
        assertEquals(2, last.status.playersOnline)
        assertFalse(w.views()[0].checking)
    }

    @Test fun aServerRemovedWhileAskedIsForgotten() {
        val queue = QueueExecutor()
        val w = ServerWatcher({ up(1) }, queue)
        w.setServers(listOf(a, b))
        w.refresh()
        w.setServers(listOf(a))
        queue.runAll()
        assertEquals(listOf(a), w.views().map { it.server })
        assertEquals(1, w.checks().size)
        // the same server added again later is a new question, not the old one
        w.setServers(listOf(a, b))
        assertTrue(w.views()[1].last == null && !w.views()[1].checking)
    }

    @Test fun theAnswerOfARemovedServerDoesNotWakeTheScreen() {
        val queue = QueueExecutor()
        val w = ServerWatcher({ up(1) }, queue)
        w.setServers(listOf(a, b))
        w.refresh()
        val changes = AtomicInteger()
        w.setListener { changes.incrementAndGet() }
        w.setServers(listOf(a))
        assertEquals(1, changes.get())
        queue.runAll() // A answers (one change); the answer of B is thrown away
        assertEquals(2, changes.get())
    }

    @Test fun anOldAnswerForARemovedAndReaddedServerIsIgnored() {
        val queue = QueueExecutor()
        val w = ServerWatcher({ up(1) }, queue)
        w.setServers(listOf(a, b))
        w.refresh()
        w.setServers(listOf(a))
        w.setServers(listOf(a, b))
        queue.runAll()
        assertNull("the answer belonged to the first B", w.views()[1].last)
        assertFalse(w.views()[1].checking)
    }

    @Test fun serversThatStayKeepTheirAnswersAndTheOrderIsThePlayers() {
        val queue = QueueExecutor()
        val w = ServerWatcher({ up(4) }, queue)
        w.setServers(listOf(a, b))
        w.refresh(); queue.runAll()
        val c = server("C", "c.example.com")
        w.setServers(listOf(c, b, a))
        assertEquals(listOf(c, b, a), w.views().map { it.server })
        assertNull(w.views()[0].last)
        assertNotNull(w.views()[1].last)
        assertNotNull(w.views()[2].last)
    }

    @Test fun renamingAServerKeepsItsLastAnswer() {
        val queue = QueueExecutor()
        val w = ServerWatcher({ up(4) }, queue)
        w.setServers(listOf(a))
        w.refresh(); queue.runAll()
        val renamed = a.copy(name = "A renamed")
        w.setServers(listOf(renamed))
        assertEquals("A renamed", w.views()[0].server.name)
        assertNotNull(w.views()[0].last)
        assertFalse(w.views()[0].checking)
    }

    @Test fun aPingerThatBreaksIsAnOfflineAnswerNotACrash() {
        val queue = QueueExecutor()
        val w = ServerWatcher({ throw IllegalStateException("boom") }, queue)
        w.setServers(listOf(a))
        w.refresh(); queue.runAll()
        val o = w.views()[0].last as PingOutcome.Offline
        assertEquals(PingFailure.BAD_RESPONSE, o.reason)
        assertTrue(o.detail.contains("IllegalStateException"))
        assertFalse(w.isChecking())
    }

    @Test fun checksOnlyCarryServersThatHaveAnswered() {
        val queue = QueueExecutor()
        val w = ServerWatcher({ if (it.host == "a.example.com") up(1, "Steve") else down() }, queue)
        w.setServers(listOf(a, b))
        assertEquals(emptyList<ServerCheck>(), w.checks())
        w.refresh(); queue.runNext()
        assertEquals(listOf("A"), w.checks().map { it.serverName })
        queue.runNext()
        assertEquals(listOf("A", "B"), w.checks().map { it.serverName })
        val seen = FriendPresence.compute(listOf("Steve"), w.checks())
        assertEquals(Presence.Seen(listOf("A")), seen["Steve"])
    }

    @Test fun refreshWithoutServersDoesNothing() {
        val queue = QueueExecutor()
        val w = ServerWatcher({ up(1) }, queue)
        w.refresh()
        assertEquals(0, queue.pending())
        assertFalse(w.isChecking())
    }
}

/** The watcher with real servers, real sockets and real threads. */
class ServerWatcherLiveTest {
    private val opened = ArrayList<FakeMinecraftServer>()
    private val pool = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }

    @After fun tearDown() { opened.forEach { it.close() }; pool.shutdownNow() }

    private fun fake(mode: FakeMinecraftServer.Mode = FakeMinecraftServer.Mode.NORMAL, json: String = FakeMinecraftServer.DEFAULT_JSON) =
        FakeMinecraftServer(mode, json).also { opened.add(it) }

    private fun saved(name: String, s: FakeMinecraftServer) = SavedServer(name, ServerAddress("127.0.0.1", s.port))

    @Test fun manyServersAreAskedAtTheSameTimeAndEachAnswerIsRight() {
        val good = fake(json = FakeMinecraftServer.json(3, 20, "Steve", "Alex", motd = "Good one"))
        val empty = fake(json = FakeMinecraftServer.json(0, 50, motd = "Empty one"))
        val silent1 = fake(FakeMinecraftServer.Mode.SILENT)
        val silent2 = fake(FakeMinecraftServer.Mode.SILENT)
        val closedPort = ServerSocket(0).use { it.localPort }
        val watcher = ServerWatcher(TcpServerPinger(connectTimeoutMs = 1_000, totalTimeoutMs = 1_500), pool)
        watcher.setServers(listOf(
            saved("Good", good), saved("Empty", empty), saved("Silent 1", silent1), saved("Silent 2", silent2),
            SavedServer("Closed", ServerAddress("127.0.0.1", closedPort))
        ))
        val start = System.nanoTime()
        watcher.refresh()
        while (watcher.isChecking() && (System.nanoTime() - start) / 1_000_000 < 8_000) Thread.sleep(20)
        val took = (System.nanoTime() - start) / 1_000_000
        assertFalse("still checking after $took ms", watcher.isChecking())
        assertTrue("two silent servers one after the other would take 3 s; took $took ms", took < 2_800)

        val views = watcher.views().associateBy { it.server.name }
        val goodStatus = (views.getValue("Good").last as PingOutcome.Online).status
        assertEquals(3, goodStatus.playersOnline); assertEquals(20, goodStatus.playersMax); assertEquals("Good one", goodStatus.motd)
        assertEquals(0, (views.getValue("Empty").last as PingOutcome.Online).status.playersOnline)
        assertEquals(PingFailure.TIMED_OUT, (views.getValue("Silent 1").last as PingOutcome.Offline).reason)
        assertEquals(PingFailure.TIMED_OUT, (views.getValue("Silent 2").last as PingOutcome.Offline).reason)
        assertEquals(PingFailure.REFUSED, (views.getValue("Closed").last as PingOutcome.Offline).reason)

        val presence = FriendPresence.compute(listOf("alex", "Zed_Z"), watcher.checks())
        assertEquals(Presence.Seen(listOf("Good")), presence["alex"])
        assertEquals(Presence.NotSeen, presence["Zed_Z"])
    }

    @Test fun aSecondRefreshSeesAServerThatCameBackUp() {
        val s = fake(FakeMinecraftServer.Mode.CLOSE_AFTER_HANDSHAKE)
        val watcher = ServerWatcher(TcpServerPinger(connectTimeoutMs = 1_000, totalTimeoutMs = 1_500), pool)
        watcher.setServers(listOf(saved("S", s)))
        fun waitDone() { val t = System.nanoTime(); while (watcher.isChecking() && (System.nanoTime() - t) / 1_000_000 < 5_000) Thread.sleep(10) }
        watcher.refresh(); waitDone()
        assertEquals(PingFailure.CLOSED, (watcher.views()[0].last as PingOutcome.Offline).reason)
        s.mode = FakeMinecraftServer.Mode.NORMAL
        watcher.refresh(); waitDone()
        assertTrue(watcher.views()[0].last is PingOutcome.Online)
    }
}
