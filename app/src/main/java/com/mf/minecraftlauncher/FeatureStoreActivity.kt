package com.mf.minecraftlauncher

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.mf.minecraftlauncher.core.FeatureStoreController
import com.mf.minecraftlauncher.core.RowStatus
import com.mf.minecraftlauncher.core.StoreRow
import com.mf.minecraftlauncher.core.StoreState
import com.mf.minecraftlauncher.platform.FeatureServices
import com.mf.minecraftlauncher.ui.FeatureIcons
import com.mf.minecraftlauncher.ui.Palette
import com.mf.minecraftlauncher.ui.Throttled
import com.mf.minecraftlauncher.ui.Ui

/**
 * The Feature Store: the list of features the store offers, each with its icon, name, description and an Install button
 * ("Installed" once it is there), a loading state, an error state with Retry, and a progress bar while a feature downloads.
 * What each row says comes from [FeatureStoreController]; this class only draws it.
 */
class FeatureStoreActivity : Activity() {
    private lateinit var features: FeatureServices
    private lateinit var controller: FeatureStoreController
    private lateinit var ui: Ui
    private lateinit var icons: FeatureIcons
    private lateinit var redraw: Throttled
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var notice: TextView
    private lateinit var loadingView: View
    private lateinit var errorView: View
    private lateinit var errorHeading: TextView
    private lateinit var errorText: TextView
    private lateinit var list: ListView
    private lateinit var refreshButton: Button
    private val adapter = StoreAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        features = FeatureServices.get(applicationContext)
        controller = features.storeController()
        ui = Ui(this)
        icons = FeatureIcons(ui, features.io, handler) { adapter.notifyDataSetChanged() }
        redraw = Throttled(handler, 120) { render() }
        setContentView(buildScreen())
    }

    override fun onStart() {
        super.onStart()
        controller.attach { redraw.request() }
        controller.open()
        render()
    }

    override fun onStop() {
        redraw.cancel()
        controller.detach()
        super.onStop()
    }

    // ---- the screen -----------------------------------------------------------------------------------------------

    private fun buildScreen(): View {
        val root = ui.vertical()
        root.setBackgroundColor(Palette.BACKGROUND)
        root.setPadding(ui.dp(8), ui.dp(12), ui.dp(8), 0)

        val header = ui.row()
        header.gravity = Gravity.CENTER_VERTICAL
        val back = ImageButton(this)
        back.setImageResource(R.drawable.ic_back)
        back.setBackgroundColor(Color.TRANSPARENT)
        back.contentDescription = "Back"
        back.setOnClickListener { finish() }
        header.addView(back, LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)))
        val title = ui.text("Feature Store", 22f, Palette.ACCENT, bold = true)
        title.setPadding(ui.dp(4), 0, 0, 0)
        header.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        refreshButton = ui.button("Refresh") { controller.retry() }
        header.addView(refreshButton)
        root.addView(header)

        notice = ui.text("", 13f, Palette.WARNING)
        notice.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8))
        notice.visibility = View.GONE
        root.addView(notice)

        val body = FrameLayout(this)
        list = ListView(this)
        list.divider = ColorDrawable(Color.TRANSPARENT)
        list.dividerHeight = ui.dp(10)
        list.setPadding(ui.dp(4), ui.dp(8), ui.dp(4), ui.dp(16))
        list.clipToPadding = false
        list.selector = ColorDrawable(Color.TRANSPARENT)
        list.adapter = adapter
        body.addView(list, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        loadingView = ui.vertical().also { box ->
            box.gravity = Gravity.CENTER
            box.addView(ProgressBar(this))
            val label = ui.text("Loading the store…", 15f, Palette.MUTED)
            label.gravity = Gravity.CENTER
            label.setPadding(0, ui.dp(12), 0, 0)
            box.addView(label)
        }
        body.addView(loadingView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        errorText = ui.text("", 15f, Palette.TEXT)
        errorText.gravity = Gravity.CENTER
        errorView = ui.vertical().also { box ->
            box.gravity = Gravity.CENTER
            box.setPadding(ui.dp(24), 0, ui.dp(24), 0)
            errorHeading = ui.text("The store could not be loaded", 18f, Palette.ERROR, bold = true)
            errorHeading.gravity = Gravity.CENTER
            box.addView(errorHeading)
            errorText.setPadding(0, ui.dp(10), 0, ui.dp(16))
            box.addView(errorText)
            box.addView(ui.button("Retry", primary = true) { controller.retry() })
            val hint = ui.text("Features you have already installed keep working.", 13f, Palette.MUTED)
            hint.gravity = Gravity.CENTER
            hint.setPadding(0, ui.dp(12), 0, 0)
            box.addView(hint)
        }
        body.addView(errorView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    private fun render() {
        if (isFinishing) return
        controller.takeResultMessage()?.let { Toast.makeText(this, it, Toast.LENGTH_SHORT).show() }
        when (val state = controller.state) {
            StoreState.Loading -> {
                loadingView.visibility = View.VISIBLE
                errorView.visibility = View.GONE
                list.visibility = View.GONE
                notice.visibility = View.GONE
                refreshButton.visibility = View.GONE
            }
            is StoreState.Error -> {
                loadingView.visibility = View.GONE
                errorView.visibility = View.VISIBLE
                list.visibility = View.GONE
                notice.visibility = View.GONE
                refreshButton.visibility = View.GONE
                errorHeading.text = "The store could not be loaded"
                errorHeading.setTextColor(Palette.ERROR)
                errorText.text = state.message
            }
            is StoreState.Ready -> {
                loadingView.visibility = View.GONE
                errorView.visibility = View.GONE
                list.visibility = View.VISIBLE
                refreshButton.visibility = View.VISIBLE
                refreshButton.isEnabled = !state.busy
                notice.visibility = if (state.notice == null) View.GONE else View.VISIBLE
                notice.text = state.notice ?: ""
                adapter.set(state.rows, state.busy)
                if (state.rows.isEmpty()) {
                    errorView.visibility = View.VISIBLE
                    errorHeading.text = "Nothing here yet"
                    errorHeading.setTextColor(Palette.TEXT)
                    errorText.text = "The store has no features at the moment."
                    list.visibility = View.GONE
                }
            }
        }
    }

    // ---- the rows ---------------------------------------------------------------------------------------------------

    private inner class StoreAdapter : BaseAdapter() {
        private var rows: List<StoreRow> = emptyList()
        private var busy = false

        fun set(newRows: List<StoreRow>, isBusy: Boolean) {
            rows = newRows
            busy = isBusy
            notifyDataSetChanged()
        }

        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): StoreRow = rows[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val holder = (convertView?.tag as? Holder) ?: create()
            bind(holder, rows[position])
            return holder.root
        }

        private fun create(): Holder {
            val card = ui.vertical()
            val shape = GradientDrawable()
            shape.setColor(Palette.CARD)
            shape.cornerRadius = ui.dp(14).toFloat()
            card.background = shape
            card.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))

            val top = ui.row()
            val icon = ImageView(this@FeatureStoreActivity)
            icon.scaleType = ImageView.ScaleType.FIT_CENTER
            top.addView(icon, LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)))
            val texts = ui.vertical()
            texts.setPadding(ui.dp(12), 0, 0, 0)
            val name = ui.text("", 17f, Palette.TEXT, bold = true)
            val version = ui.text("", 12f, Palette.MUTED)
            val description = ui.text("", 14f, Palette.MUTED)
            description.setPadding(0, ui.dp(4), 0, 0)
            description.maxLines = 4
            description.ellipsize = TextUtils.TruncateAt.END
            texts.addView(name)
            texts.addView(version)
            texts.addView(description)
            top.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(top)

            val bar = ProgressBar(this@FeatureStoreActivity, null, android.R.attr.progressBarStyleHorizontal)
            bar.max = 1000
            bar.visibility = View.GONE
            card.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(12)).apply { topMargin = ui.dp(10) })

            val status = ui.text("", 13f, Palette.MUTED)
            status.setPadding(0, ui.dp(8), 0, 0)
            card.addView(status)

            val action = ui.button("Install", primary = true) {}
            val actionParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            actionParams.topMargin = ui.dp(10)
            card.addView(action, actionParams)

            val holder = Holder(card, icon, name, version, description, bar, status, action)
            card.tag = holder
            return holder
        }

        private fun bind(h: Holder, row: StoreRow) {
            val entry = row.entry
            h.name.text = entry.name
            h.version.text = "Version ${entry.version}"
            h.description.text = entry.description
            icons.show(h.icon, "store:${entry.id}:${entry.iconSha256}") { features.icons.get(entry) }

            h.bar.visibility = View.GONE
            h.status.visibility = View.GONE
            h.status.setTextColor(Palette.MUTED)
            h.action.visibility = View.VISIBLE
            h.action.isEnabled = true
            h.action.alpha = 1f

            fun button(label: String, primary: Boolean, enabled: Boolean, onClick: () -> Unit) {
                h.action.text = label
                h.action.isEnabled = enabled
                h.action.alpha = if (enabled) 1f else 0.5f
                h.action.setTextColor(if (primary) Palette.ON_ACCENT else Palette.TEXT)
                (h.action.background as? GradientDrawable)?.setColor(if (primary) Palette.ACCENT else Palette.BUTTON)
                h.action.setOnClickListener { onClick() }
            }

            when (val status = row.status) {
                RowStatus.Available -> button("Install", true, !busy) { controller.install(entry.id) }
                is RowStatus.UpdateAvailable -> {
                    h.status.visibility = View.VISIBLE
                    h.status.text = "Installed version ${status.installedVersion}. Version ${entry.version} is available."
                    button("Update", true, !busy) { controller.install(entry.id) }
                }
                RowStatus.Installed -> {
                    h.status.visibility = View.GONE
                    button("Installed", false, false) {}
                }
                is RowStatus.Installing -> {
                    h.bar.visibility = View.VISIBLE
                    h.status.visibility = View.VISIBLE
                    h.bar.isIndeterminate = status.fraction == null && !status.installing
                    if (status.fraction != null) h.bar.progress = (status.fraction * 1000).toInt().coerceIn(0, 1000)
                    h.status.text = when {
                        status.cancelling -> "Cancelling…"
                        status.installing -> "Installing…"
                        status.fraction == null -> "Starting the download…"
                        else -> "Downloading ${(status.fraction * 100).toInt().coerceIn(0, 100)}%"
                    }
                    button(if (status.cancelling) "Cancelling…" else "Cancel", false, !status.cancelling) { controller.cancelInstall() }
                }
                is RowStatus.Failed -> {
                    h.status.visibility = View.VISIBLE
                    h.status.setTextColor(Palette.ERROR)
                    h.status.text = status.message
                    button("Try again", true, !busy) { controller.install(entry.id) }
                }
            }
        }
    }

    private class Holder(
        val root: View,
        val icon: ImageView,
        val name: TextView,
        val version: TextView,
        val description: TextView,
        val bar: ProgressBar,
        val status: TextView,
        val action: Button
    )
}
