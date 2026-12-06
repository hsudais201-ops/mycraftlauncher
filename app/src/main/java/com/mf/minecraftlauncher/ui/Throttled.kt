package com.mf.minecraftlauncher.ui

import android.os.Handler
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs [action] on the thread of [handler] at most once per [delayMs], however often [request] is called, from any thread.
 * Progress and server answers arrive many times a second; the screen redraws only a few times a second.
 */
class Throttled(private val handler: Handler, private val delayMs: Long, private val action: () -> Unit) {
    private val pending = AtomicBoolean(false)
    private val run = Runnable {
        pending.set(false)
        action()
    }

    fun request() {
        if (pending.compareAndSet(false, true)) handler.postDelayed(run, delayMs)
    }

    fun cancel() {
        handler.removeCallbacks(run)
        pending.set(false)
    }
}
