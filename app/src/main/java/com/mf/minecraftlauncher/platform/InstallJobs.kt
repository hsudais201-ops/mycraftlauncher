package com.mf.minecraftlauncher.platform

import com.mf.minecraftlauncher.core.InstallJob
import java.util.concurrent.Executors

/** The one download job of this process; it outlives the screens, so turning the phone does not lose a download. */
object InstallJobs {
    private var job: InstallJob? = null

    @Synchronized
    fun get(services: Services): InstallJob {
        job?.let { return it }
        val created = InstallJob(
            run = { entry, onProgress, isCancelled -> services.installer.install(entry, onProgress, isCancelled) },
            executor = Executors.newSingleThreadExecutor { runnable ->
                val thread = Thread(runnable, "install")
                thread.isDaemon = true
                thread
            }
        )
        job = created
        return created
    }
}
