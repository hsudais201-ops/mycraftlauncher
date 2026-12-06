package com.mf.minecraftlauncher.core

// The words the two built-in features show. They are made here, from real answers, so that they can be tested without a phone;
// the screens only put them on the display.

enum class Tone { GOOD, WARN, BAD, NEUTRAL }

/** What one server card says. [headline] is the first, big line; [details] are the small lines below it. */
data class ServerCardModel(
    val title: String,
    val address: String,
    val headline: String,
    val details: List<String>,
    val tone: Tone,
    /** True while a new question is on its way and the card still shows the previous answer. */
    val updating: Boolean
)

object ServerCards {
    const val GOOD_PING_MS = 150
    const val OKAY_PING_MS = 400

    fun reason(failure: PingFailure): String = when (failure) {
        PingFailure.UNKNOWN_HOST -> "address not found"
        PingFailure.REFUSED -> "connection refused"
        PingFailure.TIMED_OUT -> "no answer in time"
        PingFailure.UNREACHABLE -> "network unreachable"
        PingFailure.CLOSED -> "connection closed"
        PingFailure.BAD_RESPONSE -> "not a Minecraft answer"
    }

    fun toneOfPing(latencyMs: Long): Tone = when {
        latencyMs <= GOOD_PING_MS -> Tone.GOOD
        latencyMs <= OKAY_PING_MS -> Tone.WARN
        else -> Tone.BAD
    }

    fun of(view: ServerView, nowMs: Long): ServerCardModel {
        val title = view.server.name
        val address = view.server.address.display
        val checked = view.lastAtMs?.let { "Checked ${AgeText.describe(it, nowMs)}" }
        return when (val last = view.last) {
            null -> ServerCardModel(title, address, if (view.checking) "Checking…" else "Not checked yet", emptyList(), Tone.NEUTRAL, false)
            is PingOutcome.Offline -> ServerCardModel(
                title, address, "Offline · ${reason(last.reason)}",
                listOfNotNull(last.detail.takeIf { it.isNotBlank() }, checked), Tone.BAD, view.checking
            )
            is PingOutcome.Online -> {
                val s = last.status
                val players = when {
                    s.playersOnline != null && s.playersMax != null -> " · ${s.playersOnline} / ${s.playersMax} players"
                    s.playersOnline != null -> " · ${s.playersOnline} ${if (s.playersOnline == 1) "player" else "players"}"
                    else -> ""
                }
                val ping = if (s.latencyIsEstimate) "Ping about ${s.latencyMs} ms" else "Ping ${s.latencyMs} ms"
                val names = if (s.sampleNames.isEmpty()) null else {
                    val hidden = (s.playersOnline ?: 0) - s.sampleNames.size
                    "Players: ${s.sampleNames.joinToString(", ")}" + if (hidden > 0) " (and $hidden more not listed)" else ""
                }
                ServerCardModel(
                    title, address, "Online$players",
                    listOfNotNull(ping, s.versionName?.let { "Version $it" }, s.motd.takeIf { it.isNotBlank() }, names, checked),
                    toneOfPing(s.latencyMs), view.checking
                )
            }
        }
    }
}

data class PresenceLine(val text: String, val tone: Tone)

object PresenceText {
    /**
     * [presence] is what [FriendPresence] worked out, or null when it was not worked out yet; [checking] is true while some
     * server is still being asked (a friend who is not seen yet may still turn up).
     */
    fun of(presence: Presence?, checking: Boolean): PresenceLine = when {
        presence is Presence.Seen -> PresenceLine("Online on ${presence.servers.joinToString(", ")}", Tone.GOOD)
        checking -> PresenceLine("Checking…", Tone.NEUTRAL)
        presence == null -> PresenceLine("Not checked yet", Tone.NEUTRAL)
        presence == Presence.NotSeen -> PresenceLine("Not seen online", Tone.NEUTRAL)
        presence is Presence.Unknown -> PresenceLine(
            when (presence.reason) {
                UnknownReason.NO_SERVERS -> "Unknown · add a server to look on"
                UnknownReason.NONE_ANSWERED -> "Unknown · no server answered"
                UnknownReason.LISTS_HIDDEN -> "Unknown · the servers do not show who is on"
            },
            Tone.WARN
        )
        else -> PresenceLine("Not checked yet", Tone.NEUTRAL)
    }

    /** The sentence under the friends list; it says what the list can and cannot know. */
    const val HONEST_NOTE =
        "A friend is shown as online when a server you added lists their name. Servers list only some of their players, " +
            "so \"Not seen online\" does not mean offline."
}

/** One line of the friends list: who, what is known, and whether a server listed them. */
data class FriendRow(val name: String, val line: PresenceLine, val online: Boolean)

object FriendRows {
    /**
     * Builds the friends list from what the servers answered. [serverCount] is how many servers Social Hub looks on, [checks]
     * their answers so far, [checking] whether some are still on their way. Friends seen online come first.
     */
    fun build(friends: List<String>, serverCount: Int, checks: List<ServerCheck>, checking: Boolean): List<FriendRow> {
        val presence: Map<String, Presence>? = when {
            serverCount == 0 -> FriendPresence.compute(friends, emptyList())
            checks.isEmpty() -> null
            else -> FriendPresence.compute(friends, checks)
        }
        val rows = friends.map { name ->
            val p = presence?.get(name)
            FriendRow(name, PresenceText.of(p, checking && serverCount > 0), p is Presence.Seen)
        }
        return rows.sortedWith(compareBy({ !it.online }, { it.name.lowercase() }))
    }
}
