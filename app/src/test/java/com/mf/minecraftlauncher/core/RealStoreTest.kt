package com.mf.minecraftlauncher.core

import java.io.File
import java.util.zip.ZipFile
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * The store folder that is committed in the repository (the real catalog, the real packages and icons), served over HTTP on
 * this machine and installed with the real installer. What the phone would do with the published store, minus the internet.
 */
class RealStoreTest {
    private lateinit var store: StoreFixture
    private lateinit var home: File
    private val screens = setOf("server_stats", "social_hub")

    private fun storeDir(): File {
        System.getenv("STORE_DIR")?.let { return File(it) }
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val candidate = File(dir, "store")
            if (File(candidate, "catalog.json").isFile) return candidate
            dir = dir.parentFile
        }
        fail("store/catalog.json not found above ${System.getProperty("user.dir")}")
        throw AssertionError()
    }

    @Before fun setUp() {
        store = StoreFixture()
        home = Rig.newHome()
        val dir = storeDir()
        for (sub in listOf("packages", "icons")) {
            for (file in File(dir, sub).listFiles()!!) store.put("$sub/${file.name}", file.readBytes())
        }
        store.put("catalog.json", File(dir, "catalog.json").readBytes())
    }

    @After fun tearDown() {
        store.close()
        home.deleteRecursively()
    }

    private val direct = java.util.concurrent.Executor { it.run() }

    @Test fun theCommittedCatalogIsAcceptedByTheLauncherAndListsTheTwoBuiltInFeatures() {
        val rig = Rig(home, store, screens)
        val result = rig.catalog.load { false }
        assertFalse(result.fromCache)
        assertEquals(listOf("server-stats", "social-hub"), result.entries.map { it.id })
        assertEquals(listOf("Server Stats", "Social Hub"), result.entries.map { it.name })
        assertEquals(listOf("server_stats", "social_hub"), result.entries.map { it.entryScreen })
    }

    @Test fun bothFeaturesInstallOpenAndDeleteWithTheCommittedPackages() {
        val rig = Rig(home, store, screens)
        val job = FeatureJob({ e, p, c -> rig.installer.install(e, p, c) }, direct)
        val menu = FeaturesMenu(rig.installed)
        val controller = FeatureStoreController({ c -> rig.catalog.load(c) }, rig.installed, job, direct)
        controller.attach { }
        controller.open()
        val rows = (controller.state as StoreState.Ready).rows
        assertEquals(2, rows.size)
        assertTrue(rows.all { it.status == RowStatus.Available })

        // the icons the store shows before installing are the real, verified PNGs
        for (row in rows) {
            val icon = rig.icons.get(row.entry)!!
            assertEquals(row.entry.iconSha256, sha256(icon.readBytes()))
            assertTrue(icon.readBytes().take(8) == listOf<Byte>(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        }

        assertTrue(controller.install("server-stats"))
        assertEquals("Server Stats installed.", controller.takeResultMessage())
        assertTrue(controller.install("social-hub"))
        assertEquals("Social Hub installed.", controller.takeResultMessage())
        assertTrue((controller.state as StoreState.Ready).rows.all { it.status == RowStatus.Installed })

        val items = menu.rows().filterIsInstance<MenuRow.Item>().map { it.installed }
        assertEquals(listOf("server-stats", "social-hub"), items.map { it.feature.id })
        assertEquals(MenuAction.OpenFeature("server-stats", "server_stats"), menu.tap(menu.rows()[1]))
        assertEquals(MenuAction.OpenFeature("social-hub", "social_hub"), menu.tap(menu.rows()[2]))
        for (item in items) {
            assertTrue(File(item.dir, "manifest.json").isFile)
            assertTrue(item.iconFile.isFile)
            assertEquals(2, item.dir.listFiles()!!.size) // manifest and icon; data/ appears when the feature saves something
        }

        // after a restart
        val again = Rig(home, store, screens)
        assertEquals(listOf("server-stats", "social-hub"), again.installed.list().map { it.feature.id })

        // delete both
        for (id in listOf("server-stats", "social-hub")) {
            assertNotNull(menu.askDelete(id))
            assertTrue(menu.confirmDelete() is DeleteOutcome.Removed)
        }
        assertEquals(listOf<MenuRow>(MenuRow.AddFromStore), menu.rows())
        assertEquals(emptyList<String>(), File(home, "features").listFiles()!!.map { it.name }.filter { it != "installed.json" && it != "catalog-cache.json" })
    }

    @Test fun everyPackageIsExactlyWhatItsCatalogEntrySays() {
        val rig = Rig(home, store, screens)
        for (entry in rig.catalog.load { false }.entries) {
            val bytes = store.fetch(entry.packagePath)
            assertEquals(entry.packageSize.toLong(), bytes.size.toLong())
            assertEquals(entry.packageSha256, sha256(bytes))
            val zip = File(home, "${entry.id}.zip").also { it.writeBytes(bytes) }
            ZipFile(zip).use { z -> assertEquals(listOf("icon.png", "manifest.json"), z.entries().toList().map { it.name }.sorted()) }
        }
    }

    @Test fun aLauncherThatDoesNotKnowTheScreenRefusesTheFeature() {
        val rig = Rig(home, store, setOf("some_other_screen"))
        val job = FeatureJob({ e, p, c -> rig.installer.install(e, p, c) }, direct)
        val controller = FeatureStoreController({ c -> rig.catalog.load(c) }, rig.installed, job, direct)
        controller.attach { }
        controller.open()
        assertTrue(controller.install("server-stats"))
        val status = (controller.state as StoreState.Ready).rows.first { it.entry.id == "server-stats" }.status
        assertTrue("$status", status is RowStatus.Failed && status.message.contains("newer version"))
        assertEquals(emptyList<InstalledFeature>(), rig.installed.list())
    }
}
