package com.mf.minecraftlauncher.core

import com.google.gson.JsonObject
import java.io.File
import java.net.URL
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class FeatureCatalogParserTest {
    private val store = StoreFixture()
    @After fun stop() { store.close() }

    private fun valid(id: String = "alpha") = store.publish(id)
    private fun catalogOf(vararg entries: JsonObject): String {
        store.publishCatalog(*entries)
        return String(storeBytes("catalog.json"))
    }

    private fun storeBytes(path: String): ByteArray = java.net.URL(store.baseUrl + path).readBytes()

    private fun refused(text: String): String = try {
        CatalogParser.parse(text)
        fail("accepted: ${text.take(200)}")
        ""
    } catch (e: CatalogException) {
        e.message ?: ""
    }

    private fun with(edit: JsonObject.() -> Unit): String {
        val entry = valid()
        entry.edit()
        return catalogOf(entry)
    }

    @Test fun aGoodCatalogIsRead() {
        val entries = CatalogParser.parse(catalogOf(valid("alpha"), valid("beta-2")))
        assertEquals(listOf("alpha", "beta-2"), entries.map { it.id })
        val e = entries[0]
        assertEquals("Feature alpha", e.name)
        assertEquals("1.0.0", e.version)
        assertEquals("test_screen", e.entryScreen)
        assertEquals("packages/alpha-1.0.0.zip", e.packagePath)
        assertEquals("icons/alpha.png", e.iconPath)
        assertEquals(64, e.packageSha256.length)
        assertTrue(e.packageSize > 0 && e.iconSize > 0)
    }

    @Test fun anEmptyListIsFine() {
        assertEquals(0, CatalogParser.parse(catalogOf()).size)
    }

    @Test fun textThatIsNotACatalogIsRefused() {
        for (text in listOf("", "not json", "[]", "\"x\"", "{}", "{\"schema\":1}", "{\"schema\":2,\"features\":[]}", "{\"schema\":\"1\",\"features\":[]}")) {
            refused(text)
        }
    }

    @Test fun aListThatIsTooBigIsRefusedEvenWhenItIsOtherwiseFine() {
        val big = catalogOf(valid()) + " ".repeat(CatalogParser.MAX_BYTES)
        assertTrue(refused(big), refused(big).contains("too large"))
    }

    @Test fun aListThatIsTooBigIsRefused() {
        refused(" ".repeat(CatalogParser.MAX_BYTES + 1))
        val many = (1..CatalogParser.MAX_ENTRIES + 1).map { valid("f$it") }
        refused(catalogOf(*many.toTypedArray()))
        assertEquals(CatalogParser.MAX_ENTRIES, CatalogParser.parse(catalogOf(*many.take(CatalogParser.MAX_ENTRIES).toTypedArray())).size)
    }

    @Test fun anEntryThatIsNotAnObjectIsRefused() {
        refused("{\"schema\":1,\"features\":[1]}")
        refused("{\"schema\":1,\"features\":[\"x\"]}")
        refused("{\"schema\":1,\"features\":[null]}")
    }

    @Test fun oneBadEntryRefusesTheWholeList() {
        val good = valid("good")
        val bad = valid("bad")
        bad.addProperty("version", "x")
        refused(catalogOf(good, bad))
    }

    @Test fun twoEntriesWithTheSameIdAreRefused() {
        assertTrue(refused(catalogOf(valid("same"), valid("same"))).contains("twice"))
    }

    @Test fun badIdsAreRefused() {
        for (id in listOf("", "Upper", "has space", "../x", "a/b", "-start", "x".repeat(33), "dot.dot", "ünï", "a\nb")) {
            refused(with { addProperty("id", id) })
        }
        refused(with { remove("id") })
        refused(with { addProperty("id", 5) })
    }

    @Test fun namesAndDescriptionsAreChecked() {
        for (name in listOf("", "   ", "x".repeat(FeatureRules.MAX_NAME + 1), "two\nlines", "tab\there", "bell\u0007")) {
            refused(with { addProperty("name", name) })
        }
        for (description in listOf("", "x".repeat(FeatureRules.MAX_DESCRIPTION + 1), "two\nlines")) {
            refused(with { addProperty("description", description) })
        }
        refused(with { remove("name") })
        refused(with { remove("description") })
        // the longest allowed ones are fine
        CatalogParser.parse(with { addProperty("name", "x".repeat(FeatureRules.MAX_NAME)); addProperty("description", "y".repeat(FeatureRules.MAX_DESCRIPTION)) })
    }

    @Test fun versionsAndScreensAreChecked() {
        for (v in listOf("", "1", "v1.0", "1.0.0.0.0", "1..0", "1.0-beta", "99999.0", "1.a")) refused(with { addProperty("version", v) })
        for (v in listOf("1.0", "0.0.1", "1.2.3.4", "9999.9999")) CatalogParser.parse(with { addProperty("version", v) })
        for (s in listOf("", "Has Caps", "_start", "a-b", "x".repeat(41), "a/b")) refused(with { addProperty("entryScreen", s) })
        CatalogParser.parse(with { addProperty("entryScreen", "server_stats") })
    }

    @Test fun addressesMustBeSafePathsBelowTheStore() {
        for (p in listOf("../x.zip", "/abs.zip", "a//b.zip", "a/../b.zip", "x.exe", "x", "a\\b.zip", "a%2e%2e/b.zip", "a b.zip", "ä.zip", "?x.zip", "a/./b.zip", "x".repeat(120) + ".zip")) {
            refused(with { addProperty("package", p) })
        }
        for (p in listOf("../x.png", "/abs.png", "x.gif", "x.png.exe", "")) {
            refused(with { addProperty("icon", p) })
        }
        CatalogParser.parse(with { addProperty("package", "deep/er/pack_age-1.zip") })
    }

    @Test fun sizesAreChecked() {
        for (s in listOf(0L, -1L, FeatureRules.MAX_PACKAGE_BYTES + 1)) refused(with { addProperty("packageSize", s) })
        for (s in listOf(0L, -5L, FeatureRules.MAX_ICON_BYTES + 1)) refused(with { addProperty("iconSize", s) })
        refused(with { addProperty("packageSize", "100") })
        refused(with { remove("packageSize") })
        CatalogParser.parse(with { addProperty("packageSize", FeatureRules.MAX_PACKAGE_BYTES); addProperty("iconSize", FeatureRules.MAX_ICON_BYTES) })
    }

    @Test fun checksumsMustBeLowerCaseSha256() {
        for (h in listOf("", "abc", "g".repeat(64), "A".repeat(64), "a".repeat(63), "a".repeat(65))) {
            refused(with { addProperty("packageSha256", h) })
            refused(with { addProperty("iconSha256", h) })
        }
        refused(with { remove("packageSha256") })
        refused(with { remove("iconSha256") })
    }
}

class StoreUrlPolicyTest {
    private val base = "https://raw.example.org/owner/repo/main/store/"
    private val policy = StoreUrlPolicy(base)
    private fun ok(url: String) = policy.isAllowed(URL(url))

    @Test fun addressesBelowTheStoreAreAllowed() {
        assertTrue(ok(base + "catalog.json"))
        assertTrue(ok(base + "packages/a-1.0.0.zip"))
        assertTrue(ok("https://RAW.example.org/owner/repo/main/store/x.png"))
        assertTrue(ok("https://raw.example.org:443/owner/repo/main/store/x.png"))
    }

    @Test fun everythingElseIsRefused() {
        assertFalse("the folder itself", ok(base))
        assertFalse(ok("http://raw.example.org/owner/repo/main/store/x.png"))
        assertFalse(ok("https://evil.example.org/owner/repo/main/store/x.png"))
        assertFalse(ok("https://raw.example.org.evil.example/owner/repo/main/store/x.png"))
        assertFalse(ok("https://raw.example.org:8443/owner/repo/main/store/x.png"))
        assertFalse(ok("https://user@raw.example.org/owner/repo/main/store/x.png"))
        assertFalse(ok("https://raw.example.org/owner/repo/main/storeX/x.png"))
        assertFalse(ok("https://raw.example.org/owner/repo/main/other/x.png"))
        assertFalse(ok("https://raw.example.org/owner/other/main/store/x.png"))
        assertFalse(ok("https://raw.example.org/owner/repo/main/store/../x.png"))
        assertFalse(ok("https://raw.example.org/owner/repo/main/store/%2e%2e/x.png"))
        assertFalse(ok("https://raw.example.org/owner/repo/main/store//x.png"))
        assertFalse(ok("https://raw.example.org/owner/repo/main/store/x.png?a=b"))
        assertFalse(ok("https://raw.example.org/owner/repo/main/store/x.png#frag"))
        assertFalse(ok("https://raw.example.org/owner/repo/main/store/a\\b.png"))
    }

    @Test fun theStoreAddressItselfMustBeHttpsAndEndWithASlash() {
        for (bad in listOf("http://raw.example.org/store/", "https://raw.example.org/store", "not a url", "")) {
            try { StoreUrlPolicy(bad); fail("accepted $bad") } catch (e: IllegalArgumentException) { }
        }
    }
}

class CatalogRepositoryTest {
    private lateinit var home: File
    private lateinit var store: StoreFixture
    private lateinit var rig: Rig

    @Before fun setUp() {
        home = Rig.newHome()
        store = StoreFixture()
        rig = Rig(home, store)
    }

    @After fun tearDown() { store.close(); home.deleteRecursively() }

    @Test fun theListComesFromTheInternetAndIsKeptForLater() {
        store.publishCatalog(store.publish("alpha"), store.publish("beta"))
        val result = rig.catalog.load()
        assertFalse(result.fromCache)
        assertNull(result.problem)
        assertEquals(listOf("alpha", "beta"), result.entries.map { it.id })
        assertTrue(File(home, "features/catalog-cache.json").isFile)
        assertFalse("no staging file is left", File(home, "cache/catalog/catalog.new").exists())
    }

    @Test fun withoutConnectionTheSavedListIsUsed() {
        store.publishCatalog(store.publish("alpha"))
        rig.catalog.load()
        store.down.set(true)
        val result = rig.catalog.load()
        assertTrue(result.fromCache)
        assertEquals(listOf("alpha"), result.entries.map { it.id })
        assertNotNull(result.problem)
        assertTrue(result.savedAtMs > 0)
    }

    @Test fun theSavedListSurvivesARestart() {
        store.publishCatalog(store.publish("alpha"))
        rig.catalog.load()
        store.down.set(true)
        val restarted = Rig(home, store)
        val result = restarted.catalog.load()
        assertTrue(result.fromCache)
        assertEquals(listOf("alpha"), result.entries.map { it.id })
    }

    @Test fun withoutConnectionAndWithoutASavedListThereIsAnError() {
        store.publishCatalog(store.publish("alpha"))
        store.down.set(true)
        try {
            rig.catalog.load()
            fail("returned a list from nowhere")
        } catch (e: CatalogException) {
            assertTrue(e.message!!, e.message!!.contains("could not be reached"))
        }
    }

    @Test fun aNewerListReplacesTheSavedOne() {
        store.publishCatalog(store.publish("alpha"))
        rig.catalog.load()
        store.publishCatalog(store.publish("alpha"), store.publish("beta"))
        assertEquals(2, rig.catalog.load().entries.size)
        store.down.set(true)
        assertEquals(2, rig.catalog.load().entries.size)
    }

    @Test fun aBrokenDownloadNeverReplacesAGoodSavedList() {
        store.publishCatalog(store.publish("alpha"))
        rig.catalog.load()
        val before = File(home, "features/catalog-cache.json").readText()
        store.put("catalog.json", "{\"schema\":1,\"features\":[{\"id\":\"BAD\"}]}".toByteArray())
        val result = rig.catalog.load()
        assertTrue(result.fromCache)
        assertEquals(listOf("alpha"), result.entries.map { it.id })
        assertEquals(before, File(home, "features/catalog-cache.json").readText())
    }

    @Test fun aBrokenListWithoutASavedOneIsAnError() {
        store.put("catalog.json", "garbage".toByteArray())
        try { rig.catalog.load(); fail() } catch (e: CatalogException) { assertNotNull(e.message) }
        assertFalse(File(home, "features/catalog-cache.json").exists())
    }

    @Test fun aDamagedSavedListIsNotUsed() {
        store.publishCatalog(store.publish("alpha"))
        rig.catalog.load()
        File(home, "features/catalog-cache.json").writeText("{ damaged")
        store.down.set(true)
        try { rig.catalog.load(); fail() } catch (e: CatalogException) { }
    }

    @Test fun aMissingListIsAnError() {
        // nothing published: the server answers 404
        try { rig.catalog.load(); fail() } catch (e: CatalogException) { assertTrue(e.message!!.contains("404")) }
    }

    @Test fun aHugeListIsNotDownloadedInFull() {
        store.put("catalog.json", ByteArray(CatalogParser.MAX_BYTES * 2) { ' '.code.toByte() })
        try { rig.catalog.load(); fail() } catch (e: CatalogException) { }
    }

    @Test fun cancellingStopsTheLoad() {
        store.publishCatalog(store.publish("alpha"))
        try { rig.catalog.load { true }; fail() } catch (e: CatalogException) { assertEquals("Cancelled", e.message) }
    }
}
