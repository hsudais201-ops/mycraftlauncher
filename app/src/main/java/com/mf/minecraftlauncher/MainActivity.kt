package com.mf.minecraftlauncher

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.mf.minecraftlauncher.core.ExitInfo
import com.mf.minecraftlauncher.core.InstallJob
import com.mf.minecraftlauncher.core.InstalledVersion
import com.mf.minecraftlauncher.core.InstalledVersions
import com.mf.minecraftlauncher.core.JobState
import com.mf.minecraftlauncher.core.LogTail
import com.mf.minecraftlauncher.core.MenuAction
import com.mf.minecraftlauncher.core.ManifestEntry
import com.mf.minecraftlauncher.core.OfflineProfile
import com.mf.minecraftlauncher.core.RamPolicy
import com.mf.minecraftlauncher.core.RendererSpec
import com.mf.minecraftlauncher.core.RunOutcome
import com.mf.minecraftlauncher.core.SettingRanges
import com.mf.minecraftlauncher.platform.FeatureServices
import com.mf.minecraftlauncher.platform.InstallJobs
import com.mf.minecraftlauncher.platform.ProcessCheck
import com.mf.minecraftlauncher.platform.Services
import com.mf.minecraftlauncher.platform.Settings
import com.mf.minecraftlauncher.features.FeatureRegistry
import com.mf.minecraftlauncher.ui.FeatureIcons
import com.mf.minecraftlauncher.ui.FeaturesSheet
import com.mf.minecraftlauncher.ui.Palette
import com.mf.minecraftlauncher.ui.Ui
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The launcher screen: player name, game versions (download, remove), settings and the Play button. Everything on it is
 * built in code; the game itself runs in [GameActivity].
 */
class MainActivity : Activity() {
    companion object {
        /** A sentence the game screen leaves for the player when it sends them back here. */
        const val EXTRA_MESSAGE = "message"
        private const val SOURCE_URL = "https://github.com/hsudais201-ops/mycraftlauncher-"
    }

    private lateinit var services: Services
    private lateinit var settings: Settings
    private lateinit var job: InstallJob
    private lateinit var ui: Ui
    private val handler = Handler(Looper.getMainLooper())
    private val io: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        val thread = Thread(runnable, "launcher-io")
        thread.isDaemon = true
        thread
    }
    private val renderQueued = AtomicBoolean(false)

    private lateinit var banner: LinearLayout
    private lateinit var bannerText: TextView
    private lateinit var bannerButton: Button
    private lateinit var nameInput: EditText
    private lateinit var nameError: TextView
    private lateinit var versionSpinner: Spinner
    private lateinit var versionInfo: TextView
    private lateinit var removeButton: Button
    private lateinit var jobBox: LinearLayout
    private lateinit var jobText: TextView
    private lateinit var jobBar: ProgressBar
    private lateinit var jobCancel: Button
    private lateinit var playButton: Button
    private lateinit var features: FeatureServices
    private lateinit var featureIcons: FeatureIcons
    private var featuresSheet: FeaturesSheet? = null

    private var installed: List<InstalledVersion> = emptyList()
    private var runningGamePid: Int? = null
    private var checkingFiles = false
    private var fillingSpinner = false

    // ---- life -----------------------------------------------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        services = Services(applicationContext)
        settings = services.settings
        job = InstallJobs.get(services)
        ui = Ui(this)
        features = FeatureServices.get(applicationContext)
        featureIcons = FeatureIcons(ui, features.io, handler) { featuresSheet?.refresh() }
        features.io.execute { features.installed.prepare() } // reads the list of features before the first tap on "Features"
        setContentView(buildScreen())
    }

    override fun onResume() {
        super.onResume()
        job.setListener { queueRender() }
        refreshVersions()
        checkGame()
        renderJob()
        showPendingMessages()
    }

    override fun onPause() {
        featuresSheet?.dismiss()
        job.setListener(null)
        settings.playerName = nameInput.text.toString().trim()
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    private fun queueRender() {
        if (renderQueued.compareAndSet(false, true)) {
            handler.post {
                renderQueued.set(false)
                renderJob()
            }
        }
    }

    // ---- building the screen -----------------------------------------------------------------------------------------------

    private fun buildScreen(): View {
        val column = ui.vertical()
        column.setPadding(ui.dp(16), ui.dp(20), ui.dp(16), ui.dp(24))

        column.addView(ui.text("MyCraftLauncher", 28f, Palette.ACCENT, bold = true))
        column.addView(ui.text("Unofficial Modified Version", 14f, Palette.WARNING, bold = true))
        column.addView(ui.space(12))

        bannerText = ui.text("", 14f, Palette.TEXT)
        bannerButton = ui.button("Stop it") { stopRunningGame() }
        banner = ui.card(bannerText, bannerButton)
        banner.visibility = View.GONE
        column.addView(banner)

        column.addView(buildAccountCard())
        column.addView(buildVersionCard())
        column.addView(buildJobCard())
        column.addView(buildFeaturesButton())
        column.addView(buildSettingsCard())

        playButton = ui.button("Play", primary = true) { onPlay() }
        playButton.textSize = 20f
        column.addView(playButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(60)))
        column.addView(ui.space(12))

        val links = ui.row()
        links.addView(ui.button("Game log") { showLog() }, weighted())
        links.addView(ui.button("About and licences") { showAbout() }, weighted())
        column.addView(links)

        val scroll = ScrollView(this)
        scroll.setBackgroundColor(Palette.BACKGROUND)
        scroll.isFillViewport = true
        scroll.addView(column)
        return scroll
    }

    // ---- features ----------------------------------------------------------------------------------------------------------------

    private fun buildFeaturesButton(): View {
        val button = ui.button("Features") { showFeatures() }
        val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        params.bottomMargin = ui.dp(12)
        button.layoutParams = params
        return button
    }

    private fun showFeatures() {
        featuresSheet?.dismiss()
        val sheet = FeaturesSheet(this, ui, features.menu(), featureIcons, ::onFeatureAction)
        featuresSheet = sheet
        sheet.show()
    }

    private fun onFeatureAction(action: MenuAction) {
        when (action) {
            MenuAction.OpenStore -> startActivity(Intent(this, FeatureStoreActivity::class.java))
            is MenuAction.OpenFeature -> {
                if (FeatureRegistry.supports(action.entryScreen)) {
                    startActivity(FeatureActivity.intent(this, action.id))
                } else {
                    showMessage("Feature not available", "This feature needs a newer version of MyCraftLauncher.")
                }
            }
        }
    }

    private fun weighted(): LinearLayout.LayoutParams {
        val params = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        params.marginEnd = ui.dp(6)
        return params
    }

    private fun buildAccountCard(): View {
        nameInput = ui.input("Player name", maxLength = 16)
        nameInput.setText(settings.playerName)
        nameError = ui.text("", 12f, Palette.ERROR)
        nameInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

            override fun afterTextChanged(s: Editable?) {
                updateNameError()
                updatePlayButton()
            }
        })
        updateNameError()
        return ui.card(
            ui.text("Account", 18f, Palette.TEXT, bold = true),
            ui.text("Offline account", 14f, Palette.ACCENT),
            nameInput,
            nameError,
            ui.text(
                "An offline account lets you play single-player worlds and servers that allow offline players. " +
                    "Microsoft sign-in is not available in this version.",
                12f, Palette.MUTED
            )
        )
    }

    private fun updateNameError() {
        val name = nameInput.text.toString().trim()
        nameError.text = when {
            name.isEmpty() -> ""
            OfflineProfile.isValidName(name) -> ""
            else -> "Use 3 to 16 letters, digits or underscores."
        }
    }

    private fun buildVersionCard(): View {
        versionSpinner = Spinner(this)
        versionSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (fillingSpinner) return
                installed.getOrNull(position)?.let { settings.selectedVersion = it.id }
                updateVersionInfo()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        versionInfo = ui.text("", 12f, Palette.MUTED)
        removeButton = ui.button("Remove") { askRemove() }
        val buttons = ui.row()
        buttons.addView(ui.button("Download a version") { showDownloadChoice() }, weighted())
        buttons.addView(removeButton, weighted())
        return ui.card(
            ui.text("Game version", 18f, Palette.TEXT, bold = true),
            versionSpinner,
            versionInfo,
            ui.space(6),
            buttons
        )
    }

    private fun buildJobCard(): View {
        jobText = ui.text("", 13f, Palette.TEXT)
        jobBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        jobBar.max = 1000
        jobCancel = ui.button("Cancel download") { job.cancel() }
        jobBox = ui.card(jobText, jobBar, jobCancel)
        jobBox.visibility = View.GONE
        return jobBox
    }

    private fun buildSettingsCard(): View {
        val total = services.totalRamMb
        val maxRam = RamPolicy.maxMb(total)
        val ramLabel = ui.text("", 14f, Palette.TEXT)
        fun showRam(value: Int) {
            ramLabel.text = "Memory for the game: $value MB (this phone has $total MB)"
        }
        val ram = settings.effectiveRamMb(total)
        showRam(ram)
        val minRam = 512.coerceAtMost(maxRam)
        val ramBar = ui.slider(minRam, maxRam, 64, ram) { value ->
            showRam(value)
            settings.ramMb = value
        }

        val rendererGroup = RadioGroup(this)
        val currentRenderer = settings.rendererId
        for (renderer in RendererSpec.ALL) {
            val button = RadioButton(this)
            button.text = when (renderer.id) {
                RendererSpec.GL4ES.id -> "GL4ES (works on most phones)"
                else -> "Krypton Wrapper (faster, needs OpenGL ES 3)"
            }
            button.setTextColor(Palette.TEXT)
            button.tag = renderer.id
            button.isChecked = renderer.id == currentRenderer
            rendererGroup.addView(button)
        }
        rendererGroup.setOnCheckedChangeListener { group, checkedId ->
            val chosen = group.findViewById<View>(checkedId)?.tag as? String
            if (chosen != null) settings.rendererId = chosen
        }

        val javaChoices = listOf(0) + services.bundledJavaMajors()
        val javaSpinner = Spinner(this)
        javaSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            javaChoices.map { if (it == 0) "Java: automatic" else "Java $it" }
        )
        javaSpinner.setSelection(javaChoices.indexOf(settings.javaMajor).coerceAtLeast(0))
        javaSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                settings.javaMajor = javaChoices.getOrElse(position) { 0 }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val resolutionLabel = ui.text("", 14f, Palette.TEXT)
        fun showResolution(value: Int) {
            resolutionLabel.text = "Game resolution: $value% of the screen (lower is faster)"
        }
        showResolution(settings.resolutionPercent)
        val resolutionBar = ui.slider(SettingRanges.RESOLUTION_MIN, SettingRanges.RESOLUTION_MAX, 5, settings.resolutionPercent) { value ->
            showResolution(value)
            settings.resolutionPercent = value
        }

        val sensitivityLabel = ui.text("", 14f, Palette.TEXT)
        fun showSensitivity(value: Int) {
            sensitivityLabel.text = "Camera speed: $value%"
        }
        showSensitivity(settings.sensitivityPercent)
        val sensitivityBar = ui.slider(SettingRanges.SENSITIVITY_MIN, SettingRanges.SENSITIVITY_MAX, 5, settings.sensitivityPercent) { value ->
            showSensitivity(value)
            settings.sensitivityPercent = value
        }

        val jvmInput = ui.input("Extra Java arguments (optional)", singleLine = true)
        jvmInput.setText(settings.jvmArgs)
        jvmInput.addTextChangedListener(simpleWatcher { settings.jvmArgs = it })
        val gameInput = ui.input("Extra game arguments (optional)", singleLine = true)
        gameInput.setText(settings.gameArgs)
        gameInput.addTextChangedListener(simpleWatcher { settings.gameArgs = it })

        return ui.card(
            ui.text("Settings", 18f, Palette.TEXT, bold = true),
            ramLabel, ramBar,
            ui.space(8), ui.text("Graphics", 14f, Palette.ACCENT), rendererGroup,
            ui.space(4), javaSpinner,
            ui.space(8), resolutionLabel, resolutionBar,
            ui.space(8), sensitivityLabel, sensitivityBar,
            ui.space(8), jvmInput, gameInput
        )
    }

    private fun simpleWatcher(onText: (String) -> Unit): TextWatcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

        override fun afterTextChanged(s: Editable?) {
            onText(s?.toString() ?: "")
        }
    }

    // ---- versions -------------------------------------------------------------------------------------------------------------

    private fun refreshVersions() {
        installed = InstalledVersions.list(services.paths.gameRoot)
        fillingSpinner = true
        val names = installed.map { it.id }
        versionSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, if (names.isEmpty()) listOf("No version downloaded yet") else names)
        val saved = settings.selectedVersion
        val index = names.indexOf(saved)
        if (index >= 0) versionSpinner.setSelection(index) else if (names.isNotEmpty()) settings.selectedVersion = names[0]
        fillingSpinner = false
        updateVersionInfo()
        updatePlayButton()
    }

    private fun selected(): InstalledVersion? = installed.getOrNull(versionSpinner.selectedItemPosition)

    private fun updateVersionInfo() {
        val version = selected()
        removeButton.isEnabled = version != null
        versionInfo.text = when {
            version == null -> "Download a version to start playing."
            version.hasWorlds -> "Worlds and settings of ${version.id} are kept in this version's own game folder."
            else -> "Not played yet."
        }
    }

    private fun updatePlayButton() {
        val running = job.state is JobState.Running
        val validName = OfflineProfile.isValidName(nameInput.text.toString().trim())
        playButton.isEnabled = !checkingFiles && !running && runningGamePid == null && selected() != null && validName
        playButton.text = when {
            checkingFiles -> "Checking files…"
            runningGamePid != null -> "Game is running"
            running -> "Download in progress"
            selected() == null -> "Download a version first"
            !validName -> "Enter a player name"
            else -> "Play"
        }
    }

    private fun askRemove() {
        val version = selected() ?: return
        if (job.state is JobState.Running) {
            toast("Wait for the download to finish first")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Remove ${version.id}?")
            .setMessage(
                "The game files of this version are deleted. Your worlds and settings in its game folder are kept, and so are the " +
                    "libraries and sounds that other versions share."
            )
            .setPositiveButton("Remove") { _, _ -> remove(version.id) }
            .setNegativeButton("Keep it", null)
            .show()
    }

    private fun remove(id: String) {
        io.execute {
            val message = try {
                val result = InstalledVersions.remove(services.paths.gameRoot, id)
                if (result.instanceKept) "Removed $id. Your worlds are kept." else "Removed $id."
            } catch (e: Exception) {
                "Could not remove $id: ${e.message}"
            }
            handler.post {
                toast(message)
                refreshVersions()
            }
        }
    }

    // ---- downloading -------------------------------------------------------------------------------------------------------------

    private fun showDownloadChoice() {
        if (job.state is JobState.Running) {
            toast("A download is already running")
            return
        }
        val waiting = AlertDialog.Builder(this).setTitle("Loading the version list…").setMessage("Please wait.").setCancelable(false).show()
        io.execute {
            val result = try {
                Result.success(services.installer.listVersions())
            } catch (e: Exception) {
                Result.failure(e)
            }
            handler.post {
                waiting.dismiss()
                result.fold(
                    onSuccess = { showVersionList(it) },
                    onFailure = { showMessage("Version list", it.message ?: "The list could not be loaded") }
                )
            }
        }
    }

    private fun showVersionList(all: List<ManifestEntry>) {
        val have = installed.map { it.id }.toSet()
        val showAll = CheckBox(this)
        showAll.text = "Show snapshots and old versions"
        showAll.setTextColor(Palette.TEXT)
        val list = ListView(this)
        var shown: List<ManifestEntry> = emptyList()
        fun fill() {
            shown = if (showAll.isChecked) all else all.filter { it.type == "release" }
            val rows = shown.map { entry -> entry.id + if (entry.id in have) "  (downloaded)" else "" }
            list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, rows)
        }
        fill()
        showAll.setOnCheckedChangeListener { _, _ -> fill() }
        val body = ui.vertical()
        body.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), 0)
        body.addView(showAll)
        body.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(320)))
        val dialog = AlertDialog.Builder(this)
            .setTitle("Download a version")
            .setView(body)
            .setNegativeButton("Close", null)
            .create()
        list.setOnItemClickListener { _, _, position, _ ->
            val entry = shown.getOrNull(position) ?: return@setOnItemClickListener
            dialog.dismiss()
            startDownload(entry)
        }
        dialog.show()
    }

    private fun startDownload(entry: ManifestEntry) {
        if (!job.start(entry)) toast("A download is already running")
        updatePlayButton()
    }

    private fun renderJob() {
        when (val state = job.state) {
            JobState.Idle -> jobBox.visibility = View.GONE
            is JobState.Running -> {
                jobBox.visibility = View.VISIBLE
                val progress = state.progress
                if (progress == null) {
                    jobText.text = "Downloading ${state.versionId}…"
                    jobBar.progress = 0
                } else {
                    val megabytes = { bytes: Long -> String.format(Locale.US, "%.1f", bytes / 1048576.0) }
                    jobText.text = "${state.versionId}: ${progress.phase}\n${progress.filesDone} of ${progress.filesTotal} files" +
                        if (progress.bytesTotal > 0) ", ${megabytes(progress.bytesDone)} of ${megabytes(progress.bytesTotal)} MB" else ""
                    jobBar.progress = when {
                        progress.bytesTotal > 0 -> (progress.bytesDone * 1000 / progress.bytesTotal).toInt().coerceIn(0, 1000)
                        progress.filesTotal > 0 -> (progress.filesDone * 1000L / progress.filesTotal).toInt().coerceIn(0, 1000)
                        else -> 0
                    }
                }
                jobCancel.isEnabled = !state.cancelling
                jobCancel.text = if (state.cancelling) "Cancelling…" else "Cancel download"
            }
            is JobState.Finished -> {
                job.acknowledge()
                settings.selectedVersion = state.versionId
                refreshVersions()
                toast("${state.versionId} is ready (${state.downloaded} files downloaded)")
            }
            is JobState.Failed -> {
                job.acknowledge()
                showMessage("Download of ${state.versionId} failed", state.message)
            }
            is JobState.Cancelled -> {
                job.acknowledge()
                toast("Download of ${state.versionId} cancelled")
            }
        }
        updatePlayButton()
    }

    // ---- playing --------------------------------------------------------------------------------------------------------------------

    private fun onPlay() {
        val version = selected() ?: return
        val name = nameInput.text.toString().trim()
        if (!OfflineProfile.isValidName(name)) {
            updateNameError()
            return
        }
        settings.playerName = name
        checkingFiles = true
        updatePlayButton()
        io.execute {
            val complete = services.installer.isComplete(version.id)
            handler.post {
                checkingFiles = false
                updatePlayButton()
                if (complete) startGame(version.id) else offerRepair(version.id)
            }
        }
    }

    private fun startGame(versionId: String) {
        val request = settings.launchRequest(versionId, services.totalRamMb)
        if (request == null) {
            showMessage("Player name", "Enter a player name of 3 to 16 letters, digits or underscores.")
            return
        }
        startActivity(GameActivity.intent(this, request, settings.resolutionPercent, settings.sensitivityPercent))
    }

    private fun offerRepair(versionId: String) {
        AlertDialog.Builder(this)
            .setTitle("Files are missing")
            .setMessage("Some game files of $versionId are missing or incomplete. Download them again? Your worlds are not touched.")
            .setPositiveButton("Repair") { _, _ -> repair(versionId) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun repair(versionId: String) {
        val waiting = AlertDialog.Builder(this).setTitle("Looking up $versionId…").setCancelable(false).show()
        io.execute {
            val result = try {
                Result.success(services.installer.listVersions().firstOrNull { it.id == versionId })
            } catch (e: Exception) {
                Result.failure(e)
            }
            handler.post {
                waiting.dismiss()
                result.fold(
                    onSuccess = { entry ->
                        if (entry == null) {
                            showMessage("Cannot repair", "$versionId is not in Mojang's version list, so it cannot be downloaded again automatically.")
                        } else {
                            startDownload(entry)
                        }
                    },
                    onFailure = { showMessage("Cannot repair", it.message ?: "The version list could not be loaded") }
                )
            }
        }
    }

    // ---- what happened to the last game ---------------------------------------------------------------------------------------------

    private fun showPendingMessages() {
        intent.getStringExtra(EXTRA_MESSAGE)?.let { message ->
            intent.removeExtra(EXTRA_MESSAGE)
            showMessage("Minecraft", message)
        }
    }

    private fun checkGame() {
        val info = services.exitReport.take()
        if (info != null) {
            services.runMarker.end()
            runningGamePid = null
            showExit(info)
        } else {
            when (val outcome = services.runMarker.check { pid -> ProcessCheck.isGameProcess(pid, packageName) }) {
                RunOutcome.NothingToReport -> runningGamePid = null
                is RunOutcome.StillRunning -> runningGamePid = outcome.mark.pid
                is RunOutcome.Vanished -> {
                    services.runMarker.end()
                    runningGamePid = null
                    val tail = LogTail.read(services.paths.gameLog, 16 * 1024, 40)
                    showMessage(
                        "Minecraft ${outcome.mark.versionId} stopped",
                        "The game stopped without saying why. " + LogTail.explain(9, true, tail)
                    )
                }
            }
        }
        banner.visibility = if (runningGamePid != null) View.VISIBLE else View.GONE
        bannerText.text = "Minecraft is still running in the background."
        updatePlayButton()
    }

    private fun showExit(info: ExitInfo) {
        if (info.exitCode == 0 && !info.isSignal) return
        val tail = LogTail.read(services.paths.gameLog, 16 * 1024, 40)
        AlertDialog.Builder(this)
            .setTitle("Minecraft ${info.versionId} ended")
            .setMessage(LogTail.explain(info.exitCode, info.isSignal, tail))
            .setPositiveButton("OK", null)
            .setNeutralButton("Show log") { _, _ -> showLog() }
            .show()
    }

    private fun stopRunningGame() {
        val pid = runningGamePid ?: return
        if (ProcessCheck.isGameProcess(pid, packageName)) Process.killProcess(pid)
        services.runMarker.end()
        runningGamePid = null
        banner.visibility = View.GONE
        updatePlayButton()
    }

    // ---- log, about -------------------------------------------------------------------------------------------------------------------

    private fun showLog() {
        val text = LogTail.read(services.paths.gameLog, 64 * 1024, 300).ifEmpty { "There is no game log yet." }
        val view = TextView(this)
        view.text = text
        view.setTextColor(Palette.TEXT)
        view.typeface = Typeface.MONOSPACE
        view.textSize = 11f
        view.setTextIsSelectable(true)
        view.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8))
        val scroll = ScrollView(this)
        scroll.addView(view)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        AlertDialog.Builder(this)
            .setTitle("Game log (end)")
            .setView(scroll)
            .setPositiveButton("Close", null)
            .setNeutralButton("Copy") { _, _ ->
                val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                manager.setPrimaryClip(ClipData.newPlainText("Game log", text))
                toast("Copied")
            }
            .show()
    }

    private fun showAbout() {
        val info = services.launcherInfo
        val engine = try {
            services.assets.open("engine-source.txt").use { String(it.readBytes(), Charsets.UTF_8).trim() }
        } catch (e: Exception) {
            "not included in this build"
        }
        val text = "MyCraftLauncher ${info.version}\nUnofficial Modified Version\n\nMF, Owner\n\n" +
            "This launcher is built on the game engine of Zalith Launcher 2 (by MovTery and contributors), which is free software " +
            "under the GNU General Public License version 3. This is an unofficial, modified version: the Zalith Launcher developers, " +
            "Mojang and Microsoft do not make, endorse or support it.\n\n" +
            "The launcher also includes OpenJDK, LWJGL, GL4ES, Krypton Wrapper, OpenAL Soft, JNA and Caciocavallo; their licences " +
            "are listed under \"Licences\".\n\n" +
            "Minecraft is a trademark of Mojang Studios. The game is not part of this app; versions are downloaded from Mojang's servers.\n\n" +
            "Source code of this app: $SOURCE_URL\n\nEngine source:\n$engine"
        AlertDialog.Builder(this)
            .setTitle("About")
            .setMessage(text)
            .setPositiveButton("Close", null)
            .setNeutralButton("Licences") { _, _ -> showLicences() }
            .show()
    }

    private fun showLicences() {
        val names = services.assets.list("licenses").sorted()
        if (names.isEmpty()) {
            showMessage("Licences", "The licence files are not part of this build.")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Licences")
            .setItems(names.toTypedArray()) { _, which -> showLicenceText(names[which]) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showLicenceText(name: String) {
        val text = try {
            services.assets.open("licenses/$name").use { String(it.readBytes(), Charsets.UTF_8) }
        } catch (e: Exception) {
            "This file could not be read."
        }
        val view = TextView(this)
        view.text = text
        view.setTextColor(Palette.TEXT)
        view.typeface = Typeface.MONOSPACE
        view.textSize = 11f
        view.setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(8))
        val scroll = ScrollView(this)
        scroll.addView(view)
        AlertDialog.Builder(this).setTitle(name).setView(scroll).setPositiveButton("Close", null).show()
    }

    // ---- small things ------------------------------------------------------------------------------------------------------------------------

    private fun showMessage(title: String, message: String) {
        if (isFinishing) return
        AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("OK", null).show()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }
}
