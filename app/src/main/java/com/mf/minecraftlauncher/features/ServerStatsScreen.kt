package com.mf.minecraftlauncher.features

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.mf.minecraftlauncher.core.FeatureException
import com.mf.minecraftlauncher.core.SavedServers
import com.mf.minecraftlauncher.core.ServerCards
import com.mf.minecraftlauncher.core.ServerView
import com.mf.minecraftlauncher.core.ServerWatcher
import com.mf.minecraftlauncher.ui.FeatureViews
import com.mf.minecraftlauncher.ui.Palette
import com.mf.minecraftlauncher.ui.Throttled
import java.io.File

/**
 * Server Stats: the servers the player saved, each asked for its real status over the Minecraft server-list protocol:
 * online or not, players, version, message of the day and ping. It asks again every 30 seconds while the screen is open.
 */
class ServerStatsScreen(private val host: FeatureHost) : FeatureScreen {
    companion object {
        const val ID = "server_stats"
        private const val REFRESH_MS = 30_000L
    }

    private val ui = host.ui
    private val servers = SavedServers(File(host.dataDir, "servers.json"))
    private val watcher = ServerWatcher(host.pinger, host.network)
    private val redraw = Throttled(host.handler, 150) { render() }
    private val tick = object : Runnable {
        override fun run() {
            if (!watcher.isChecking()) watcher.refresh() // slow servers must not pile up questions
            host.handler.postDelayed(this, REFRESH_MS)
        }
    }
    private val adapter = CardAdapter()

    private lateinit var form: View
    private lateinit var nameInput: EditText
    private lateinit var addressInput: EditText
    private lateinit var formError: TextView
    private lateinit var empty: TextView
    private lateinit var list: ListView
    private lateinit var refreshButton: Button

    override fun build(): View {
        val root = ui.vertical()
        root.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), 0)

        val buttons = ui.row()
        refreshButton = ui.button("Refresh") { watcher.refresh() }
        buttons.addView(refreshButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = ui.dp(6) })
        buttons.addView(ui.button("+ Add server", primary = true) { toggleForm() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(buttons)
        root.addView(ui.space(8))

        nameInput = ui.input("Name (optional)", SavedServers.MAX_NAME)
        addressInput = ui.input("Address, for example play.example.com:25565", 255)
        formError = FeatureViews.error(ui)
        val formButtons = ui.row()
        formButtons.addView(ui.button("Save server", primary = true) { addServer() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = ui.dp(6) })
        formButtons.addView(ui.button("Cancel") { toggleForm() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        form = ui.card(nameInput, addressInput, formError, ui.space(6), formButtons)
        form.visibility = View.GONE
        root.addView(form)

        empty = ui.text("No servers yet. Add one to see whether it is online, how many players are on and how fast it answers.", 15f, Palette.MUTED)
        empty.setPadding(ui.dp(4), ui.dp(16), ui.dp(4), 0)
        root.addView(empty)

        list = ListView(host.activity)
        list.divider = ColorDrawable(Color.TRANSPARENT)
        list.dividerHeight = ui.dp(10)
        list.selector = ColorDrawable(Color.TRANSPARENT)
        list.clipToPadding = false
        list.setPadding(0, 0, 0, ui.dp(16))
        list.adapter = adapter
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    override fun onShow() {
        watcher.setListener { redraw.request() }
        reload()
        watcher.refresh()
        host.handler.removeCallbacks(tick)
        host.handler.postDelayed(tick, REFRESH_MS)
    }

    override fun onHide() {
        host.handler.removeCallbacks(tick)
        watcher.setListener(null)
        redraw.cancel()
    }

    private fun reload() {
        watcher.setServers(servers.list())
        render()
    }

    private fun toggleForm() {
        val show = form.visibility != View.VISIBLE
        form.visibility = if (show) View.VISIBLE else View.GONE
        formError.visibility = View.GONE
        if (show) nameInput.requestFocus()
    }

    private fun addServer() {
        try {
            servers.add(nameInput.text.toString(), addressInput.text.toString())
        } catch (e: FeatureException) {
            formError.text = e.message
            formError.visibility = View.VISIBLE
            return
        }
        nameInput.setText("")
        addressInput.setText("")
        form.visibility = View.GONE
        reload()
        watcher.refresh()
    }

    private fun render() {
        val views = watcher.views()
        empty.visibility = if (views.isEmpty()) View.VISIBLE else View.GONE
        list.visibility = if (views.isEmpty()) View.GONE else View.VISIBLE
        refreshButton.isEnabled = views.isNotEmpty() && !watcher.isChecking()
        adapter.set(views)
    }

    private inner class CardAdapter : BaseAdapter() {
        private var views: List<ServerView> = emptyList()

        fun set(newViews: List<ServerView>) {
            views = newViews
            notifyDataSetChanged()
        }

        override fun getCount(): Int = views.size
        override fun getItem(position: Int): ServerView = views[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val holder = (convertView?.tag as? Holder) ?: create()
            bind(holder, views[position])
            return holder.root
        }

        private fun create(): Holder {
            val card = ui.vertical()
            val shape = GradientDrawable()
            shape.setColor(Palette.CARD)
            shape.cornerRadius = ui.dp(14).toFloat()
            card.background = shape
            card.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
            val title = ui.text("", 17f, Palette.TEXT, bold = true)
            val address = ui.text("", 12f, Palette.MUTED)
            val headline = ui.text("", 15f, Palette.TEXT, bold = true)
            headline.setPadding(0, ui.dp(8), 0, 0)
            val details = ui.text("", 12f, Palette.MUTED)
            details.setPadding(0, ui.dp(4), 0, 0)
            val remove = FeatureViews.small(ui, "Remove") {}
            card.addView(title)
            card.addView(address)
            card.addView(headline)
            card.addView(details)
            card.addView(remove, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(10) })
            val holder = Holder(card, title, address, headline, details, remove)
            card.tag = holder
            return holder
        }

        private fun bind(h: Holder, view: ServerView) {
            val card = ServerCards.of(view, System.currentTimeMillis())
            h.title.text = card.title
            h.address.text = card.address
            h.headline.text = card.headline
            h.headline.setTextColor(FeatureViews.toneColor(card.tone))
            h.details.text = (card.details + if (card.updating) listOf("Updating…") else emptyList()).joinToString("\n")
            h.details.visibility = if (h.details.text.isEmpty()) View.GONE else View.VISIBLE
            h.remove.setOnClickListener {
                host.ask("Remove ${card.title}?", "It is only removed from this list.", "Remove") {
                    servers.remove(view.server.key)
                    reload()
                }
            }
        }
    }

    private class Holder(
        val root: View,
        val title: TextView,
        val address: TextView,
        val headline: TextView,
        val details: TextView,
        val remove: Button
    )
}
