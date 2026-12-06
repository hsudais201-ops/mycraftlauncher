package com.mf.minecraftlauncher.core

import java.util.concurrent.Executor

/** Where the one download job of the launcher stands. */
sealed class JobState {
    object Idle : JobState() {
        override fun toString() = "Idle"
    }

    /** [progress] is null until the first report comes in; [cancelling] after the player asked to stop. */
    data class Running(val versionId: String, val progress: InstallProgress?, val cancelling: Boolean) : JobState()

    data class Finished(val versionId: String, val downloaded: Int, val alreadyPresent: Int) : JobState()

    data class Failed(val versionId: String, val message: String) : JobState()

    data class Cancelled(val versionId: String) : JobState()
}

/**
 * Runs one installation at a time on a background thread and tells the screen where it stands. The job lives as long as
 * the app's process, not as long as one screen, so rotating the phone or switching to another app does not lose it.
 *
 * @param run does the installation (normally [Installer.install]); it must check [isCancelled] and throw
 *   [DownloadCancelledException] when told to stop
 * @param executor where [run] runs; tests pass a direct executor
 */
class InstallJob(
    private val run: (ManifestEntry, (InstallProgress) -> Unit, () -> Boolean) -> InstallResult,
    private val executor: Executor
) {
    private val lock = Any()
    private var current: JobState = JobState.Idle
    private var listener: ((JobState) -> Unit)? = null
    private var cancelRequested = false

    val state: JobState get() = synchronized(lock) { current }

    /**
     * [newListener] is called, on the job's thread, after every change of the state. Pass null to stop listening.
     * Whoever listens should read [state] once for the present value.
     */
    fun setListener(newListener: ((JobState) -> Unit)?) {
        synchronized(lock) { listener = newListener }
    }

    /** Starts installing [entry]. False when another job is running (the old one is not touched). */
    fun start(entry: ManifestEntry): Boolean {
        synchronized(lock) {
            if (current is JobState.Running) return false
            cancelRequested = false
            current = JobState.Running(entry.id, null, false)
        }
        notifyListener()
        executor.execute { execute(entry) }
        return true
    }

    /** Asks the running job to stop; it stops at the next file boundary. Nothing happens when no job runs. */
    fun cancel() {
        synchronized(lock) {
            val running = current as? JobState.Running ?: return
            cancelRequested = true
            current = running.copy(cancelling = true)
        }
        notifyListener()
    }

    /** Clears a finished, failed or cancelled job so the screen can stop showing it. A running job is left alone. */
    fun acknowledge() {
        synchronized(lock) {
            if (current is JobState.Running) return
            current = JobState.Idle
        }
        notifyListener()
    }

    private fun execute(entry: ManifestEntry) {
        val result: JobState = try {
            val installed = run(entry, { progress ->
                var changed = false
                synchronized(lock) {
                    val running = current as? JobState.Running
                    if (running != null) {
                        current = running.copy(progress = progress)
                        changed = true
                    }
                }
                if (changed) notifyListener()
            }, { synchronized(lock) { cancelRequested } })
            JobState.Finished(entry.id, installed.downloaded, installed.alreadyPresent)
        } catch (e: DownloadCancelledException) {
            JobState.Cancelled(entry.id)
        } catch (e: InstallException) {
            JobState.Failed(entry.id, e.message ?: "The installation failed")
        } catch (e: OutOfMemoryError) {
            JobState.Failed(entry.id, "The phone ran out of memory while installing ${entry.id}")
        } catch (e: Exception) {
            JobState.Failed(entry.id, "Unexpected problem while installing ${entry.id}: ${e.javaClass.simpleName}: ${e.message}")
        }
        synchronized(lock) { current = result }
        notifyListener()
    }

    private fun notifyListener() {
        val (target, snapshot) = synchronized(lock) { listener to current }
        target?.invoke(snapshot)
    }
}
