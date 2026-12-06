package com.mf.minecraftlauncher.core

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Runs against a real HTTP server on this machine (plain http only because it is localhost; the policy is test-only). */
class DownloaderTest {
    private lateinit var server: HttpServer
    private lateinit var root: File
    private val hits = AtomicInteger()
    private val body = ByteArray(200_000) { (it * 31).toByte() }
    private val localOnly = UrlPolicy { it.host == "127.0.0.1" }
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-1").digest(b).joinToString("") { "%02x".format(it) }
    private fun url(p: String) = "http://127.0.0.1:${server.address.port}$p"
    private fun item(p: String, data: ByteArray = body, sha1: String? = sha(data), name: String = "f/x.bin") =
        DownloadItem(ItemKind.LIBRARY, url(p), name, sha1, data.size.toLong(), "test file")
    private fun dl() = FileDownloader(localOnly, sleeper = {})

    @Before fun start() {
        root = java.nio.file.Files.createTempDirectory("dl").toFile()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/ok") { e -> hits.incrementAndGet(); e.sendResponseHeaders(200, body.size.toLong()); e.responseBody.use { it.write(body) } }
        server.createContext("/flaky") { e ->
            if (hits.incrementAndGet() < 3) { e.sendResponseHeaders(503, -1) }
            else { e.sendResponseHeaders(200, body.size.toLong()); e.responseBody.use { it.write(body) } }
        }
        server.createContext("/missing") { e -> hits.incrementAndGet(); e.sendResponseHeaders(404, -1) }
        server.createContext("/evil") { e -> val d = ByteArray(body.size) { 1 }; e.sendResponseHeaders(200, d.size.toLong()); e.responseBody.use { it.write(d) } }
        server.createContext("/big") { e -> val d = ByteArray(body.size * 2); e.sendResponseHeaders(200, d.size.toLong()); e.responseBody.use { it.write(d) } }
        server.createContext("/redir") { e -> e.responseHeaders.add("Location", "/ok"); e.sendResponseHeaders(302, -1) }
        server.createContext("/redir-out") { e -> e.responseHeaders.add("Location", "http://example.invalid/x"); e.sendResponseHeaders(302, -1) }
        server.createContext("/range") { e ->
            hits.incrementAndGet()
            val r = e.requestHeaders.getFirst("Range")
            if (r == null) {
                // first try: send only half, then close early
                e.sendResponseHeaders(200, body.size.toLong())
                e.responseBody.write(body, 0, body.size / 2)
                e.responseBody.flush(); e.close()
            } else {
                val start = r.removePrefix("bytes=").removeSuffix("-").toInt()
                e.responseHeaders.add("Content-Range", "bytes $start-${body.size - 1}/${body.size}")
                e.sendResponseHeaders(206, (body.size - start).toLong())
                e.responseBody.use { it.write(body, start, body.size - start) }
            }
        }
        server.start()
    }

    @After fun stop() { server.stop(0); root.deleteRecursively() }

    @Test fun downloadsAndVerifies() {
        assertTrue(dl().fetch(item("/ok"), root))
        assertArrayEquals(body, File(root, "f/x.bin").readBytes())
        assertFalse(File(root, "f/x.bin.part").exists())
    }

    @Test fun skipsFileThatIsAlreadyValid() {
        dl().fetch(item("/ok"), root); hits.set(0)
        assertFalse(dl().fetch(item("/ok"), root))
        assertEquals(0, hits.get())
    }

    @Test fun redownloadsCorruptedFile() {
        dl().fetch(item("/ok"), root)
        File(root, "f/x.bin").writeBytes(ByteArray(10))
        assertTrue(dl().fetch(item("/ok"), root))
        assertArrayEquals(body, File(root, "f/x.bin").readBytes())
    }

    @Test fun wrongContentIsRejectedAndDeleted() {
        try { dl().fetch(item("/evil"), root); fail("accepted tampered file") } catch (e: DownloadException) {
            assertFalse(e.retryable)
        }
        assertFalse(File(root, "f/x.bin").exists())
        assertFalse(File(root, "f/x.bin.part").exists())
    }

    @Test fun oversizedBodyIsRejected() {
        try { dl().fetch(item("/big"), root); fail() } catch (e: DownloadException) { }
        assertFalse(File(root, "f/x.bin").exists())
    }

    @Test fun unknownSizeBodyIsCappedByLimit() {
        val small = FileDownloader(localOnly, unknownSizeLimit = 1000, sleeper = {})
        val unknown = DownloadItem(ItemKind.LIBRARY, url("/ok"), "u.bin", null, 0, "unknown size")
        try { small.fetch(unknown, root); fail("no cap") } catch (e: DownloadException) { assertFalse(e.retryable) }
        assertFalse(File(root, "u.bin").exists())
    }

    @Test fun retriesServerErrors() {
        assertTrue(dl().fetch(item("/flaky"), root))
        assertEquals(3, hits.get())
    }

    @Test fun doesNotRetryNotFound() {
        try { dl().fetch(item("/missing"), root); fail() } catch (e: DownloadException) { assertFalse(e.retryable) }
        assertEquals(1, hits.get())
    }

    @Test fun followsAllowedRedirect() { assertTrue(dl().fetch(item("/redir"), root)) }

    @Test fun refusesRedirectToForbiddenHost() {
        try { dl().fetch(item("/redir-out"), root); fail() } catch (e: DownloadException) {
            assertTrue(e.message!!.contains("not allowed"))
        }
    }

    @Test fun resumesAfterTruncatedBody() {
        assertTrue(dl().fetch(item("/range"), root))
        assertArrayEquals(body, File(root, "f/x.bin").readBytes())
        assertEquals(2, hits.get())
    }

    @Test fun forbiddenAddressNeverContactsNetwork() {
        val strict = FileDownloader(MojangHosts.POLICY, sleeper = {})
        try { strict.fetch(item("/ok"), root); fail() } catch (e: DownloadException) { }
        assertEquals(0, hits.get())
    }

    @Test fun traversalPathRefused() {
        try { dl().fetch(item("/ok", name = "../escape.bin"), root); fail() } catch (e: IllegalArgumentException) { }
        assertFalse(File(root.parentFile, "escape.bin").exists())
    }

    @Test fun cancelStopsDownload() {
        try { dl().fetch(item("/ok"), root, isCancelled = { true }); fail() } catch (e: DownloadCancelledException) { }
        assertFalse(File(root, "f/x.bin").exists())
    }

    @Test fun batchContinuesPastFailures() {
        val items = listOf(item("/ok", name = "a.bin"), item("/missing", name = "b.bin"), item("/ok", name = "c.bin"),
            item("/ok", name = "a.bin"))
        val r = BatchDownloader(dl(), 3).run(items, root)
        assertEquals(2, r.downloaded)
        assertEquals(1, r.failures.size)
        assertFalse(r.ok)
        assertTrue(File(root, "c.bin").isFile)
    }
}
