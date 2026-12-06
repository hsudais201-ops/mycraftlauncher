package com.mf.minecraftlauncher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Toast
import com.mf.minecraftlauncher.features.FeatureHost
import com.mf.minecraftlauncher.features.FeatureRegistry
import com.mf.minecraftlauncher.features.FeatureScreen
import com.mf.minecraftlauncher.platform.FeatureServices
import com.mf.minecraftlauncher.ui.Palette
import com.mf.minecraftlauncher.ui.Ui

/**
 * Opens the screen of one installed feature. The feature is found by its id, and its `entryScreen` decides which screen of the
 * app is shown (see [FeatureRegistry]). If the feature was deleted meanwhile, or this version of the launcher has no screen for
 * it, the player is told and sent back.
 */
class FeatureActivity : Activity() {
    companion object {
        private const val EXTRA_FEATURE_ID = "feature_id"

        fun intent(context: Context, featureId: String): Intent =
            Intent(context, FeatureActivity::class.java).putExtra(EXTRA_FEATURE_ID, featureId)
    }

    private lateinit var features: FeatureServices
    private var featureId: String = ""
    private var screen: FeatureScreen? = null
    private var shown = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        features = FeatureServices.get(applicationContext)
        featureId = intent.getStringExtra(EXTRA_FEATURE_ID).orEmpty()
        val item = features.installed.get(featureId)
        if (item == null) {
            leave("That feature is not installed any more")
            return
        }
        val ui = Ui(this)
        val host = FeatureHost(this, ui, item.feature, item.dataDir, features.pinger, features.network, Handler(Looper.getMainLooper()))
        val created = FeatureRegistry.create(item.feature.entryScreen, host)
        if (created == null) {
            leave("${item.feature.name} needs a newer version of MyCraftLauncher")
            return
        }
        screen = created

        val root = ui.vertical()
        root.setBackgroundColor(Palette.BACKGROUND)
        root.setPadding(ui.dp(4), ui.dp(12), ui.dp(4), 0)
        val header = ui.row()
        header.gravity = android.view.Gravity.CENTER_VERTICAL
        val back = ImageButton(this)
        back.setImageResource(R.drawable.ic_back)
        back.setBackgroundColor(Color.TRANSPARENT)
        back.contentDescription = "Back"
        back.setOnClickListener { finish() }
        header.addView(back, LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)))
        header.addView(ui.text(item.feature.name, 22f, Palette.ACCENT, bold = true))
        root.addView(header)
        root.addView(created.build(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        val current = screen ?: return
        if (!features.installed.isInstalled(featureId)) { // deleted while this screen was in the background
            leave("That feature was deleted")
            return
        }
        shown = true
        current.onShow()
    }

    override fun onPause() {
        if (shown) screen?.onHide()
        shown = false
        super.onPause()
    }

    override fun onDestroy() {
        screen?.onDestroy()
        super.onDestroy()
    }

    private fun leave(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        finish()
    }
}
