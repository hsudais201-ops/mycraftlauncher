package com.mf.minecraftlauncher.features

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.view.View
import android.widget.Toast
import com.mf.minecraftlauncher.core.Feature
import com.mf.minecraftlauncher.core.ScreenRegistry
import com.mf.minecraftlauncher.core.ServerPinger
import com.mf.minecraftlauncher.ui.Ui
import java.io.File
import java.util.concurrent.Executor

/** The screen of one feature. [FeatureActivity] builds it once, and tells it when the feature is on show and when not. */
interface FeatureScreen {
    fun build(): View

    /** The screen is in front of the player: start asking servers and drawing. */
    fun onShow() {}

    /** The screen went away or the app went to the background: stop everything that runs. */
    fun onHide() {}

    fun onDestroy() {}
}

/** What a feature screen is given: where to keep its data, how to reach the network, and a few helpers. */
class FeatureHost(
    val activity: Activity,
    val ui: Ui,
    val feature: Feature,
    /** The feature's own folder for its data. It is removed when the feature is deleted. */
    val dataDir: File,
    val pinger: ServerPinger,
    val network: Executor,
    val handler: Handler
) {
    fun toast(message: String) {
        if (!activity.isFinishing) Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    }

    fun ask(title: String, message: String, yes: String, onYes: () -> Unit) {
        if (activity.isFinishing) return
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton("Cancel", null)
            .setPositiveButton(yes) { _, _ -> onYes() }
            .show()
    }
}

/**
 * Which `entryScreen` name opens which screen. A new feature that needs a new screen is one class and one line below;
 * the Features menu, the store and the installer take it from there.
 */
object FeatureRegistry {
    private val screens = ScreenRegistry<FeatureHost, FeatureScreen>()

    init {
        screens.register(ServerStatsScreen.ID) { ServerStatsScreen(it) }
        screens.register(SocialHubScreen.ID) { SocialHubScreen(it) }
    }

    fun supports(entryScreen: String): Boolean = screens.supports(entryScreen)

    fun create(entryScreen: String, host: FeatureHost): FeatureScreen? = screens.create(entryScreen, host)
}
