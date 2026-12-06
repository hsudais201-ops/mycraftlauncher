package com.mf.minecraftlauncher.core

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class FeatureInstallerTest {
    private lateinit var home: File
    private lateinit var store: StoreFixture
    private lateinit var rig: Rig

    @Before fun setUp() {
        home = Rig.newHome()
        store = StoreFixture()
        rig = Rig(home, store)
    }

    @After fun tearDown() { store.close(); home.deleteRecursively() }

    private fun entryOf(json: com.google.gson.JsonObject): CatalogEntry {
        store.publishCatalog(json)
        return CatalogParser.parse(String(java.net.URL(store.baseUrl + "catalog.json").readBytes())).single()
    }

    private fun refused(entry: CatalogEntry): String = try {
        rig.installer.install(entry)
        fail("installed ${entry.id}")
        ""
    } catch (e: FeatureException) {
        e.message ?: ""
    }

    private fun assertNothingLeft(id: String) {
        assertFalse("not listed", rig.installed.isInstalled(id))
        assertFalse(File(rig.root, id).exists())
        assertFalse(File(rig.root, "$id.new").exists())
        assertEquals("no download copy kept", emptyList<String>(), File(home, "cache/packages").list()?.filter { it.endsWith(".zip") }.orEmpty())
    }

    @Test fun installsAFeatureWithItsFilesAndRemembersIt() {
        val entry = entryOf(store.publish("alpha"))
        val steps = ArrayList<FeatureProgress>()
        val feature = rig.installer.install(entry, { steps.add(it) })
        assertEquals(Feature("alpha", "Feature alpha", "Does things for alpha", "1.0.0", "test_screen", "icon.png"), feature)
        assertTrue(File(rig.root, "alpha/manifest.json").isFile)
        assertArrayEquals(TEST_PNG, File(rig.root, "alpha/icon.png").readBytes())
        assertTrue(rig.installed.isInstalled("alpha"))
        assertEquals("1.0.0", rig.installed.versionOf("alpha"))
        assertFalse(File(rig.root, "alpha.new").exists())
        assertEquals(emptyList<String>(), File(home, "cache/packages").list()?.filter { it.endsWith(".zip") }.orEmpty())
        assertTrue("progress was reported", steps.isNotEmpty())
        assertEquals(FeaturePhase.INSTALLING, steps.last().phase)
        assertTrue(steps.filter { it.phase == FeaturePhase.DOWNLOADING }.all { it.bytesDone <= it.bytesTotal })
    }

    @Test fun theFeatureIsStillThereAfterARestart() {
        rig.installer.install(entryOf(store.publish("alpha")))
        val restarted = Rig(home, store)
        val item = restarted.installed.get("alpha")!!
        assertEquals("Feature alpha", item.feature.name)
        assertEquals("test_screen", item.feature.entryScreen)
        assertTrue(item.iconFile.isFile)
        assertTrue(item.installedAtMs > 0)
        assertEquals(listOf("alpha"), restarted.installed.list().map { it.feature.id })
    }

    @Test fun aScreenTheLauncherDoesNotKnowIsRefusedBeforeDownloading() {
        val entry = entryOf(store.publish("alpha", screen = "mystery"))
        val before = store.hits.get()
        assertTrue(refused(entry).contains("newer version"))
        assertEquals("nothing was downloaded", before, store.hits.get())
        assertNothingLeft("alpha")
    }

    @Test fun aPackageWithTheWrongChecksumIsRefusedAndDeleted() {
        val entry = entryOf(store.publish("alpha", declaredSha = "0".repeat(64)))
        assertTrue(refused(entry).contains("SHA-256"))
        assertNothingLeft("alpha")
    }

    @Test fun aPackageThatWasChangedAfterPublishingIsRefused() {
        val entry = entryOf(store.publish("alpha"))
        store.put("packages/alpha-1.0.0.zip", goodPackage("alpha", extra = listOf("extra.txt" to "x".toByteArray())))
        refused(entry)
        assertNothingLeft("alpha")
    }

    @Test fun aPackageOfTheWrongSizeIsRefused() {
        val json = store.publish("alpha")
        json.addProperty("packageSize", json.get("packageSize").asLong + 10)
        refused(entryOf(json))
        assertNothingLeft("alpha")
    }

    @Test fun aServerThatIsDownIsReportedAndLeavesNothing() {
        val entry = entryOf(store.publish("alpha"))
        store.down.set(true)
        assertTrue(refused(entry).contains("Could not download"))
        assertNothingLeft("alpha")
    }

    private fun trap(vararg files: Pair<String, ByteArray>): CatalogEntry {
        val bytes = zipOf("manifest.json" to manifestJson("alpha").toByteArray(), "icon.png" to TEST_PNG, *files)
        return entryOf(store.publish("alpha", bytes))
    }

    @Test fun filesThatTryToLeaveTheFolderAreRefused() {
        for (name in listOf("../evil.txt", "../../evil.txt", "a/../../evil.txt", "/abs/evil.txt", "..", "a\\evil.txt", "x/./y.txt", "x//y.txt")) {
            val message = refused(trap(name to "x".toByteArray()))
            assertTrue("$name: $message", message.contains("unsafe") || message.contains("leaves"))
            assertFalse(File(rig.root.parentFile, "evil.txt").exists())
            assertFalse(File(rig.root, "evil.txt").exists())
            assertFalse(File(home, "evil.txt").exists())
            assertNothingLeft("alpha")
        }
    }

    @Test fun aDataFolderInThePackageIsRefused() {
        for (name in listOf("data/x.txt", "data/", "data")) {
            assertTrue(name, refused(trap(name to ByteArray(0))).contains("data folder"))
            assertNothingLeft("alpha")
        }
    }

    @Test fun aPackageWithTooManyFilesIsRefused() {
        val many = (1..70).map { "f$it.txt" to "x".toByteArray() }
        assertTrue(refused(trap(*many.toTypedArray())).contains("too many"))
        assertNothingLeft("alpha")
    }

    @Test fun aSinglePackedFileThatIsFarTooBigIsRefused() {
        assertTrue(refused(trap("big.bin" to ByteArray(5 * 1024 * 1024))).contains("larger"))
        assertNothingLeft("alpha")
    }

    @Test fun aPackageThatUnpacksToTooMuchIsRefused() {
        val files = (1..9).map { "part$it.bin" to ByteArray(1024 * 1024) }
        assertTrue(refused(trap(*files.toTypedArray())).contains("larger"))
        assertNothingLeft("alpha")
    }

    @Test fun aPackageWithoutManifestIcon_orWithABadOneIsRefused() {
        val noManifest = entryOf(store.publish("alpha", zipOf("icon.png" to TEST_PNG)))
        assertTrue(refused(noManifest).contains("no manifest"))
        val noIcon = entryOf(store.publish("alpha", zipOf("manifest.json" to manifestJson("alpha").toByteArray())))
        assertTrue(refused(noIcon).contains("icon"))
        val bigIcon = entryOf(store.publish("alpha", zipOf("manifest.json" to manifestJson("alpha").toByteArray(), "icon.png" to ByteArray(300 * 1024))))
        assertTrue(refused(bigIcon).contains("icon"))
        val broken = entryOf(store.publish("alpha", zipOf("manifest.json" to "{ nope".toByteArray(), "icon.png" to TEST_PNG)))
        assertTrue(refused(broken).contains("damaged"))
        val notZip = entryOf(store.publish("alpha", "this is not a zip file".toByteArray()))
        refused(notZip)
        assertNothingLeft("alpha")
    }

    @Test fun aManifestThatDisagreesWithTheCatalogIsRefused() {
        val cases = listOf(
            manifestJson("other"),
            manifestJson("alpha", version = "9.9.9"),
            manifestJson("alpha", screen = "other_screen"),
            manifestJson("alpha", name = "Another name"),
            manifestJson("alpha", description = "Another description")
        )
        for (manifest in cases) {
            val entry = entryOf(store.publish("alpha", zipOf("manifest.json" to manifest.toByteArray(), "icon.png" to TEST_PNG)))
            assertTrue(manifest, refused(entry).contains("does not match"))
            assertNothingLeft("alpha")
        }
    }

    @Test fun anUpdateKeepsWhatTheFeatureSaved() {
        rig.installer.install(entryOf(store.publish("alpha")))
        val data = File(rig.installed.get("alpha")!!.dataDir, "saved/list.json")
        data.parentFile.mkdirs()
        data.writeText("my data")
        val v2 = entryOf(store.publish("alpha", goodPackage("alpha", version = "1.1.0"), version = "1.1.0"))
        rig.installer.install(v2)
        assertEquals("1.1.0", rig.installed.versionOf("alpha"))
        assertEquals("my data", data.readText())
        assertEquals(listOf("alpha"), rig.installed.list().map { it.feature.id })
        assertFalse(File(rig.root, ".alpha.old").exists())
    }

    @Test fun aFailedUpdateLeavesTheOldVersionWorking() {
        rig.installer.install(entryOf(store.publish("alpha")))
        val bad = entryOf(store.publish("alpha", goodPackage("alpha", version = "1.1.0"), version = "1.1.0", declaredSha = "1".repeat(64)))
        refused(bad)
        assertEquals("1.0.0", rig.installed.versionOf("alpha"))
        assertTrue(File(rig.root, "alpha/manifest.json").isFile)
        assertFalse(File(rig.root, "alpha.new").exists())
    }

    @Test fun cancellingWhileDownloadingLeavesNothing() {
        val big = goodPackage("alpha", extra = listOf("blob.bin" to ByteArray(600_000) { (it * 7919 % 251).toByte() }))
        val entry = entryOf(store.publish("alpha", big))
        store.gatePath = entry.packagePath
        val pool = Executors.newSingleThreadExecutor()
        try {
            var cancelled = false
            val outcome = AtomicReference<Throwable?>()
            val done = CountDownLatch(1)
            pool.execute {
                try { rig.installer.install(entry, {}, { cancelled }) } catch (e: Throwable) { outcome.set(e) }
                done.countDown()
            }
            assertTrue(store.gateReached.await(5, TimeUnit.SECONDS))
            cancelled = true
            store.gateOpen.countDown()
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertTrue(outcome.get().toString(), outcome.get() is DownloadCancelledException)
            assertNothingLeft("alpha")
        } finally {
            store.gateOpen.countDown()
            pool.shutdownNow()
        }
    }

    @Test fun leftoversOfACrashedInstallDoNotGetInTheWay() {
        File(rig.root, "alpha.new").mkdirs()
        File(rig.root, "alpha.new/junk.txt").writeText("junk")
        val entry = entryOf(store.publish("alpha"))
        rig.installer.install(entry)
        assertTrue(rig.installed.isInstalled("alpha"))
        assertFalse(File(rig.root, "alpha/junk.txt").exists())
    }

    @Test fun twoFeaturesCanBeInstalledOneAfterTheOther() {
        val a = store.publish("alpha"); val b = store.publish("beta")
        store.publishCatalog(a, b)
        val entries = rig.catalog.load().entries
        entries.forEach { rig.installer.install(it) }
        assertEquals(listOf("alpha", "beta"), rig.installed.list().map { it.feature.id })
    }
}

class InstalledFeaturesTest {
    private lateinit var home: File
    private lateinit var store: StoreFixture
    private lateinit var rig: Rig

    @Before fun setUp() {
        home = Rig.newHome()
        store = StoreFixture()
        rig = Rig(home, store)
    }

    @After fun tearDown() { store.close(); home.deleteRecursively() }

    private fun install(id: String, name: String = "Feature $id"): Feature {
        val entry = CatalogParser.parse(run {
            store.publishCatalog(store.publish(id, zipOf("manifest.json" to manifestJson(id, name = name).toByteArray(), "icon.png" to TEST_PNG), name = name))
            String(java.net.URL(store.baseUrl + "catalog.json").readBytes())
        }).single()
        return rig.installer.install(entry)
    }

    @Test fun nothingIsInstalledAtFirst() {
        assertEquals(emptyList<InstalledFeature>(), rig.installed.list())
        assertFalse(rig.installed.isInstalled("alpha"))
        assertNull(rig.installed.versionOf("alpha"))
        assertNull(rig.installed.get("alpha"))
    }

    @Test fun theListIsSortedByNameWithoutRegardToCapitals() {
        install("a1", "zebra"); install("b1", "Apple"); install("c1", "mango"); install("d1", "apple")
        assertEquals(listOf("Apple", "apple", "mango", "zebra"), rig.installed.list().map { it.feature.name })
    }

    @Test fun removingDeletesTheFilesAndTheDataAndTheListChangesAtOnce() {
        install("alpha"); install("beta")
        val dataFile = File(rig.installed.get("alpha")!!.dataDir, "deep/er/file.txt")
        dataFile.parentFile.mkdirs(); dataFile.writeText("data")
        val result = rig.installed.remove("alpha")
        assertEquals(FeatureRemoval("alpha", false), result)
        assertEquals(listOf("beta"), rig.installed.list().map { it.feature.id })
        assertFalse(rig.installed.isInstalled("alpha"))
        assertFalse(File(rig.root, "alpha").exists())
        assertFalse(File(rig.root, ".alpha.deleting").exists())
        assertFalse(dataFile.exists())
        assertTrue("the other feature is untouched", File(rig.root, "beta/manifest.json").isFile)
    }

    @Test fun aRemovedFeatureStaysRemovedAfterARestart() {
        install("alpha"); install("beta")
        rig.installed.remove("alpha")
        val restarted = Rig(home, store)
        assertEquals(listOf("beta"), restarted.installed.list().map { it.feature.id })
    }

    @Test fun removingTheLastFeatureLeavesAnEmptyList() {
        install("alpha")
        rig.installed.remove("alpha")
        assertEquals(emptyList<InstalledFeature>(), Rig(home, store).installed.list())
    }

    @Test fun removingSomethingThatIsNotInstalledIsAnError() {
        try { rig.installed.remove("alpha"); fail() } catch (e: FeatureException) { assertTrue(e.message!!.contains("not installed")) }
        install("alpha")
        rig.installed.remove("alpha")
        try { rig.installed.remove("alpha"); fail() } catch (e: FeatureException) { }
    }

    @Test fun aRemovedFeatureCanBeInstalledAgainWithoutOldData() {
        install("alpha")
        val old = File(rig.installed.get("alpha")!!.dataDir, "x.txt")
        old.parentFile.mkdirs(); old.writeText("old")
        rig.installed.remove("alpha")
        install("alpha")
        assertTrue(rig.installed.isInstalled("alpha"))
        assertFalse(old.exists())
    }

    @Test fun aCrashDuringRemovalIsCleanedUpAtTheNextStart() {
        install("alpha")
        // the folder was renamed away but the list was not written yet
        File(rig.root, "alpha").renameTo(File(rig.root, ".alpha.deleting"))
        val restarted = Rig(home, store)
        assertEquals(emptyList<InstalledFeature>(), restarted.installed.list())
        assertFalse(File(rig.root, ".alpha.deleting").exists())
        assertFalse("the list on disk was corrected", File(rig.root, "installed.json").readText().contains("alpha"))
    }

    @Test fun aFeatureWhoseFolderWasDeletedByHandIsNotListed() {
        install("alpha"); install("beta")
        File(rig.root, "alpha").deleteRecursively()
        assertEquals(listOf("beta"), Rig(home, store).installed.list().map { it.feature.id })
    }

    @Test fun aFeatureWithADamagedManifestIsNotListedButItsFilesAreNotDeleted() {
        install("alpha")
        File(rig.root, "alpha/manifest.json").writeText("broken")
        File(File(rig.root, "alpha"), "data").mkdirs()
        File(rig.root, "alpha/data/keep.txt").writeText("keep")
        assertEquals(emptyList<InstalledFeature>(), Rig(home, store).installed.list())
        assertTrue(File(rig.root, "alpha/data/keep.txt").isFile)
    }

    @Test fun aManifestForAnotherIdIsNotAccepted() {
        install("alpha")
        File(rig.root, "alpha/manifest.json").writeText(manifestJson("beta"))
        assertEquals(emptyList<InstalledFeature>(), Rig(home, store).installed.list())
    }

    @Test fun aDamagedListIsKeptAsideAndNothingIsDeleted() {
        install("alpha")
        File(rig.root, "installed.json").writeText("{ damaged")
        assertEquals(emptyList<InstalledFeature>(), Rig(home, store).installed.list())
        assertEquals("{ damaged", File(rig.root, "installed.json.broken").readText())
        assertTrue("the feature's files are still there", File(rig.root, "alpha/manifest.json").isFile)
    }

    @Test fun aFolderThatIsNotInTheListIsNotShown() {
        install("alpha")
        File(rig.root, "beta").mkdirs()
        File(rig.root, "beta/manifest.json").writeText(manifestJson("beta"))
        assertEquals(listOf("alpha"), Rig(home, store).installed.list().map { it.feature.id })
    }

    @Test fun leftoverFoldersAreCleanedAtTheNextStart() {
        for (name in listOf("x.new", ".y.deleting", ".z.old")) {
            File(rig.root, "$name/inner").mkdirs()
            File(rig.root, "$name/inner/f.txt").writeText("x")
        }
        install("alpha")
        val restarted = Rig(home, store)
        restarted.installed.list()
        assertEquals(listOf("alpha", "installed.json").sorted(), restarted.root.list()!!.filter { it != "catalog-cache.json" }.sorted())
    }

    @Test fun onlyValidIdsGetAFolder() {
        for (id in listOf("", "..", "a/b", "Upper", "x".repeat(40))) {
            try { rig.installed.dirFor(id); fail("accepted <$id>") } catch (e: IllegalArgumentException) { }
        }
        assertEquals(File(rig.root, "alpha"), rig.installed.dirFor("alpha"))
    }
}

class FeatureJobTest {
    private val direct = Executor { it.run() }
    private val entry = CatalogEntry("alpha", "Alpha", "d", "1.0.0", "test_screen", "i.png", "0".repeat(64), 1, "p.zip", "0".repeat(64), 1)
    private val feature = Feature("alpha", "Alpha", "d", "1.0.0", "test_screen", "icon.png")

    private class Count { var n = 0 }

    @Test fun startsIdle() {
        assertEquals(FeatureJobState.Idle, FeatureJob({ _, _, _ -> feature }, direct).state)
    }

    @Test fun successReportsProgressThenFinished() {
        val seen = ArrayList<FeatureJobState>()
        lateinit var job: FeatureJob
        job = FeatureJob({ _, report, _ ->
            report(FeatureProgress(FeaturePhase.DOWNLOADING, 5, 10))
            report(FeatureProgress(FeaturePhase.INSTALLING, 10, 10))
            feature
        }, direct)
        job.setListener { seen.add(job.state) }
        assertTrue(job.start(entry))
        assertEquals(FeatureJobState.Running("alpha", null, false), seen[0])
        assertEquals(FeatureJobState.Running("alpha", FeatureProgress(FeaturePhase.DOWNLOADING, 5, 10), false), seen[1])
        assertEquals(FeatureJobState.Running("alpha", FeatureProgress(FeaturePhase.INSTALLING, 10, 10), false), seen[2])
        assertEquals(FeatureJobState.Finished("alpha"), seen[3])
        assertEquals(4, seen.size)
    }

    @Test fun problemsBecomeFailedWithTheirMessage() {
        val job = FeatureJob({ _, _, _ -> throw FeatureException("Could not download Alpha: 404") }, direct)
        job.start(entry)
        assertEquals(FeatureJobState.Failed("alpha", "Could not download Alpha: 404"), job.state)
    }

    @Test fun surprisesAreNotHidden() {
        val job = FeatureJob({ _, _, _ -> throw IllegalStateException("boom") }, direct)
        job.start(entry)
        val state = job.state as FeatureJobState.Failed
        assertTrue(state.message, state.message.contains("IllegalStateException") && state.message.contains("boom"))
        val oom = FeatureJob({ _, _, _ -> throw OutOfMemoryError() }, direct)
        oom.start(entry)
        assertTrue((oom.state as FeatureJobState.Failed).message.contains("out of memory"))
    }

    @Test fun cancelledDownloadBecomesCancelled() {
        val job = FeatureJob({ _, _, _ -> throw DownloadCancelledException() }, direct)
        job.start(entry)
        assertEquals(FeatureJobState.Cancelled("alpha"), job.state)
    }

    @Test fun cancelIsSeenByTheRunningJob() {
        val started = CountDownLatch(1); val go = CountDownLatch(1)
        val pool = Executors.newSingleThreadExecutor()
        try {
            val job = FeatureJob({ _, _, isCancelled ->
                started.countDown()
                go.await(5, TimeUnit.SECONDS)
                if (isCancelled()) throw DownloadCancelledException()
                feature
            }, pool)
            job.start(entry)
            assertTrue(started.await(5, TimeUnit.SECONDS))
            job.cancel()
            assertEquals(FeatureJobState.Running("alpha", null, true), job.state)
            go.countDown()
            waitFor { job.state is FeatureJobState.Cancelled }
        } finally { pool.shutdownNow() }
    }

    @Test fun aSecondStartWhileRunningIsRefused() {
        val started = CountDownLatch(1); val go = CountDownLatch(1)
        val runs = Count()
        val pool = Executors.newSingleThreadExecutor()
        try {
            val job = FeatureJob({ _, _, _ -> runs.n++; started.countDown(); go.await(5, TimeUnit.SECONDS); feature }, pool)
            assertTrue(job.start(entry))
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertFalse(job.start(entry.copy(id = "beta")))
            assertEquals(FeatureJobState.Running("alpha", null, false), job.state)
            go.countDown()
            waitFor { job.state is FeatureJobState.Finished }
            assertEquals(1, runs.n)
        } finally { pool.shutdownNow() }
    }

    @Test fun acknowledgeClearsEndedJobsOnly() {
        val job = FeatureJob({ _, _, _ -> throw FeatureException("bad") }, direct)
        job.start(entry)
        job.acknowledge()
        assertEquals(FeatureJobState.Idle, job.state)
        job.cancel()
        assertEquals(FeatureJobState.Idle, job.state)
        val started = CountDownLatch(1); val go = CountDownLatch(1)
        val pool = Executors.newSingleThreadExecutor()
        try {
            val running = FeatureJob({ _, _, _ -> started.countDown(); go.await(5, TimeUnit.SECONDS); feature }, pool)
            running.start(entry)
            assertTrue(started.await(5, TimeUnit.SECONDS))
            running.acknowledge()
            assertTrue(running.state is FeatureJobState.Running)
            go.countDown()
            waitFor { running.state is FeatureJobState.Finished }
        } finally { pool.shutdownNow() }
    }

    @Test fun theCancelFlagDoesNotLeakIntoTheNextJob() {
        val seen = ArrayList<Boolean>()
        var first = true
        val job = FeatureJob({ _, _, isCancelled ->
            if (first) { first = false; throw DownloadCancelledException() }
            seen.add(isCancelled()); feature
        }, direct)
        job.start(entry); job.cancel(); job.acknowledge()
        job.start(entry)
        assertEquals(listOf(false), seen)
    }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition()) {
            if (System.nanoTime() > end) fail("timed out")
            Thread.sleep(5)
        }
    }
}

class StoreIconsTest {
    private lateinit var home: File
    private lateinit var store: StoreFixture
    private lateinit var rig: Rig

    @Before fun setUp() { home = Rig.newHome(); store = StoreFixture(); rig = Rig(home, store) }
    @After fun tearDown() { store.close(); home.deleteRecursively() }

    private fun entry(json: com.google.gson.JsonObject): CatalogEntry {
        store.publishCatalog(json)
        return CatalogParser.parse(String(java.net.URL(store.baseUrl + "catalog.json").readBytes())).single()
    }

    @Test fun anIconIsDownloadedCheckedAndKept() {
        val e = entry(store.publish("alpha"))
        val file = rig.icons.get(e)!!
        assertArrayEquals(TEST_PNG, file.readBytes())
        val hits = store.hits.get()
        assertEquals(file, rig.icons.get(e))
        assertEquals("the second look needs no download", hits, store.hits.get())
    }

    @Test fun anIconThatDoesNotMatchTheCatalogIsNotUsed() {
        val json = store.publish("alpha")
        json.addProperty("iconSha256", "2".repeat(64))
        assertNull(rig.icons.get(entry(json)))
    }

    @Test fun withoutConnectionThereIsNoIconAndNoCrash() {
        val e = entry(store.publish("alpha"))
        store.down.set(true)
        assertNull(rig.icons.get(e))
    }
}
