package com.mf.minecraftlauncher.core

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class InstallJobTest {
    private val direct = Executor { it.run() }
    private val entry = ManifestEntry("1.8.9", "release", "https://piston-meta.mojang.com/x.json", "0".repeat(40))

    private fun result(id: String = "1.8.9", downloaded: Int = 5, present: Int = 2): InstallResult {
        val version = VersionParser.parse(parseJsonObject("""{"id":"$id","mainClass":"m"}"""))
        return InstallResult(version, InstallPlan(id, emptyList(), emptyList(), null, null, null, null), downloaded, present)
    }

    private fun progress(done: Int) = InstallProgress("Downloading game files", done * 100L, 1000L, done, 10)

    private class Recorder {
        val states = ArrayList<JobState>()
        @Synchronized fun add(state: JobState) { states.add(state) }
        @Synchronized fun all(): List<JobState> = states.toList()
    }

    @Test fun startsIdle() {
        val job = InstallJob({ _, _, _ -> result() }, direct)
        assertEquals(JobState.Idle, job.state)
    }

    @Test fun successReportsProgressThenFinished() {
        val rec = Recorder()
        val job = InstallJob({ _, onProgress, _ -> onProgress(progress(1)); onProgress(progress(2)); result(downloaded = 7, present = 3) }, direct)
        job.setListener { rec.add(it) }
        assertTrue(job.start(entry))
        val states = rec.all()
        assertEquals(JobState.Running("1.8.9", null, false), states[0])
        assertEquals(JobState.Running("1.8.9", progress(1), false), states[1])
        assertEquals(JobState.Running("1.8.9", progress(2), false), states[2])
        assertEquals(JobState.Finished("1.8.9", 7, 3), states[3])
        assertEquals(4, states.size)
        assertEquals(JobState.Finished("1.8.9", 7, 3), job.state)
    }

    @Test fun theJobReceivesTheEntry() {
        var seen: ManifestEntry? = null
        val job = InstallJob({ e, _, _ -> seen = e; result() }, direct)
        job.start(entry)
        assertEquals(entry, seen)
    }

    @Test fun installProblemsBecomeFailedWithTheirMessage() {
        val job = InstallJob({ _, _, _ -> throw InstallException("Could not download libs: 404") }, direct)
        job.start(entry)
        assertEquals(JobState.Failed("1.8.9", "Could not download libs: 404"), job.state)
    }

    @Test fun unexpectedProblemsAreNotHidden() {
        val job = InstallJob({ _, _, _ -> throw IllegalStateException("boom") }, direct)
        job.start(entry)
        val state = job.state as JobState.Failed
        assertTrue(state.message, state.message.contains("IllegalStateException") && state.message.contains("boom") && state.message.contains("1.8.9"))
    }

    @Test fun runningOutOfMemoryIsAFailureNotACrash() {
        val job = InstallJob({ _, _, _ -> throw OutOfMemoryError() }, direct)
        job.start(entry)
        val state = job.state as JobState.Failed
        assertTrue(state.message, state.message.contains("ran out of memory"))
    }

    @Test fun cancelledDownloadBecomesCancelled() {
        val job = InstallJob({ _, _, _ -> throw DownloadCancelledException() }, direct)
        job.start(entry)
        assertEquals(JobState.Cancelled("1.8.9"), job.state)
    }

    @Test fun cancelIsSeenByTheRunningJobAndStopsIt() {
        val started = CountDownLatch(1)
        val go = CountDownLatch(1)
        val sawCancel = CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val job = InstallJob({ _, _, isCancelled ->
                started.countDown()
                assertTrue(go.await(5, TimeUnit.SECONDS))
                if (isCancelled()) {
                    sawCancel.countDown()
                    throw DownloadCancelledException()
                }
                result()
            }, pool)
            job.start(entry)
            assertTrue(started.await(5, TimeUnit.SECONDS))
            job.cancel()
            assertEquals(JobState.Running("1.8.9", null, true), job.state)
            go.countDown()
            assertTrue(sawCancel.await(5, TimeUnit.SECONDS))
            waitFor { job.state is JobState.Cancelled }
            assertEquals(JobState.Cancelled("1.8.9"), job.state)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun aSecondStartWhileRunningIsRefusedAndTheFirstJobIsKept() {
        val started = CountDownLatch(1)
        val go = CountDownLatch(1)
        val runs = java.util.concurrent.atomic.AtomicInteger()
        val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val job = InstallJob({ e, _, _ ->
                runs.incrementAndGet()
                started.countDown()
                assertTrue(go.await(5, TimeUnit.SECONDS))
                result(e.id)
            }, pool)
            assertTrue(job.start(entry))
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertFalse(job.start(entry.copy(id = "1.12.2")))
            assertEquals(JobState.Running("1.8.9", null, false), job.state)
            go.countDown()
            waitFor { job.state is JobState.Finished }
            assertEquals(1, runs.get())
            assertEquals("1.8.9", (job.state as JobState.Finished).versionId)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun cancelWhenNothingRunsDoesNothing() {
        val job = InstallJob({ _, _, _ -> result() }, direct)
        job.cancel()
        assertEquals(JobState.Idle, job.state)
        job.start(entry)
        job.cancel()
        assertTrue("a finished job stays finished", job.state is JobState.Finished)
    }

    @Test fun aNewJobMayStartAfterTheOldOneEnded() {
        var n = 0
        val job = InstallJob({ e, _, _ -> n++; result(e.id) }, direct)
        job.start(entry)
        assertTrue(job.start(entry.copy(id = "1.12.2")))
        assertEquals(2, n)
        assertEquals("1.12.2", (job.state as JobState.Finished).versionId)
    }

    @Test fun cancelFlagDoesNotLeakIntoTheNextJob() {
        val seen = ArrayList<Boolean>()
        val gate = CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            var first = true
            val job = InstallJob({ _, _, isCancelled ->
                if (first) {
                    first = false
                    assertTrue(gate.await(5, TimeUnit.SECONDS))
                    throw DownloadCancelledException()
                }
                synchronized(seen) { seen.add(isCancelled()) }
                result()
            }, pool)
            job.start(entry)
            job.cancel()
            gate.countDown()
            waitFor { job.state is JobState.Cancelled }
            job.acknowledge()
            assertTrue(job.start(entry))
            waitFor { job.state is JobState.Finished }
            assertEquals(listOf(false), synchronized(seen) { seen.toList() })
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun acknowledgeClearsEndedJobsButNotRunningOnes() {
        val rec = Recorder()
        val job = InstallJob({ _, _, _ -> throw InstallException("bad") }, direct)
        job.setListener { rec.add(it) }
        job.start(entry)
        assertTrue(job.state is JobState.Failed)
        job.acknowledge()
        assertEquals(JobState.Idle, job.state)
        assertEquals(JobState.Idle, rec.all().last())

        val started = CountDownLatch(1)
        val go = CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val running = InstallJob({ _, _, _ -> started.countDown(); go.await(5, TimeUnit.SECONDS); result() }, pool)
            running.start(entry)
            assertTrue(started.await(5, TimeUnit.SECONDS))
            running.acknowledge()
            assertTrue(running.state is JobState.Running)
            go.countDown()
            waitFor { running.state is JobState.Finished }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun listenerCanBeRemoved() {
        val rec = Recorder()
        val job = InstallJob({ _, _, _ -> result() }, direct)
        job.setListener { rec.add(it) }
        job.setListener(null)
        job.start(entry)
        assertEquals(emptyList<JobState>(), rec.all())
        assertTrue(job.state is JobState.Finished)
    }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition()) {
            if (System.nanoTime() > end) fail("timed out")
            Thread.sleep(5)
        }
    }
}
