package com.mf.minecraftlauncher.core

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class DownloadException(message: String, val retryable: Boolean, cause: Throwable? = null) : IOException(message, cause)

class DownloadCancelledException : IOException("The download was cancelled")

fun sha1Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-1")
    FileInputStream(file).use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    FileInputStream(file).use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/**
 * Downloads one file at a time into a game folder. Every address (also after each redirect) must pass [policy];
 * every finished file must match the expected size and SHA-1, otherwise it is deleted and an error is raised.
 */
class FileDownloader(
    private val policy: UrlPolicy,
    private val maxAttempts: Int = 3,
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 30_000,
    private val maxRedirects: Int = 3,
    private val unknownSizeLimit: Long = 256L * 1024 * 1024,
    private val userAgent: String = "MyCraftLauncher/0.2",
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) }
) {
    /** @return true if a file was downloaded, false if a valid copy was already there. */
    fun fetch(
        item: DownloadItem,
        root: File,
        onBytes: (Long) -> Unit = {},
        isCancelled: () -> Boolean = { false }
    ): Boolean {
        val target = SafePaths.resolve(root, item.relativePath)
        if (isValid(target, item)) return false
        target.parentFile?.mkdirs()
        val part = File(target.path + ".part")
        var last: DownloadException? = null
        for (attempt in 1..maxAttempts) {
            if (isCancelled()) throw DownloadCancelledException()
            try {
                attemptOnce(item, target, part, onBytes, isCancelled)
                return true
            } catch (e: DownloadException) {
                last = e
                if (!e.retryable || attempt == maxAttempts) break
                sleeper(500L * attempt)
            } catch (e: DownloadCancelledException) {
                throw e
            } catch (e: IOException) {
                last = DownloadException("Network problem while downloading ${item.label}: ${e.message}", true, e)
                if (attempt == maxAttempts) break
                sleeper(500L * attempt)
            }
        }
        throw last ?: DownloadException("Download failed: ${item.label}", false)
    }

    private fun isValid(file: File, item: DownloadItem): Boolean {
        if (!file.isFile) return false
        if (item.size > 0 && file.length() != item.size) return false
        if (item.sha1 == null && item.sha256 == null) return item.size > 0
        if (item.sha1 != null && !sha1Hex(file).equals(item.sha1, ignoreCase = true)) return false
        if (item.sha256 != null && !sha256Hex(file).equals(item.sha256, ignoreCase = true)) return false
        return true
    }

    private fun attemptOnce(
        item: DownloadItem,
        target: File,
        part: File,
        onBytes: (Long) -> Unit,
        isCancelled: () -> Boolean
    ) {
        var offset = if (part.isFile) part.length() else 0L
        if (item.size > 0 && offset > item.size) {
            part.delete(); offset = 0
        }
        val connection = open(item.url, offset)
        try {
            val code = connection.responseCode
            when {
                code == 416 -> {
                    part.delete()
                    throw DownloadException("Server refused the resume for ${item.label}; will restart", true)
                }
                code == 206 -> {
                    val start = Regex("""bytes (\d+)-""").find(connection.getHeaderField("Content-Range") ?: "")
                        ?.groupValues?.get(1)?.toLongOrNull()
                    if (start != offset) {
                        part.delete()
                        throw DownloadException("Server sent the wrong part of ${item.label}", true)
                    }
                }
                code == 200 -> {
                    if (offset > 0) {
                        part.delete(); offset = 0
                    }
                }
                code == 408 || code == 429 || code in 500..599 ->
                    throw DownloadException("Server error $code for ${item.label}", true)
                else -> throw DownloadException("Server answered $code for ${item.label}", false)
            }

            val limit = if (item.size > 0) item.size else unknownSizeLimit
            var total = offset
            FileOutputStream(part, offset > 0).use { out ->
                connection.inputStream.use { input ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        if (isCancelled()) throw DownloadCancelledException()
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > limit) {
                            out.close()
                            part.delete()
                            throw DownloadException("${item.label} is larger than expected", false)
                        }
                        out.write(buffer, 0, n)
                        onBytes(n.toLong())
                    }
                }
            }
            if (item.size > 0 && total < item.size) {
                // Keep the part file: the next attempt resumes from it.
                throw DownloadException("${item.label} ended early ($total of ${item.size} bytes)", true)
            }
        } finally {
            connection.disconnect()
        }

        if (item.size > 0 && part.length() != item.size) {
            part.delete()
            throw DownloadException("${item.label} has the wrong size", false)
        }
        if (item.sha1 != null && !sha1Hex(part).equals(item.sha1, ignoreCase = true)) {
            part.delete()
            throw DownloadException("${item.label} failed the SHA-1 check and was deleted", false)
        }
        if (item.sha256 != null && !sha256Hex(part).equals(item.sha256, ignoreCase = true)) {
            part.delete()
            throw DownloadException("${item.label} failed the SHA-256 check and was deleted", false)
        }
        if (target.exists() && !target.delete()) {
            throw DownloadException("Could not replace ${target.name}", false)
        }
        if (!part.renameTo(target)) {
            throw DownloadException("Could not save ${target.name}", false)
        }
    }

    private fun open(startUrl: String, offset: Long): HttpURLConnection {
        var current = startUrl
        var hops = 0
        while (true) {
            val url: URL = parseUrlOrNull(current)
                ?: throw DownloadException("Not a valid address", false)
            if (!policy.isAllowed(url)) {
                throw DownloadException("Address not allowed: ${SafePaths.printable(current)}", false)
            }
            val c = url.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = connectTimeoutMs
            c.readTimeout = readTimeoutMs
            c.setRequestProperty("User-Agent", userAgent)
            c.setRequestProperty("Accept-Encoding", "identity")
            if (offset > 0) c.setRequestProperty("Range", "bytes=$offset-")
            val code = c.responseCode
            if (code in intArrayOf(301, 302, 303, 307, 308)) {
                val location = c.getHeaderField("Location")
                c.disconnect()
                if (location == null) throw DownloadException("Redirect without target", false)
                if (++hops > maxRedirects) throw DownloadException("Too many redirects", false)
                current = try {
                    URL(url, location).toString()
                } catch (e: IOException) {
                    throw DownloadException("Bad redirect target", false)
                }
                continue
            }
            return c
        }
    }
}

data class DownloadProgress(val bytesDone: Long, val bytesTotal: Long, val filesDone: Int, val filesTotal: Int)

data class BatchFailure(val item: DownloadItem, val message: String)

data class BatchResult(
    val downloaded: Int,
    val alreadyPresent: Int,
    val failures: List<BatchFailure>,
    val cancelled: Boolean
) {
    val ok: Boolean get() = failures.isEmpty() && !cancelled
}

/** Runs many downloads in parallel. One failing file never stops the others; the result lists every failure. */
class BatchDownloader(private val downloader: FileDownloader, private val threads: Int = 6) {
    fun run(
        items: List<DownloadItem>,
        root: File,
        onProgress: (DownloadProgress) -> Unit = {},
        isCancelled: () -> Boolean = { false }
    ): BatchResult {
        val unique = items.distinctBy { it.relativePath }
        val totalBytes = unique.sumOf { it.size.coerceAtLeast(0) }
        val bytes = AtomicLong(0)
        val filesDone = java.util.concurrent.atomic.AtomicInteger(0)
        val downloaded = java.util.concurrent.atomic.AtomicInteger(0)
        val present = java.util.concurrent.atomic.AtomicInteger(0)
        val failures = ConcurrentLinkedQueue<BatchFailure>()
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)

        val pool = Executors.newFixedThreadPool(threads.coerceIn(1, 16))
        try {
            val tasks = unique.map { item ->
                Callable {
                    if (isCancelled()) {
                        cancelled.set(true)
                        return@Callable
                    }
                    try {
                        val did = downloader.fetch(item, root, { n ->
                            val b = bytes.addAndGet(n)
                            onProgress(DownloadProgress(b, totalBytes, filesDone.get(), unique.size))
                        }, isCancelled)
                        if (did) downloaded.incrementAndGet() else {
                            present.incrementAndGet()
                            bytes.addAndGet(item.size.coerceAtLeast(0))
                        }
                    } catch (e: DownloadCancelledException) {
                        cancelled.set(true)
                    } catch (e: Exception) {
                        failures.add(BatchFailure(item, e.message ?: e.javaClass.simpleName))
                    }
                    onProgress(DownloadProgress(bytes.get(), totalBytes, filesDone.incrementAndGet(), unique.size))
                }
            }
            pool.invokeAll(tasks).forEach { it.get() }
        } finally {
            pool.shutdown()
            pool.awaitTermination(1, TimeUnit.SECONDS)
        }
        return BatchResult(downloaded.get(), present.get(), failures.toList(), cancelled.get())
    }
}
