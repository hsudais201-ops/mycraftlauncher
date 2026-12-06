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
import com.mf.minecraftlauncher.core.FriendList
import com.mf.minecraftlauncher.core.FriendRow
import com.mf.minecraftlauncher.core.FriendRows
import com.mf.minecraftlauncher.core.PresenceText
import com.mf.minecraftlauncher.core.SavedServer
import com.mf.minecraftlauncher.core.SavedServers
import com.mf.minecraftlauncher.core.ServerCards
import com.mf.minecraftlauncher.core.ServerView
import com.mf.minecraftlauncher.core.ServerWatcher
import com.mf.minecraftlauncher.ui.FeatureViews
import com.mf.minecraftlauncher.ui.Palette
import com.mf.minecraftlauncher.ui.Throttled
import java.io.File

/**
 * Social Hub: a friends list and who of them is online. "Online" is only what can be known without an account: a friend is
 * online when the player list of one of the servers the player added contains their name. The screen says so plainly.
 * It has two tabs, Friends and Servers (the servers to look on).
 */
class SocialHubScreen(private val host: FeatureHost) : FeatureScreen {
    companion object {
        const val ID = "social_hub"
        private const val REFRESH_MS = 45_000L
    }

    private val ui = host.ui
    private val friends = FriendList(File(host.dataDir, "friends.json"))
    private val servers = SavedServers(File(host.dataDir, "servers.json"))
    private val watcher = ServerWatcher(host.pinger, host.network)
    private val redraw = Throttled(host.handler, 150) { render() }
    private val tick = object : Runnable {
        override fun run() {
            if (!watcher.isChecking()) watcher.refresh() // slow servers must not pile up questions
            host.handler.postDelayed(this, REFRESH_MS)
        }
    }

    private var showingFriends = true
    private val friendAdapter = FriendAdapter()
    private val serverAdapter = ServerAdapter()

    private lateinit var friendsTab: Button
    private lateinit var serversTab: Button
    private lateinit var friendInput: EditText
    private lateinit var friendError: TextView
    private lateinit var friendForm: View
    private lateinit var serverNameInput: EditText
    private lateinit var serverAddressInput: EditText
    private lateinit var serverError: TextView
    private lateinit var serverForm: View
    private lateinit var info: TextView
    private lateinit var empty: TextView
    private lateinit var list: ListView
    private lateinit var refreshButton: Button

    override fun build(): View {
        val root = ui.vertical()
        root.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), 0)

        val tabs = ui.row()
        friendsTab = ui.button("Friends", primary = true) { select(true) }
        serversTab = ui.button("Servers") { select(false) }
        tabs.addView(friendsTab, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = ui.dp(6) })
        tabs.addView(serversTab, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(tabs)
        root.addView(ui.space(8))

        // friends form
        friendInput = ui.input("Friend's player name", 16)
        friendError = FeatureViews.error(ui)
        val addFriend = ui.button("Add friend", primary = true) { addFriend() }
        friendForm = ui.card(friendInput, friendError, ui.space(6), addFriend)
        root.addView(friendForm)

        // servers form
        serverNameInput = ui.input("Name (optional)", SavedServers.MAX_NAME)
        serverAddressInput = ui.input("Address, for example play.example.com:25565", 255)
        serverError = FeatureViews.error(ui)
        val addServer = ui.button("Add server", primary = true) { addServer() }
        serverForm = ui.card(serverNameInput, serverAddressInput, serverError, ui.space(6), addServer)
        root.addView(serverForm)

        refreshButton = ui.button("Check again") { watcher.refresh() }
        root.addView(refreshButton)

        info = ui.text("", 12f, Palette.MUTED)
        info.setPadding(ui.dp(4), ui.dp(8), ui.dp(4), ui.dp(4))
        root.addView(info)

        empty = ui.text("", 15f, Palette.MUTED)
        empty.setPadding(ui.dp(4), ui.dp(12), ui.dp(4), 0)
        root.addView(empty)

        list = ListView(host.activity)
        list.divider = ColorDrawable(Color.TRANSPARENT)
        list.dividerHeight = ui.dp(8)
        list.selector = ColorDrawable(Color.TRANSPARENT)
        list.clipToPadding = false
        list.setPadding(0, 0, 0, ui.dp(16))
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        select(true)
        return root
    }

    override fun onShow() {
        watcher.setListener { redraw.request() }
        watcher.setServers(servers.list())
        watcher.refresh()
        host.handler.removeCallbacks(tick)
        host.handler.postDelayed(tick, REFRESH_MS)
        render()
    }

    override fun onHide() {
        host.handler.removeCallbacks(tick)
        watcher.setListener(null)
        redraw.cancel()
    }

    private fun select(friendsTabShown: Boolean) {
        showingFriends = friendsTabShown
        paint(friendsTab, friendsTabShown)
        paint(serversTab, !friendsTabShown)
        friendForm.visibility = if (friendsTabShown) View.VISIBLE else View.GONE
        serverForm.visibility = if (friendsTabShown) View.GONE else View.VISIBLE
        list.adapter = if (friendsTabShown) friendAdapter else serverAdapter
        render()
    }

    private fun paint(tab: Button, selected: Boolean) {
        tab.setTextColor(if (selected) Palette.ON_ACCENT else Palette.TEXT)
        (tab.background as? GradientDrawable)?.setColor(if (selected) Palette.ACCENT else Palette.BUTTON)
    }

    private fun addFriend() {
        try {
            friends.add(friendInput.text.toString())
        } catch (e: FeatureException) {
            friendError.text = e.message
            friendError.visibility = View.VISIBLE
            return
        }
        friendInput.setText("")
        friendError.visibility = View.GONE
        render()
    }

    private fun addServer() {
        try {
            servers.add(serverNameInput.text.toString(), serverAddressInput.text.toString())
        } catch (e: FeatureException) {
            serverError.text = e.message
            serverError.visibility = View.VISIBLE
            return
        }
        serverNameInput.setText("")
        serverAddressInput.setText("")
        serverError.visibility = View.GONE
        watcher.setServers(servers.list())
        watcher.refresh()
        render()
    }

    private fun render() {
        val savedServers = servers.list()
        if (showingFriends) {
            val rows = FriendRows.build(friends.list(), savedServers.size, watcher.checks(), watcher.isChecking())
            friendAdapter.set(rows)
            empty.text = "No friends yet. Add a player name to see when they are on one of your servers."
            empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
            list.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
            info.text = PresenceText.HONEST_NOTE
            info.visibility = View.VISIBLE
            refreshButton.visibility = if (savedServers.isEmpty()) View.GONE else View.VISIBLE
            if (savedServers.isEmpty() && rows.isNotEmpty()) {
                info.text = "Add a server on the Servers tab: friends are looked for in the player lists of your servers. " + PresenceText.HONEST_NOTE
            }
        } else {
            val views = watcher.views()
            serverAdapter.set(views)
            empty.text = "No servers yet. Add the servers your friends play on."
            empty.visibility = if (views.isEmpty()) View.VISIBLE else View.GONE
            list.visibility = if (views.isEmpty()) View.GONE else View.VISIBLE
            info.visibility = View.GONE
            refreshButton.visibility = if (views.isEmpty()) View.GONE else View.VISIBLE
        }
        refreshButton.isEnabled = !watcher.isChecking()
    }

    private fun card(): LinearLayout {
        val card = ui.vertical()
        val shape = GradientDrawable()
        shape.setColor(Palette.CARD)
        shape.cornerRadius = ui.dp(14).toFloat()
        card.background = shape
        card.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10))
        return card
    }

    private inner class FriendAdapter : BaseAdapter() {
        private var rows: List<FriendRow> = emptyList()

        fun set(newRows: List<FriendRow>) {
            rows = newRows
            notifyDataSetChanged()
        }

        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): FriendRow = rows[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val h = (convertView?.tag as? Holder) ?: create()
            val row = rows[position]
            h.name.text = row.name
            h.line.text = row.line.text
            h.line.setTextColor(FeatureViews.toneColor(row.line.tone))
            h.remove.setOnClickListener {
                host.ask("Remove ${row.name}?", "They are only removed from your friends list.", "Remove") {
                    friends.remove(row.name)
                    render()
                }
            }
            return h.root
        }

        private fun create(): Holder {
            val card = card()
            val top = ui.row()
            top.gravity = android.view.Gravity.CENTER_VERTICAL
            val texts = ui.vertical()
            val name = ui.text("", 16f, Palette.TEXT, bold = true)
            val line = ui.text("", 13f, Palette.MUTED)
            texts.addView(name)
            texts.addView(line)
            top.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val remove = FeatureViews.small(ui, "Remove") {}
            top.addView(remove)
            card.addView(top)
            val holder = Holder(card, name, line, remove)
            card.tag = holder
            return holder
        }
    }

    private inner class ServerAdapter : BaseAdapter() {
        private var views: List<ServerView> = emptyList()

        fun set(newViews: List<ServerView>) {
            views = newViews
            notifyDataSetChanged()
        }

        override fun getCount(): Int = views.size
        override fun getItem(position: Int): ServerView = views[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val h = (convertView?.tag as? Holder) ?: create()
            val view = views[position]
            val model = ServerCards.of(view, System.currentTimeMillis())
            h.name.text = "${model.title}  ·  ${model.address}"
            h.line.text = model.headline
            h.line.setTextColor(FeatureViews.toneColor(model.tone))
            h.remove.setOnClickListener { askRemove(view.server) }
            return h.root
        }

        private fun create(): Holder {
            val card = card()
            val top = ui.row()
            top.gravity = android.view.Gravity.CENTER_VERTICAL
            val texts = ui.vertical()
            val name = ui.text("", 15f, Palette.TEXT, bold = true)
            val line = ui.text("", 13f, Palette.MUTED)
            texts.addView(name)
            texts.addView(line)
            top.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val remove = FeatureViews.small(ui, "Remove") {}
            top.addView(remove)
            card.addView(top)
            val holder = Holder(card, name, line, remove)
            card.tag = holder
            return holder
        }
    }

    private fun askRemove(server: SavedServer) {
        host.ask("Remove ${server.name}?", "It is only removed from the servers Social Hub looks on.", "Remove") {
            servers.remove(server.key)
            watcher.setServers(servers.list())
            render()
        }
    }

    private class Holder(val root: View, val name: TextView, val line: TextView, val remove: Button)
}
