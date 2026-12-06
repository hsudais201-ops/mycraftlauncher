package com.mf.minecraftlauncher.core

import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * The flows the player goes through, from the Features button to a restart of the app, with the real store logic, real
 * files and a real HTTP store on this machine. Only the drawing of the screens is not covered here (it needs a phone).
 */
class FeatureFlowsTest {
    private lateinit var store: StoreFixture
    private lateinit var home: File
    private val pool = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
    private val direct = Executor { it.run() }
    private val apps = ArrayList<App>()

    /** The app as one run of the process sees it: its list, its job and its two controllers. */
    private inner class App(supported: Set<String> = setOf("test_screen"), async: Boolean = false) {
        val rig = Rig(home, store, supported)
        private val executor: Executor = if (async) pool else direct
        val job = FeatureJob({ entry, progress, cancelled -> rig.installer.install(entry, progress, cancelled) }, executor)
        val menu = FeaturesMenu(rig.installed) { (job.state as? FeatureJobState.Running)?.id }
        val controller = FeatureStoreController({ cancelled -> rig.catalog.load(cancelled) }, rig.installed, job, executor) { "earlier" }
        val changes = java.util.concurrent.atomic.AtomicInteger()

        init {
            apps.add(this)
            controller.attach { changes.incrementAndGet() }
        }

        fun ready(): StoreState.Ready = controller.state as? StoreState.Ready ?: fail("expected a list, got ${controller.state}").let { throw AssertionError() }
        fun row(id: String): StoreRow = ready().rows.first { it.entry.id == id }
        fun status(id: String): RowStatus = row(id).status
        fun names(): List<String> = menu.rows().filterIsInstance<MenuRow.Item>().map { it.installed.feature.id }
    }

    private fun waitFor(what: String, ms: Long = 8_000, condition: () -> Boolean) {
        val end = System.nanoTime() + ms * 1_000_000
        while (!condition()) {
            if (System.nanoTime() > end) fail("timed out waiting for: $what")
            Thread.sleep(10)
        }
    }

    private fun publishTwo() {
        store.publishCatalog(store.publish("alpha"), store.publish("beta"))
    }

    @Before fun setUp() {
        store = StoreFixture()
        home = Rig.newHome()
    }

    @After fun tearDown() {
        store.gateOpen.countDown()
        pool.shutdownNow()
        store.close()
        home.deleteRecursively()
    }

    // ---- 1. open the Features menu ---------------------------------------------------------------------------------

    @Test fun theMenuWithNothingInstalledHasOnlyTheAddRow() {
        val app = App()
        assertEquals(listOf<MenuRow>(MenuRow.AddFromStore), app.menu.rows())
        assertEquals("+ Add feature from store", MenuRow.AddFromStore.LABEL)
        assertEquals(MenuAction.OpenStore, app.menu.tap(MenuRow.AddFromStore))
    }

    // ---- 2. open the store: loading, list, error ---------------------------------------------------------------------

    @Test fun theStoreShowsLoadingThenTheFeatures() {
        publishTwo()
        store.gatePath = "catalog.json"
        val app = App(async = true)
        assertEquals(StoreState.Loading, app.controller.state)
        app.controller.open()
        assertEquals(StoreState.Loading, app.controller.state)
        assertTrue(store.gateReached.await(5, TimeUnit.SECONDS))
        assertEquals("still loading while the answer is on its way", StoreState.Loading, app.controller.state)
        store.gateOpen.countDown()
        waitFor("the list") { app.controller.state is StoreState.Ready }
        val ready = app.ready()
        assertNull(ready.notice)
        assertFalse(ready.busy)
        assertEquals(listOf("alpha", "beta"), ready.rows.map { it.entry.id })
        assertTrue(ready.rows.all { it.status == RowStatus.Available })
        assertEquals("Feature alpha", ready.rows[0].entry.name)
        assertEquals("Does things for alpha", ready.rows[0].entry.description)
        assertTrue("the screen was told", app.changes.get() >= 2)
    }

    @Test fun anUnreachableStoreWithoutASavedListShowsAnErrorAndRetryWorks() {
        publishTwo()
        store.down.set(true)
        val app = App()
        app.controller.open()
        val error = app.controller.state as StoreState.Error
        assertTrue(error.message, error.message.contains("could not be reached"))
        store.down.set(false)
        app.controller.retry()
        assertEquals(listOf("alpha", "beta"), app.ready().rows.map { it.entry.id })
    }

    @Test fun aBrokenCatalogIsAnErrorNotACrash() {
        store.put("catalog.json", "this is not a catalog".toByteArray())
        val app = App()
        app.controller.open()
        assertTrue(app.controller.state is StoreState.Error)
        publishTwo()
        app.controller.retry()
        assertTrue(app.controller.state is StoreState.Ready)
    }

    @Test fun leavingTheStoreWhileItLoadsDoesNotLeaveItStuck() {
        publishTwo()
        store.gatePath = "catalog.json"
        val app = App(async = true)
        app.controller.open()
        assertTrue(store.gateReached.await(5, TimeUnit.SECONDS))
        app.controller.detach() // the player went back
        store.gateOpen.countDown()
        Thread.sleep(300)
        assertEquals("the old answer is ignored", StoreState.Loading, app.controller.state)
        app.controller.attach { }
        app.controller.open() // the player comes back
        waitFor("the list") { app.controller.state is StoreState.Ready }
    }

    // ---- 3. install, with progress -------------------------------------------------------------------------------------

    @Test fun installShowsProgressThenInstalledAndTheFeatureAppearsInTheMenu() {
        publishTwo()
        val app = App(async = true)
        app.controller.open()
        waitFor("the list") { app.controller.state is StoreState.Ready }

        store.gatePath = "packages/alpha-1.0.0.zip"
        assertTrue(app.controller.install("alpha"))
        assertTrue(store.gateReached.await(5, TimeUnit.SECONDS))
        val during = app.status("alpha") as RowStatus.Installing
        assertFalse(during.installing)
        assertFalse(during.cancelling)
        during.fraction?.let { assertTrue("progress $it", it in 0f..1f) }
        assertTrue("others cannot start meanwhile", app.ready().busy)
        assertFalse(app.controller.install("beta"))
        assertEquals(RowStatus.Available, app.status("beta"))
        assertEquals("nothing is in the menu before it is done", emptyList<String>(), app.names())

        store.gateOpen.countDown()
        waitFor("installed") { app.controller.state.let { it is StoreState.Ready && it.rows.first { r -> r.entry.id == "alpha" }.status == RowStatus.Installed } }
        assertFalse(app.ready().busy)
        assertEquals("Feature alpha installed.", app.controller.takeResultMessage())
        assertNull("only once", app.controller.takeResultMessage())
        assertEquals(RowStatus.Installed, app.status("alpha"))
        assertFalse("installing the same feature again is not offered", app.controller.install("alpha"))
        assertEquals(listOf("alpha"), app.names())
        val item = app.menu.rows().filterIsInstance<MenuRow.Item>().single().installed
        assertEquals("1.0.0", item.feature.version)
        assertTrue(File(item.dir, "manifest.json").isFile)
        assertTrue(item.iconFile.isFile)
    }

    @Test fun aSecondFeatureCanBeInstalledAfterTheFirst() {
        publishTwo()
        val app = App()
        app.controller.open()
        assertTrue(app.controller.install("alpha"))
        assertTrue(app.controller.install("beta"))
        assertEquals(listOf("alpha", "beta"), app.names())
        assertEquals(RowStatus.Installed, app.status("beta"))
    }

    @Test fun aFailedInstallShowsItsReasonAndTryingAgainWorks() {
        store.publishCatalog(store.publish("alpha", declaredSha = "0".repeat(64)))
        val app = App()
        app.controller.open()
        assertTrue(app.controller.install("alpha"))
        val failed = app.status("alpha") as RowStatus.Failed
        assertTrue(failed.message, failed.message.contains("SHA-256") || failed.message.contains("check"))
        assertNull("a failure stays on its row, it is not a toast", app.controller.takeResultMessage())
        assertEquals(emptyList<String>(), app.names())
        assertEquals("nothing half-installed is left", emptyList<String>(), home.resolve("features").listFiles()!!.map { it.name }.filter { it.startsWith("alpha") || it.contains("alpha") })

        store.publishCatalog(store.publish("alpha")) // the store is fixed
        app.controller.retry()
        assertTrue(app.controller.install("alpha"))
        assertEquals(RowStatus.Installed, app.status("alpha"))
        assertEquals(listOf("alpha"), app.names())
    }

    @Test fun aFeatureThatNeedsANewerLauncherIsRefusedWithAReason() {
        store.publishCatalog(store.publish("gamma", packageBytes = goodPackage("gamma", screen = "future_screen"), screen = "future_screen"))
        val app = App()
        app.controller.open()
        assertTrue(app.controller.install("gamma"))
        val failed = app.status("gamma") as RowStatus.Failed
        assertTrue(failed.message, failed.message.contains("newer version"))
        assertEquals(emptyList<String>(), app.names())
    }

    @Test fun cancellingADownloadLeavesNothingBehind() {
        publishTwo()
        val app = App(async = true)
        app.controller.open()
        waitFor("the list") { app.controller.state is StoreState.Ready }
        store.gatePath = "packages/alpha-1.0.0.zip"
        assertTrue(app.controller.install("alpha"))
        assertTrue(store.gateReached.await(5, TimeUnit.SECONDS))
        app.controller.cancelInstall()
        assertTrue((app.status("alpha") as RowStatus.Installing).cancelling)
        store.gateOpen.countDown()
        waitFor("cancelled") { app.status("alpha") == RowStatus.Available && !app.ready().busy }
        assertEquals("Installation of Feature alpha was cancelled.", app.controller.takeResultMessage())
        assertEquals(emptyList<String>(), app.names())
        assertFalse(File(home, "features/alpha").exists())
        // and it can be installed afterwards
        store.gatePath = null
        assertTrue(app.controller.install("alpha"))
        waitFor("installed") { app.status("alpha") == RowStatus.Installed }
    }

    @Test fun cancellingWhileTheFeatureIsBeingUnpackedLeavesNothingBehind() {
        store.publishCatalog(store.publish("alpha"))
        val rig = Rig(home, store)
        val entry = rig.catalog.load { false }.entries.single()
        var cancelled = false
        val thrown = runCatching {
            rig.installer.install(entry, { if (it.phase == FeaturePhase.INSTALLING) cancelled = true }, { cancelled })
        }.exceptionOrNull()
        assertTrue("got $thrown", thrown is DownloadCancelledException)
        assertEquals(emptyList<InstalledFeature>(), rig.installed.list())
        assertFalse(File(home, "features/alpha").exists())
        assertFalse("no half-unpacked folder", File(home, "features/alpha.new").exists())
        // and the same feature installs fine afterwards
        rig.installer.install(entry)
        assertEquals(listOf("alpha"), rig.installed.list().map { it.feature.id })
    }

    // ---- 4. open an installed feature -----------------------------------------------------------------------------------

    @Test fun tappingAnInstalledFeatureOpensItsScreen() {
        publishTwo()
        val app = App()
        app.controller.open()
        app.controller.install("beta")
        app.controller.install("alpha")
        val rows = app.menu.rows()
        assertEquals(MenuRow.AddFromStore, rows[0])
        assertEquals("the add row is first, then the features by name", listOf("alpha", "beta"), rows.drop(1).map { (it as MenuRow.Item).installed.feature.id })
        assertEquals(MenuAction.OpenFeature("beta", "test_screen"), app.menu.tap(rows[2]))
        assertEquals(MenuAction.OpenFeature("alpha", "test_screen"), app.menu.tap(rows[1]))
    }

    // ---- 5. delete, cancel delete -------------------------------------------------------------------------------------------

    private fun installBoth(app: App) {
        app.controller.open()
        assertTrue(app.controller.install("alpha"))
        assertTrue(app.controller.install("beta"))
    }

    @Test fun theTrashIconOnlyAsksAndCancelKeepsTheFeature() {
        publishTwo()
        val app = App()
        installBoth(app)
        val question = app.menu.askDelete("alpha")!!
        assertEquals("Delete Feature alpha?", question.title)
        assertEquals("This removes it from your launcher.", question.message)
        assertEquals("Cancel", question.cancelLabel)
        assertEquals("Delete", question.deleteLabel)
        assertEquals("alpha", app.menu.asked)
        assertEquals("asking removes nothing", listOf("alpha", "beta"), app.names())
        assertTrue(File(home, "features/alpha/manifest.json").isFile)

        app.menu.cancelDelete()
        assertNull(app.menu.asked)
        assertEquals(DeleteOutcome.NothingAsked, app.menu.confirmDelete())
        assertEquals(listOf("alpha", "beta"), app.names())
        assertTrue(File(home, "features/alpha/manifest.json").isFile)
    }

    @Test fun closingTheQuestionWithBackOrATapOutsideIsTheSameAsCancel() {
        publishTwo()
        val app = App()
        installBoth(app)
        app.menu.askDelete("beta")
        app.menu.cancelDelete() // what the dialog's cancel listener calls
        assertEquals(DeleteOutcome.NothingAsked, app.menu.confirmDelete())
        assertEquals(listOf("alpha", "beta"), app.names())
    }

    @Test fun deleteRemovesTheFeatureItsFilesAndItsDataAndTheListUpdatesAtOnce() {
        publishTwo()
        val app = App()
        installBoth(app)
        val item = app.rig.installed.get("alpha")!!
        val dataFile = File(item.dataDir, "servers.json")
        dataFile.parentFile.mkdirs()
        dataFile.writeText("""{"servers":[]}""")
        assertTrue(dataFile.isFile)

        app.menu.askDelete("alpha")
        assertEquals(DeleteOutcome.Removed("Feature alpha"), app.menu.confirmDelete())

        assertEquals("the menu no longer lists it", listOf("beta"), app.names())
        assertEquals(listOf(MenuRow.AddFromStore.javaClass), app.menu.rows().take(1).map { it.javaClass })
        assertFalse("its folder is gone", item.dir.exists())
        assertFalse("its data is gone", dataFile.exists())
        assertEquals("nothing hidden is left", emptyList<String>(), File(home, "features").listFiles()!!.map { it.name }.filter { it.startsWith(".") })
        assertTrue("the other feature is untouched", File(home, "features/beta/manifest.json").isFile)
        assertEquals("the store offers it again", RowStatus.Available, app.status("alpha"))
        assertEquals(DeleteOutcome.NothingAsked, app.menu.confirmDelete())
    }

    @Test fun askingAboutAFeatureThatIsNotThereAsksNothing() {
        publishTwo()
        val app = App()
        installBoth(app)
        assertNull(app.menu.askDelete("nope"))
        assertNull(app.menu.asked)
        assertNull(app.menu.askDelete("Not A Valid Id!"))
        assertEquals(listOf("alpha", "beta"), app.names())
    }

    @Test fun theQuestionIsAboutTheFeatureThatWasAskedNotAnotherOne() {
        publishTwo()
        val app = App()
        installBoth(app)
        app.menu.askDelete("alpha")
        app.menu.askDelete("beta") // the player changed their mind and tapped another trash icon
        assertEquals("beta", app.menu.asked)
        assertEquals(DeleteOutcome.Removed("Feature beta"), app.menu.confirmDelete())
        assertEquals(listOf("alpha"), app.names())
    }

    @Test fun aFeatureThatIsBeingUpdatedCannotBeDeletedMeanwhile() {
        store.publishCatalog(store.publish("alpha"))
        val app = App(async = true)
        app.controller.open()
        waitFor("list") { app.controller.state is StoreState.Ready }
        assertTrue(app.controller.install("alpha"))
        waitFor("installed") { app.status("alpha") == RowStatus.Installed }
        app.controller.takeResultMessage()

        store.publishCatalog(store.publish("alpha", goodPackage("alpha", version = "1.1.0"), version = "1.1.0"))
        app.controller.retry()
        waitFor("update offered") { app.controller.state is StoreState.Ready && app.status("alpha") is RowStatus.UpdateAvailable }
        store.gatePath = "packages/alpha-1.1.0.zip"
        assertTrue(app.controller.install("alpha"))
        assertTrue(store.gateReached.await(5, TimeUnit.SECONDS))

        val why = app.menu.cannotDelete("alpha")!!
        assertTrue(why, why.contains("being updated"))
        assertNull(app.menu.askDelete("alpha"))
        assertEquals(listOf("alpha"), app.names())

        store.gateOpen.countDown()
        waitFor("updated") { app.status("alpha") == RowStatus.Installed }
        assertNull(app.menu.cannotDelete("alpha"))
        assertNotNull(app.menu.askDelete("alpha"))
    }

    @Test fun anUpdateThatStartsWhileTheQuestionIsOpenStopsTheDeletion() {
        store.publishCatalog(store.publish("alpha"))
        val app = App(async = true)
        app.controller.open()
        waitFor("list") { app.controller.state is StoreState.Ready }
        assertTrue(app.controller.install("alpha"))
        waitFor("installed") { app.status("alpha") == RowStatus.Installed }
        app.controller.takeResultMessage()
        store.publishCatalog(store.publish("alpha", goodPackage("alpha", version = "1.1.0"), version = "1.1.0"))
        app.controller.retry()
        waitFor("update offered") { app.controller.state is StoreState.Ready && app.status("alpha") is RowStatus.UpdateAvailable }

        assertNotNull(app.menu.askDelete("alpha")) // the question is open ...
        store.gatePath = "packages/alpha-1.1.0.zip"
        assertTrue(app.controller.install("alpha")) // ... and an update starts meanwhile
        assertTrue(store.gateReached.await(5, TimeUnit.SECONDS))

        val outcome = app.menu.confirmDelete()
        assertTrue("$outcome", outcome is DeleteOutcome.Failed && outcome.message.contains("being updated"))
        assertEquals("nothing was deleted", listOf("alpha"), app.names())
        assertTrue(File(home, "features/alpha/manifest.json").isFile)
        assertNull("the question is closed", app.menu.asked)
        store.gateOpen.countDown()
        waitFor("updated") { app.status("alpha") == RowStatus.Installed }
        assertEquals("1.1.0", app.rig.installed.get("alpha")!!.feature.version)
    }

    // ---- 6. restart ------------------------------------------------------------------------------------------------------------

    @Test fun installedFeaturesAreStillThereAfterARestartAndSoIsADeletion() {
        publishTwo()
        val first = App()
        installBoth(first)
        assertEquals(listOf("alpha", "beta"), first.names())

        val second = App() // the app was closed and opened again
        assertEquals(listOf("alpha", "beta"), second.names())
        assertEquals(MenuAction.OpenFeature("alpha", "test_screen"), second.menu.tap(second.menu.rows()[1]))
        second.menu.askDelete("alpha")
        second.menu.confirmDelete()
        assertEquals(listOf("beta"), second.names())

        val third = App()
        assertEquals("the deletion was kept", listOf("beta"), third.names())
        third.controller.open()
        assertEquals(RowStatus.Available, third.status("alpha"))
        assertEquals(RowStatus.Installed, third.status("beta"))
    }

    @Test fun aDeletionThatWasCutShortIsFinishedAtTheNextStart() {
        publishTwo()
        val first = App()
        installBoth(first)
        // the phone lost power after the folder was moved out of the way but before it was deleted
        val root = File(home, "features")
        assertTrue(File(root, "alpha").renameTo(File(root, ".alpha.deleting")))
        File(root, ".alpha.deleting/data").mkdirs()
        val second = App()
        assertEquals(listOf("beta"), second.names())
        assertFalse(File(root, ".alpha.deleting").exists())
    }

    @Test fun theSavedStoreListWorksOfflineAfterARestart() {
        publishTwo()
        val online = App()
        online.controller.open()
        assertNull(online.ready().notice)
        online.controller.install("alpha")

        store.down.set(true) // no internet
        val offline = App()
        offline.controller.open()
        val ready = offline.ready()
        assertEquals("No connection to the store. Showing the list saved earlier.", ready.notice)
        assertEquals(listOf("alpha", "beta"), ready.rows.map { it.entry.id })
        assertEquals(RowStatus.Installed, offline.status("alpha"))
        assertEquals(RowStatus.Available, offline.status("beta"))

        // installing without a connection fails clearly, and it works once the connection is back
        assertTrue(offline.controller.install("beta"))
        assertTrue(offline.status("beta") is RowStatus.Failed)
        assertEquals(listOf("alpha"), offline.names())
        store.down.set(false)
        assertTrue(offline.controller.install("beta"))
        assertEquals(RowStatus.Installed, offline.status("beta"))
        offline.controller.retry()
        assertNull("online again: no notice", offline.ready().notice)
    }

    @Test fun anUpdateKeepsWhatThePlayerSavedInTheFeature() {
        store.publishCatalog(store.publish("alpha"))
        val app = App()
        app.controller.open()
        app.controller.install("alpha")
        val data = File(app.rig.installed.get("alpha")!!.dataDir, "friends.json")
        data.parentFile.mkdirs()
        data.writeText("""{"friends":["Steve"]}""")

        store.publishCatalog(store.publish("alpha", goodPackage("alpha", version = "1.1.0"), version = "1.1.0"))
        app.controller.retry()
        assertEquals(RowStatus.UpdateAvailable("1.0.0"), app.status("alpha"))
        assertTrue(app.controller.install("alpha"))
        assertEquals(RowStatus.Installed, app.status("alpha"))
        assertEquals("1.1.0", app.rig.installed.get("alpha")!!.feature.version)
        assertEquals("""{"friends":["Steve"]}""", File(app.rig.installed.get("alpha")!!.dataDir, "friends.json").readText())
    }

    // ---- the two built-in features, with their data -----------------------------------------------------------------------

    @Test fun serverStatsAsksARealServerAndDeletingTheFeatureDeletesItsServers() {
        store.publishCatalog(
            store.publish("server-stats", zipOf("manifest.json" to manifestJson("server-stats", name = "Server Stats", screen = "server_stats").toByteArray(), "icon.png" to TEST_PNG), screen = "server_stats", name = "Server Stats"),
            store.publish("social-hub", zipOf("manifest.json" to manifestJson("social-hub", name = "Social Hub", screen = "social_hub").toByteArray(), "icon.png" to TEST_PNG), screen = "social_hub", name = "Social Hub")
        )
        val supported = setOf("server_stats", "social_hub")
        val app = App(supported)
        app.controller.open()
        assertTrue(app.controller.install("server-stats"))
        assertTrue(app.controller.install("social-hub"))
        assertEquals(listOf("server-stats", "social-hub"), app.names())

        FakeMinecraftServer(statusJson = FakeMinecraftServer.json(4, 20, "Steve", "Alex", motd = "Real answer")).use { minecraft ->
            val statsDir = app.rig.installed.get("server-stats")!!.dataDir
            val saved = SavedServers(File(statsDir, "servers.json"))
            saved.add("Local", "127.0.0.1:${minecraft.port}")
            val watcher = ServerWatcher(TcpServerPinger(connectTimeoutMs = 1_000, totalTimeoutMs = 1_500), direct)
            watcher.setServers(saved.list())
            watcher.refresh()
            val card = ServerCards.of(watcher.views().single(), System.currentTimeMillis())
            assertEquals("Online · 4 / 20 players", card.headline)
            assertTrue(card.details.any { it.startsWith("Ping ") })
            assertTrue(card.details.contains("Real answer"))
            assertTrue(card.details.any { it.startsWith("Players: Steve, Alex") })

            val hubDir = app.rig.installed.get("social-hub")!!.dataDir
            val friends = FriendList(File(hubDir, "friends.json"))
            friends.add("Steve"); friends.add("Zed_Z")
            SavedServers(File(hubDir, "servers.json")).add("Local", "127.0.0.1:${minecraft.port}")
            val rows = FriendRows.build(friends.list(), 1, watcher.checks(), false)
            assertEquals(listOf("Steve", "Zed_Z"), rows.map { it.name })
            assertEquals("Online on Local", rows[0].line.text)
            assertEquals("Not seen online", rows[1].line.text)

            // delete Server Stats: its saved servers go with it, Social Hub keeps its own
            app.menu.askDelete("server-stats")
            assertEquals(DeleteOutcome.Removed("Server Stats"), app.menu.confirmDelete())
            assertFalse(File(statsDir, "servers.json").exists())
            assertFalse(statsDir.exists())
            assertEquals(listOf("Steve", "Zed_Z"), FriendList(File(hubDir, "friends.json")).list())

            // installing it again starts clean
            assertTrue(app.controller.install("server-stats"))
            assertEquals(emptyList<SavedServer>(), SavedServers(File(app.rig.installed.get("server-stats")!!.dataDir, "servers.json")).list())
        }
    }
}

/** What each row of the store says at each moment of an installation, with a job that is held still by the test. */
class StoreRowStatusTest {
    private val entry = CatalogEntry("alpha", "Alpha", "d", "1.0.0", "test_screen", "i.png", "0".repeat(64), 1, "p.zip", "0".repeat(64), 10)
    private val feature = Feature("alpha", "Alpha", "d", "1.0.0", "test_screen", "icon.png")
    private val pool = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
    private val direct = Executor { it.run() }

    @After fun tearDown() { pool.shutdownNow() }

    @Test fun theRowFollowsTheDownloadThenTheInstallingStepAndShowsCancelling() {
        val home = Rig.newHome()
        try {
            val step = java.util.concurrent.Semaphore(0)
            val reached = java.util.concurrent.LinkedBlockingQueue<String>()
            val job = FeatureJob({ _, report, isCancelled ->
                report(FeatureProgress(FeaturePhase.DOWNLOADING, 5, 10)); reached.put("half"); step.acquire()
                report(FeatureProgress(FeaturePhase.INSTALLING, 10, 10)); reached.put("installing"); step.acquire()
                if (isCancelled()) throw DownloadCancelledException()
                feature
            }, pool)
            val controller = FeatureStoreController({ CatalogResult(listOf(entry), false, 0, null) }, InstalledFeatures(File(home, "features")), job, direct)
            controller.attach { }
            controller.open()
            fun status() = ((controller.state as StoreState.Ready).rows.single().status)

            assertEquals(RowStatus.Available, status())
            assertTrue(controller.install("alpha"))
            assertEquals("half", reached.poll(5, TimeUnit.SECONDS))
            assertEquals(RowStatus.Installing(0.5f, installing = false, cancelling = false), status())
            step.release()
            assertEquals("installing", reached.poll(5, TimeUnit.SECONDS))
            assertEquals(RowStatus.Installing(1.0f, installing = true, cancelling = false), status())
            controller.cancelInstall()
            assertEquals(RowStatus.Installing(1.0f, installing = true, cancelling = true), status())
            step.release()
            val end = System.nanoTime() + 5_000_000_000L
            while (job.state is FeatureJobState.Running && System.nanoTime() < end) Thread.sleep(5)
            assertEquals(FeatureJobState.Cancelled("alpha"), job.state)
            assertEquals("Installation of Alpha was cancelled.", controller.takeResultMessage())
            assertEquals(RowStatus.Available, status())
        } finally {
            home.deleteRecursively()
        }
    }

    @Test fun beforeTheFirstByteTheRowHasNoFractionYet() {
        val home = Rig.newHome()
        try {
            val hold = java.util.concurrent.CountDownLatch(1)
            val started = java.util.concurrent.CountDownLatch(1)
            val job = FeatureJob({ _, _, _ -> started.countDown(); hold.await(5, TimeUnit.SECONDS); feature }, pool)
            val controller = FeatureStoreController({ CatalogResult(listOf(entry), false, 0, null) }, InstalledFeatures(File(home, "features")), job, direct)
            controller.attach { }
            controller.open()
            assertTrue(controller.install("alpha"))
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertEquals(RowStatus.Installing(null, installing = false, cancelling = false), (controller.state as StoreState.Ready).rows.single().status)
            hold.countDown()
        } finally {
            Thread.sleep(100)
            home.deleteRecursively()
        }
    }
}

/** The Features menu lists features by name, the way a person sorts them: capitals do not come first. */
class MenuOrderTest {
    @Test fun featuresAreSortedByNameWithoutRegardToCapitals() {
        val store = StoreFixture()
        val home = Rig.newHome()
        try {
            fun pack(id: String, name: String) = store.publish(
                id, zipOf("manifest.json" to manifestJson(id, name = name).toByteArray(), "icon.png" to TEST_PNG), name = name
            )
            store.publishCatalog(pack("one", "zeta"), pack("two", "Beta"), pack("three", "alpha"))
            val rig = Rig(home, store)
            val job = FeatureJob({ e, p, c -> rig.installer.install(e, p, c) }, Executor { it.run() })
            val controller = FeatureStoreController({ c -> rig.catalog.load(c) }, rig.installed, job, Executor { it.run() })
            controller.attach { }
            controller.open()
            for (id in listOf("one", "two", "three")) assertTrue(controller.install(id))
            val names = FeaturesMenu(rig.installed).rows().filterIsInstance<MenuRow.Item>().map { it.installed.feature.name }
            assertEquals(listOf("alpha", "Beta", "zeta"), names)
        } finally {
            store.close()
            home.deleteRecursively()
        }
    }
}

class FeatureRulesTest {
    @Test fun versionsAreComparedNumberByNumber() {
        assertTrue(FeatureRules.compareVersions("1.10.0", "1.9.0") > 0)
        assertTrue(FeatureRules.compareVersions("1.9.0", "1.10.0") < 0)
        assertTrue(FeatureRules.compareVersions("10.0", "2.0") > 0)
        assertEquals(0, FeatureRules.compareVersions("1.2", "1.2.0"))
        assertEquals(0, FeatureRules.compareVersions("3.4.5", "3.4.5"))
        assertTrue(FeatureRules.compareVersions("1.0.1", "1.0") > 0)
    }
}

class ScreenRegistryTest {
    @Test fun registeredScreensAreBuiltFromTheirHost() {
        val registry = ScreenRegistry<String, String>()
        registry.register("server_stats") { "stats for $it" }
        registry.register("social_hub") { "hub for $it" }
        assertTrue(registry.supports("server_stats"))
        assertFalse(registry.supports("other"))
        assertEquals(listOf("server_stats", "social_hub"), registry.names())
        assertEquals("hub for me", registry.create("social_hub", "me"))
        assertNull(registry.create("other", "me"))
    }

    @Test fun aNewFeatureNeedsOnlyANewRegistration() {
        val registry = ScreenRegistry<Unit, String>()
        assertFalse(registry.supports("weather"))
        registry.register("weather") { "weather screen" }
        assertEquals("weather screen", registry.create("weather", Unit))
    }

    @Test fun badOrDoubleNamesAreRefused() {
        val registry = ScreenRegistry<Unit, String>()
        registry.register("a_screen") { "x" }
        for (bad in listOf("", "Upper", "has space", "dash-ed", "../x", "a".repeat(41))) {
            assertTrue("accepted <$bad>", runCatching { registry.register(bad) { "x" } }.exceptionOrNull() is IllegalArgumentException)
        }
        assertTrue(runCatching { registry.register("a_screen") { "y" } }.exceptionOrNull() is IllegalArgumentException)
        assertEquals("x", registry.create("a_screen", Unit))
    }
}

class AgeTextTest {
    private val now = 1_000_000_000_000L
    private fun ago(seconds: Long) = AgeText.describe(now - seconds * 1000, now)

    @Test fun peopleWordsForHowLongAgo() {
        assertEquals("just now", ago(0))
        assertEquals("just now", ago(59))
        assertEquals("1 minute ago", ago(60))
        assertEquals("5 minutes ago", ago(5 * 60 + 30))
        assertEquals("59 minutes ago", ago(59 * 60))
        assertEquals("1 hour ago", ago(3600))
        assertEquals("3 hours ago", ago(3 * 3600 + 100))
        assertEquals("1 day ago", ago(24 * 3600))
        assertEquals("10 days ago", ago(10 * 24 * 3600))
        assertEquals("a clock set back does not give nonsense", "earlier", ago(-100))
    }
}

class FeatureTextTest {
    private val now = 5_000_000L
    private val server = SavedServer("Home", ServerAddress("play.example.com", 25565))
    private fun online(ping: Long, players: Int? = 7, max: Int? = 100, names: List<String> = listOf("Steve", "Alex_2"), estimate: Boolean = false, version: String? = "Paper 1.21", motd: String = "Hello") =
        PingOutcome.Online(ServerStatus(version, 769, players, max, names, motd, ping, estimate))

    private fun card(last: PingOutcome?, checking: Boolean = false, at: Long? = now) = ServerCards.of(ServerView(server, checking, last, at), now)

    @Test fun anOnlineServerShowsPlayersPingVersionMessageAndNames() {
        val c = card(online(40))
        assertEquals("Home", c.title)
        assertEquals("play.example.com", c.address)
        assertEquals("Online · 7 / 100 players", c.headline)
        assertEquals(listOf("Ping 40 ms", "Version Paper 1.21", "Hello", "Players: Steve, Alex_2 (and 5 more not listed)", "Checked just now"), c.details)
        assertEquals(Tone.GOOD, c.tone)
        assertFalse(c.updating)
    }

    @Test fun theColourOfThePingFollowsItsSpeed() {
        assertEquals(Tone.GOOD, card(online(150)).tone)
        assertEquals(Tone.WARN, card(online(151)).tone)
        assertEquals(Tone.WARN, card(online(400)).tone)
        assertEquals(Tone.BAD, card(online(401)).tone)
    }

    @Test fun anEstimatedPingSaysSo() {
        assertTrue(card(online(88, estimate = true)).details.contains("Ping about 88 ms"))
    }

    @Test fun oddPlayerCountsAreStillSaidHonestly() {
        assertEquals("Online · 1 player", card(online(10, players = 1, max = null, names = emptyList())).headline)
        assertEquals("Online · 3 players", card(online(10, players = 3, max = null, names = emptyList())).headline)
        assertEquals("Online", card(online(10, players = null, max = 20, names = emptyList())).headline)
        val c = card(online(10, players = 2, names = listOf("A_1", "B_2"), version = null, motd = ""))
        assertEquals(listOf("Ping 10 ms", "Players: A_1, B_2", "Checked just now"), c.details)
    }

    @Test fun anOfflineServerSaysWhy() {
        val c = card(PingOutcome.Offline(PingFailure.REFUSED, "Connection refused by play.example.com:25565"))
        assertEquals("Offline · connection refused", c.headline)
        assertEquals(Tone.BAD, c.tone)
        assertEquals(listOf("Connection refused by play.example.com:25565", "Checked just now"), c.details)
        assertEquals(
            mapOf(
                PingFailure.UNKNOWN_HOST to "address not found", PingFailure.REFUSED to "connection refused",
                PingFailure.TIMED_OUT to "no answer in time", PingFailure.UNREACHABLE to "network unreachable",
                PingFailure.CLOSED to "connection closed", PingFailure.BAD_RESPONSE to "not a Minecraft answer"
            ),
            PingFailure.values().associateWith { ServerCards.reason(it) }
        )
    }

    @Test fun beforeTheFirstAnswerAndWhileAskingAgain() {
        assertEquals("Checking…", card(null, checking = true, at = null).headline)
        assertEquals("Not checked yet", card(null, checking = false, at = null).headline)
        val again = card(online(40), checking = true)
        assertTrue("the old answer stays visible", again.headline.startsWith("Online"))
        assertTrue(again.updating)
        assertEquals("Checked 2 minutes ago", ServerCards.of(ServerView(server, false, online(40), now - 125_000), now).details.last())
    }

    @Test fun friendsAreOnlineOnlyWhenAServerListsThem() {
        fun line(p: Presence?, checking: Boolean = false) = PresenceText.of(p, checking)
        assertEquals(PresenceLine("Online on Home, Far", Tone.GOOD), line(Presence.Seen(listOf("Home", "Far"))))
        assertEquals(PresenceLine("Online on Home", Tone.GOOD), line(Presence.Seen(listOf("Home")), checking = true))
        assertEquals(PresenceLine("Checking…", Tone.NEUTRAL), line(Presence.NotSeen, checking = true))
        assertEquals(PresenceLine("Not checked yet", Tone.NEUTRAL), line(null))
        assertEquals(PresenceLine("Not seen online", Tone.NEUTRAL), line(Presence.NotSeen))
        assertEquals(PresenceLine("Unknown · add a server to look on", Tone.WARN), line(Presence.Unknown(UnknownReason.NO_SERVERS)))
        assertEquals(PresenceLine("Unknown · no server answered", Tone.WARN), line(Presence.Unknown(UnknownReason.NONE_ANSWERED)))
        assertEquals(PresenceLine("Unknown · the servers do not show who is on", Tone.WARN), line(Presence.Unknown(UnknownReason.LISTS_HIDDEN)))
        assertTrue(PresenceText.HONEST_NOTE.contains("does not mean offline"))
    }

    @Test fun theFriendsListPutsOnlineFriendsFirstAndNeverClaimsMore() {
        val checks = listOf(ServerCheck("Home", online(10, names = listOf("zed_z", "Bob_1"))))
        val rows = FriendRows.build(listOf("Alex_1", "Bob_1", "Cy_cy", "zed_z"), 1, checks, false)
        assertEquals(listOf("Bob_1", "zed_z", "Alex_1", "Cy_cy"), rows.map { it.name })
        assertEquals(listOf(true, true, false, false), rows.map { it.online })
        assertEquals("Not seen online", rows[2].line.text)

        val none = FriendRows.build(listOf("Alex_1"), 0, emptyList(), false)
        assertEquals("Unknown · add a server to look on", none.single().line.text)
        assertFalse(none.single().online)

        val noneButBusy = FriendRows.build(listOf("Alex_1"), 0, emptyList(), true)
        assertEquals("with no server there is nothing to wait for", "Unknown · add a server to look on", noneButBusy.single().line.text)

        val before = FriendRows.build(listOf("Alex_1"), 2, emptyList(), false)
        assertEquals("Not checked yet", before.single().line.text)
        val during = FriendRows.build(listOf("Alex_1"), 2, emptyList(), true)
        assertEquals("Checking…", during.single().line.text)

        val partial = FriendRows.build(listOf("Alex_1", "Bob_1"), 2, listOf(ServerCheck("Home", online(10, names = listOf("Bob_1")))), true)
        assertEquals("still looking: not seen yet is not 'not seen'", "Checking…", partial.first { it.name == "Alex_1" }.line.text)
        assertEquals("Online on Home", partial.first { it.name == "Bob_1" }.line.text)

        assertEquals(emptyList<FriendRow>(), FriendRows.build(emptyList(), 1, checks, false))
    }
}
