package com.mf.minecraftlauncher.core

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A real (very small) PNG, so icons in the tests are what the launcher would get. */
val TEST_PNG: ByteArray = Base64.getDecoder().decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
)

fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

fun manifestJson(
    id: String, name: String = "Feature $id", description: String = "Does things for $id", version: String = "1.0.0",
    screen: String = "test_screen", icon: String = "icon.png"
): String {
    val o = JsonObject()
    o.addProperty("id", id); o.addProperty("name", name); o.addProperty("description", description)
    o.addProperty("version", version); o.addProperty("entryScreen", screen); o.addProperty("icon", icon)
    return o.toString()
}

/** A feature package (zip) with the given files. */
fun zipOf(vararg files: Pair<String, ByteArray>): ByteArray {
    val bytes = ByteArrayOutputStream()
    ZipOutputStream(bytes).use { z ->
        for ((name, content) in files) {
            z.putNextEntry(ZipEntry(name))
            z.write(content)
            z.closeEntry()
        }
    }
    return bytes.toByteArray()
}

/** A package that is right in every way. [extra] is added to the zip. */
fun goodPackage(id: String, version: String = "1.0.0", screen: String = "test_screen", extra: List<Pair<String, ByteArray>> = emptyList()): ByteArray =
    zipOf(*(listOf("manifest.json" to manifestJson(id, version = version, screen = screen).toByteArray(), "icon.png" to TEST_PNG) + extra).toTypedArray())

/**
 * A store on this machine: serves `/store/catalog.json`, packages and icons over real HTTP. [down] makes every answer 503
 * (no connection to the store); [gate] lets a test stop a download halfway.
 */
class StoreFixture : AutoCloseable {
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val files = ConcurrentHashMap<String, ByteArray>()
    val down = AtomicBoolean(false)
    val hits = AtomicInteger()
    @Volatile var gatePath: String? = null
    val gateReached = CountDownLatch(1)
    val gateOpen = CountDownLatch(1)
    val localOnly = UrlPolicy { it.host == "127.0.0.1" }
    val baseUrl: String get() = "http://127.0.0.1:${server.address.port}/store/"

    init {
        server.createContext("/store/") { e ->
            hits.incrementAndGet()
            val path = e.requestURI.path.removePrefix("/store/")
            val body = files[path]
            if (down.get()) {
                e.sendResponseHeaders(503, -1)
            } else if (body == null) {
                e.sendResponseHeaders(404, -1)
            } else if (path == gatePath) {
                e.sendResponseHeaders(200, body.size.toLong())
                val half = body.size / 2
                e.responseBody.write(body, 0, half)
                e.responseBody.flush()
                gateReached.countDown()
                gateOpen.await(10, TimeUnit.SECONDS)
                e.responseBody.write(body, half, body.size - half)
                e.responseBody.close()
            } else {
                e.sendResponseHeaders(200, body.size.toLong())
                e.responseBody.use { it.write(body) }
            }
        }
        server.start()
    }

    fun put(path: String, bytes: ByteArray) { files[path] = bytes }

    /** What the store serves at [path] (for tests that compare it with what was downloaded). */
    fun fetch(path: String): ByteArray = files.getValue(path)

    /** Publishes a package and an icon and returns the catalog entry as JSON. [packageBytes] may be anything (for bad-package tests). */
    fun publish(
        id: String, packageBytes: ByteArray = goodPackage(id), version: String = "1.0.0", screen: String = "test_screen",
        name: String = "Feature $id", description: String = "Does things for $id", declaredSha: String? = null
    ): JsonObject {
        val pkgPath = "packages/$id-$version.zip"
        val iconPath = "icons/$id.png"
        put(pkgPath, packageBytes); put(iconPath, TEST_PNG)
        val o = JsonObject()
        o.addProperty("id", id); o.addProperty("name", name); o.addProperty("description", description)
        o.addProperty("version", version); o.addProperty("entryScreen", screen)
        o.addProperty("icon", iconPath); o.addProperty("iconSha256", sha256(TEST_PNG)); o.addProperty("iconSize", TEST_PNG.size)
        o.addProperty("package", pkgPath); o.addProperty("packageSha256", declaredSha ?: sha256(packageBytes))
        o.addProperty("packageSize", packageBytes.size)
        return o
    }

    fun publishCatalog(vararg entries: JsonObject) {
        val array = JsonArray()
        entries.forEach { array.add(it) }
        val root = JsonObject()
        root.addProperty("schema", 1)
        root.add("features", array)
        put("catalog.json", root.toString().toByteArray())
    }

    override fun close() { server.stop(0) }
}

/** Everything a feature test needs, over temporary folders. A second [Rig] over the same [home] is "the app after a restart". */
class Rig(val home: File, val store: StoreFixture, supported: Set<String> = setOf("test_screen")) {
    val root = File(home, "features")
    val cache = File(home, "cache")
    val installed = InstalledFeatures(root)
    private val downloader = FileDownloader(store.localOnly, sleeper = {}, unknownSizeLimit = CatalogParser.MAX_BYTES.toLong())
    val catalog = CatalogRepository(File(root, "catalog-cache.json"), File(cache, "catalog"), downloader, store.baseUrl)
    val installer = FeatureInstaller(installed, root, File(cache, "packages"), downloader, store.baseUrl, { it in supported })
    val icons = StoreIcons(downloader, File(cache, "icons"), store.baseUrl)

    companion object {
        fun newHome(): File = Files.createTempDirectory("features-test").toFile()
    }
}
