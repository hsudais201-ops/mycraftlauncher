package com.mf.minecraftlauncher.core

import java.util.concurrent.Executor

// The logic behind the screens of the feature system. The Android views only show what these classes say, and call them
// when the player taps; everything here runs (and is tested) without a phone.

// ---- the Features menu and the delete question --------------------------------------------------------------------------

sealed class MenuRow {
    /** The first row, always there, even when no feature is installed. */
    object AddFromStore : MenuRow() {
        const val LABEL = "+ Add feature from store"
    }

    data class Item(val installed: InstalledFeature) : MenuRow()
}

sealed class MenuAction {
    object OpenStore : MenuAction()
    data class OpenFeature(val id: String, val entryScreen: String) : MenuAction()
}

/** The question shown before anything is deleted. */
data class DeleteDialog(val featureId: String, val title: String, val message: String) {
    val cancelLabel: String get() = "Cancel"
    val deleteLabel: String get() = "Delete"
}

sealed class DeleteOutcome {
    data class Removed(val name: String) : DeleteOutcome()
    object NothingAsked : DeleteOutcome()
    data class Failed(val message: String) : DeleteOutcome()
}

/**
 * The list behind the "Features" button: "+ Add feature from store" first, then every installed feature. Tapping a
 * trash icon only asks ([askDelete]); a feature is removed by [confirmDelete] and by nothing else.
 */
class FeaturesMenu(
    private val installed: InstalledFeatures,
    /** The id of the feature the store is installing or updating right now, if any. */
    private val installingId: () -> String? = { null }
) {
    private var askedId: String? = null

    fun rows(): List<MenuRow> = listOf<MenuRow>(MenuRow.AddFromStore) + installed.list().map { MenuRow.Item(it) }

    fun tap(row: MenuRow): MenuAction = when (row) {
        MenuRow.AddFromStore -> MenuAction.OpenStore
        is MenuRow.Item -> MenuAction.OpenFeature(row.installed.feature.id, row.installed.feature.entryScreen)
    }

    /** The id of the feature the open question is about, or null when none is open. */
    val asked: String? get() = askedId

    /** Why [id] cannot be deleted at this moment (it is being updated), or null when it can. */
    fun cannotDelete(id: String): String? {
        if (installingId() != id) return null
        val name = installed.get(id)?.feature?.name ?: id
        return "$name is being updated. Wait for it to finish, or cancel the update in the store first."
    }

    /** Opens the question for [id]; null (and nothing asked) when that feature is not installed or is being updated. */
    fun askDelete(id: String): DeleteDialog? {
        val item = installed.get(id)
        if (item == null || cannotDelete(id) != null) {
            askedId = null
            return null
        }
        askedId = id
        return DeleteDialog(id, "Delete ${item.feature.name}?", "This removes it from your launcher.")
    }

    /** The player pressed Cancel (or closed the question): nothing is removed. */
    fun cancelDelete() {
        askedId = null
    }

    /** The player pressed Delete: removes the feature the question was about, with its files and data. */
    fun confirmDelete(): DeleteOutcome {
        val id = askedId ?: return DeleteOutcome.NothingAsked
        askedId = null
        val name = installed.get(id)?.feature?.name ?: id
        cannotDelete(id)?.let { return DeleteOutcome.Failed(it) }
        return try {
            installed.remove(id)
            DeleteOutcome.Removed(name)
        } catch (e: FeatureException) {
            DeleteOutcome.Failed(e.message ?: "Could not delete $name")
        }
    }
}

// ---- the store screen ----------------------------------------------------------------------------------------------------

sealed class RowStatus {
    object Available : RowStatus()

    /** A newer version than the installed one is in the store. */
    data class UpdateAvailable(val installedVersion: String) : RowStatus()

    object Installed : RowStatus()

    /** [fraction] is null until the first byte arrives; [installing] is true once the download is finished. */
    data class Installing(val fraction: Float?, val installing: Boolean, val cancelling: Boolean) : RowStatus()

    data class Failed(val message: String) : RowStatus()
}

data class StoreRow(val entry: CatalogEntry, val status: RowStatus)

sealed class StoreState {
    object Loading : StoreState() {
        override fun toString() = "Loading"
    }

    data class Error(val message: String) : StoreState()

    /**
     * [notice] is set when the list comes from the copy saved earlier; [busy] is true while one feature installs (the
     * others cannot be started then).
     */
    data class Ready(val rows: List<StoreRow>, val notice: String?, val busy: Boolean) : StoreState()
}

/**
 * The Feature Store screen: loads the catalog (with the offline copy as fallback), shows each feature as available,
 * installing, installed or failed, and starts and cancels installations.
 */
class FeatureStoreController(
    private val loadCatalog: (isCancelled: () -> Boolean) -> CatalogResult,
    private val installed: InstalledFeatures,
    private val job: FeatureJob,
    private val executor: Executor,
    private val describeAge: (savedAtMs: Long) -> String = { "earlier" }
) {
    private enum class Phase { NOT_LOADED, LOADING, FAILED, READY }

    private val lock = Any()
    private var phase = Phase.NOT_LOADED
    private var result: CatalogResult? = null
    private var error: String = ""
    private var generation = 0
    private var onChange: (() -> Unit)? = null

    /** Starts listening: [listener] is called, on whatever thread changed something, whenever [state] may have changed. */
    fun attach(listener: () -> Unit) {
        synchronized(lock) { onChange = listener }
        job.setListener { notifyChange() }
    }

    fun detach() {
        synchronized(lock) {
            onChange = null
            generation++ // a load still running is cancelled and its answer ignored
            if (phase == Phase.LOADING) phase = Phase.NOT_LOADED // so that the next open() loads again instead of waiting forever
        }
        job.setListener(null)
    }

    /** Loads the list the first time the screen opens. */
    fun open() {
        val start = synchronized(lock) { phase == Phase.NOT_LOADED }
        if (start) load()
    }

    /** The retry button, or a refresh: loads the list again. */
    fun retry() {
        val busy = synchronized(lock) { phase == Phase.LOADING }
        if (!busy) load()
    }

    val state: StoreState
        get() {
            val (currentPhase, currentResult, currentError) = synchronized(lock) { Triple(phase, result, error) }
            return when (currentPhase) {
                Phase.NOT_LOADED, Phase.LOADING -> StoreState.Loading
                Phase.FAILED -> StoreState.Error(currentError)
                Phase.READY -> {
                    val catalog = currentResult!!
                    val running = job.state
                    val rows = catalog.entries.map { StoreRow(it, statusOf(it, running)) }
                    val notice = if (catalog.fromCache) {
                        "No connection to the store. Showing the list saved ${describeAge(catalog.savedAtMs)}."
                    } else {
                        null
                    }
                    StoreState.Ready(rows, notice, running is FeatureJobState.Running)
                }
            }
        }

    /** Starts installing (or updating) [id]. False when it cannot start: unknown id, already current, or another install runs. */
    fun install(id: String): Boolean {
        val entry = synchronized(lock) { result?.entries?.firstOrNull { it.id == id } } ?: return false
        val have = installed.versionOf(id)
        if (have != null && FeatureRules.compareVersions(entry.version, have) <= 0) return false
        return job.start(entry) // a finished or failed earlier job is replaced by the new one
    }

    fun cancelInstall() = job.cancel()

    /**
     * One sentence about an installation that has just ended ("Server Stats installed."), given once. A failure is not
     * reported here: it stays on its row, with its reason, until the player tries again.
     */
    fun takeResultMessage(): String? {
        val ended = job.state
        val id = when (ended) {
            is FeatureJobState.Finished -> ended.id
            is FeatureJobState.Cancelled -> ended.id
            else -> return null
        }
        val name = synchronized(lock) { result?.entries?.firstOrNull { it.id == id }?.name }
            ?: installed.get(id)?.feature?.name ?: id
        job.acknowledge()
        return if (ended is FeatureJobState.Finished) "$name installed." else "Installation of $name was cancelled."
    }

    /** Clears a finished, failed or cancelled install after the screen has told the player about it. */
    fun acknowledge() = job.acknowledge()

    private fun statusOf(entry: CatalogEntry, running: FeatureJobState): RowStatus {
        if (running is FeatureJobState.Running && running.id == entry.id) {
            val progress = running.progress
            return RowStatus.Installing(progress?.fraction, progress?.phase == FeaturePhase.INSTALLING, running.cancelling)
        }
        if (running is FeatureJobState.Failed && running.id == entry.id) return RowStatus.Failed(running.message)
        val have = installed.versionOf(entry.id) ?: return RowStatus.Available
        return if (FeatureRules.compareVersions(entry.version, have) > 0) RowStatus.UpdateAvailable(have) else RowStatus.Installed
    }

    private fun load() {
        val mine: Int
        synchronized(lock) {
            generation++
            mine = generation
            phase = Phase.LOADING
        }
        notifyChange()
        executor.execute {
            var loaded: CatalogResult? = null
            var failure = ""
            try {
                loaded = loadCatalog { synchronized(lock) { generation != mine } }
            } catch (e: CatalogException) {
                failure = e.message ?: "The feature store could not be loaded"
            } catch (e: Exception) {
                failure = "The feature store could not be loaded: ${e.javaClass.simpleName}"
            }
            synchronized(lock) {
                if (generation != mine) return@execute
                if (loaded != null) {
                    result = loaded
                    phase = Phase.READY
                } else {
                    error = failure
                    phase = Phase.FAILED
                }
            }
            notifyChange()
        }
    }

    private fun notifyChange() {
        val target = synchronized(lock) { onChange }
        target?.invoke()
    }
}

/** "just now", "5 minutes ago": how long ago the saved copy of the store list was made. */
object AgeText {
    fun describe(savedAtMs: Long, nowMs: Long): String {
        val seconds = (nowMs - savedAtMs) / 1000
        if (seconds < 0) return "earlier"
        val minutes = seconds / 60
        val hours = minutes / 60
        val days = hours / 24
        return when {
            minutes < 1 -> "just now"
            minutes < 60 -> if (minutes == 1L) "1 minute ago" else "$minutes minutes ago"
            hours < 24 -> if (hours == 1L) "1 hour ago" else "$hours hours ago"
            else -> if (days == 1L) "1 day ago" else "$days days ago"
        }
    }
}
