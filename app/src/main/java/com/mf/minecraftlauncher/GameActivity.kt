package com.mf.minecraftlauncher

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import com.mf.minecraftlauncher.core.ExitInfo
import com.mf.minecraftlauncher.core.GlfwKeys
import com.mf.minecraftlauncher.core.InputSink
import com.mf.minecraftlauncher.core.KeyMap
import com.mf.minecraftlauncher.core.LaunchException
import com.mf.minecraftlauncher.core.LaunchRequest
import com.mf.minecraftlauncher.core.RunMark
import com.mf.minecraftlauncher.core.SettingRanges
import com.mf.minecraftlauncher.core.TaskCancelledException
import com.mf.minecraftlauncher.core.TouchInput
import com.mf.minecraftlauncher.platform.GameRunner
import com.mf.minecraftlauncher.platform.Services
import com.mf.minecraftlauncher.ui.ControlsView
import com.movtery.zalithlauncher.bridge.LoggerBridge
import com.movtery.zalithlauncher.bridge.ZLBridge
import com.movtery.zalithlauncher.bridge.ZLNativeInvoker
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.lwjgl.glfw.CallbackBridge

/**
 * The screen the game draws on. It runs in a process of its own (see the manifest): the game's Java VM can only be
 * created once per process, so every game start gets a fresh one, and a game that is killed by the system does not take
 * the launcher screen with it.
 *
 * What happens here: the window is created, the game is prepared on a background thread (the first time this unpacks
 * Java), the window is handed to the engine, and the VM is started on that same thread, which stays inside it until the
 * game ends. Fingers and keys become game input through [TouchInput] and [CallbackBridge].
 */
class GameActivity : Activity(), SurfaceHolder.Callback, CallbackBridge.Listener, ZLNativeInvoker.Handler, InputSink {
    companion object {
        private const val EXTRA_REQUEST = "request"
        private const val EXTRA_RESOLUTION = "resolution"
        private const val EXTRA_SENSITIVITY = "sensitivity"

        fun intent(context: Context, request: LaunchRequest, resolutionPercent: Int, sensitivityPercent: Int): Intent =
            Intent(context, GameActivity::class.java)
                .putExtra(EXTRA_REQUEST, request.toJson())
                .putExtra(EXTRA_RESOLUTION, resolutionPercent)
                .putExtra(EXTRA_SENSITIVITY, sensitivityPercent)
    }

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var services: Services
    private lateinit var request: LaunchRequest

    private lateinit var surfaceView: SurfaceView
    private lateinit var controls: ControlsView
    private lateinit var status: TextView
    private lateinit var typing: EditText
    private lateinit var touch: TouchInput

    private var windowWidth = 0
    private var windowHeight = 0

    private val firstSizeSent = CountDownLatch(1)
    private var firstSizeDone = false
    private var surfaceGiven = false

    @Volatile private var cancelled = false

    /** True once the game has put up its first picture; input before that has nobody to go to. */
    @Volatile private var inputReady = false
    private val exitHandled = AtomicBoolean(false)
    private var starting = false

    private val ticker = object : Runnable {
        override fun run() {
            touch.tick(SystemClock.uptimeMillis())
            ui.postDelayed(this, 25)
        }
    }

    // ---- window -------------------------------------------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        services = Services(applicationContext)
        request = try {
            LaunchRequest.fromJson(intent.getStringExtra(EXTRA_REQUEST) ?: "")
        } catch (e: LaunchException) {
            leave(e.message ?: "The game could not be started")
            return
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) {
            val attributes = window.attributes
            attributes.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = attributes
        }
        hideSystemUi()

        val resolution = SettingRanges.resolution(intent.getIntExtra(EXTRA_RESOLUTION, SettingRanges.RESOLUTION_DEFAULT))
        val sensitivity = SettingRanges.sensitivity(intent.getIntExtra(EXTRA_SENSITIVITY, SettingRanges.SENSITIVITY_DEFAULT))
        val (screenWidth, screenHeight) = realScreenSize()
        val size = SettingRanges.windowSize(screenWidth, screenHeight, resolution)
        windowWidth = size.first
        windowHeight = size.second

        touch = TouchInput(this, { showKeyboard() }, { askToStop() })
        touch.sensitivity = sensitivity / 100f
        touch.slopPx = 8f * resources.displayMetrics.density
        buildViews()

        try {
            ZLNativeInvoker.setHandler(this)
            CallbackBridge.setListener(this)
        } catch (e: Throwable) {
            leave("The game engine could not be loaded: ${e.message ?: e.javaClass.simpleName}")
            return
        }
        starting = true
        startLaunchThread()
    }

    private fun buildViews() {
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        surfaceView = SurfaceView(this)
        root.addView(surfaceView, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        surfaceView.holder.setFixedSize(windowWidth, windowHeight)
        surfaceView.holder.addCallback(this)

        controls = ControlsView(this, touch)
        controls.onSize = { w, h -> touch.resize(w, h, windowWidth, windowHeight) }
        root.addView(controls, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

        status = TextView(this)
        status.setTextColor(Color.WHITE)
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        status.gravity = Gravity.CENTER
        status.text = "Starting ${request.versionId}…"
        val pad = (16 * resources.displayMetrics.density).toInt()
        status.setPadding(pad, pad, pad, pad)
        root.addView(status, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        typing = EditText(this)
        typing.alpha = 0f
        typing.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        typing.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_NONE
        typing.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (s == null || count <= 0) return
                for (i in start until minOf(start + count, s.length)) typeCharacter(s[i])
            }

            override fun afterTextChanged(s: Editable?) {
                if (s != null && s.isNotEmpty()) s.clear()
            }
        })
        root.addView(typing, FrameLayout.LayoutParams(1, 1))
        setContentView(root)
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }

    @Suppress("DEPRECATION")
    private fun realScreenSize(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= 30) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            return bounds.width() to bounds.height()
        }
        val metrics = DisplayMetrics()
        windowManager.defaultDisplay.getRealMetrics(metrics)
        return metrics.widthPixels to metrics.heightPixels
    }

    override fun onResume() {
        super.onResume()
        if (::touch.isInitialized) ui.post(ticker)
    }

    override fun onPause() {
        if (::touch.isInitialized) {
            ui.removeCallbacks(ticker)
            touch.cancelAll()
        }
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
        if (inputReady) CallbackBridge.setWindowAttrib(CallbackBridge.ATTRIB_FOCUSED, hasFocus)
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
        // The game's Java VM cannot be created twice in one process, so this process must not be reused for another game.
        if (isFinishing) Process.killProcess(Process.myPid())
    }

    // ---- the window the game draws on ----------------------------------------------------------------------------------

    override fun surfaceCreated(holder: SurfaceHolder) {
        try {
            ZLBridge.setupBridgeWindow(holder.surface)
            surfaceGiven = true
        } catch (e: Throwable) {
            leave("The game engine could not use the screen: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (!surfaceGiven) return
        CallbackBridge.sendScreenSize(width, height)
        if (!firstSizeDone) {
            firstSizeDone = true
            firstSizeSent.countDown()
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        if (surfaceGiven) {
            surfaceGiven = false
            try {
                ZLBridge.releaseBridgeWindow()
            } catch (e: Throwable) {
                // the process is going away anyway
            }
        }
    }

    // ---- starting the game ----------------------------------------------------------------------------------------------

    private fun startLaunchThread() {
        val thread = Thread({ launchGame() }, "game-launch")
        thread.start()
    }

    private fun launchGame() {
        val runner = GameRunner(services)
        try {
            val game = runner.prepare(request, windowWidth, windowHeight, { text -> ui.post { status.text = text } }, { cancelled })
            ui.post { status.text = "Starting Minecraft…" }
            while (!firstSizeSent.await(200, TimeUnit.MILLISECONDS)) {
                if (cancelled) throw TaskCancelledException()
            }
            if (cancelled) throw TaskCancelledException()
            services.runMarker.begin(RunMark(Process.myPid(), request.versionId, System.currentTimeMillis()))
            val code = runner.run(game)
            // The exit hook normally reports the end before the VM returns; this is for the case that it did not.
            finishRun(code, false)
        } catch (e: TaskCancelledException) {
            leave(null)
        } catch (e: LaunchException) {
            LoggerBridge.appendInfo("Start failed: ${e.message}")
            leave(e.message ?: "The game could not be started")
        } catch (e: Throwable) {
            LoggerBridge.appendInfo("Start failed: $e")
            leave("The game could not be started: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** The game has put up its first picture. */
    override fun onGraphicOutput() {
        ui.post {
            inputReady = true
            status.visibility = View.GONE
            controls.shown = true
            CallbackBridge.setWindowAttrib(CallbackBridge.ATTRIB_HOVERED, true)
            CallbackBridge.setWindowAttrib(CallbackBridge.ATTRIB_FOCUSED, hasWindowFocus())
            touch.setGrabbing(CallbackBridge.isGrabbing())
            Toast.makeText(this, "Hold Menu for 1.5 seconds to stop the game", Toast.LENGTH_LONG).show()
        }
    }

    override fun onGrabStateChanged(grabbing: Boolean) {
        ui.post { touch.setGrabbing(grabbing) }
    }

    // ---- the game ends ------------------------------------------------------------------------------------------------------

    override fun onGameExit(exitCode: Int, isSignal: Boolean) {
        finishRun(exitCode, isSignal)
    }

    /** Leaves a note for the launcher screen and brings it to the front. The game process is stopped right after by the engine. */
    private fun finishRun(exitCode: Int, isSignal: Boolean) {
        if (!exitHandled.compareAndSet(false, true)) return
        try {
            services.exitReport.write(ExitInfo(request.versionId, exitCode, isSignal, System.currentTimeMillis()))
            services.runMarker.end()
        } catch (e: Exception) {
            // the launcher screen then learns about the end from the marker instead
        }
        openLauncher(null)
    }

    private fun openLauncher(message: String?) {
        val intent = Intent(applicationContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (message != null) intent.putExtra(MainActivity.EXTRA_MESSAGE, message)
        applicationContext.startActivity(intent)
    }

    /** Back to the launcher screen without a game: [message] tells the player why (null when they cancelled). */
    private fun leave(message: String?) {
        if (!exitHandled.compareAndSet(false, true)) return
        try {
            services.runMarker.end()
        } catch (e: Exception) {
            // nothing to clean up
        }
        openLauncher(message)
        ui.post { finish() }
    }

    private fun askToStop() {
        if (isFinishing) return
        AlertDialog.Builder(this)
            .setTitle("Stop the game?")
            .setMessage("Anything that is not saved is lost.")
            .setPositiveButton("Stop") { _, _ -> leave("You stopped the game.") }
            .setNegativeButton("Keep playing", null)
            .show()
    }

    // ---- fingers and keys ------------------------------------------------------------------------------------------------

    override fun key(glfwKey: Int, down: Boolean) {
        if (!inputReady) return
        val modifier = KeyMap.modifierOf(glfwKey)
        if (modifier != 0) CallbackBridge.setModifier(modifier, down)
        CallbackBridge.sendKey(glfwKey, 0, down)
    }

    override fun mouseButton(button: Int, down: Boolean) {
        if (inputReady) CallbackBridge.sendMouseButton(button, down)
    }

    override fun cursorTo(x: Float, y: Float) {
        if (inputReady) CallbackBridge.sendCursorPos(x, y)
    }

    override fun scroll(dx: Double, dy: Double) {
        if (inputReady) CallbackBridge.sendScroll(dx, dy)
    }

    private fun typeCharacter(c: Char) {
        if (inputReady && c.code >= 32 && c.code != 127) CallbackBridge.sendChar(c)
    }

    private fun pressKey(glfwKey: Int) {
        key(glfwKey, true)
        ui.postDelayed({ key(glfwKey, false) }, TouchInput.CLICK_LENGTH_MS)
    }

    private fun showKeyboard() {
        typing.requestFocus()
        val manager = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        manager.showSoftInput(typing, InputMethodManager.SHOW_IMPLICIT)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (inputReady) pressKey(GlfwKeys.ESCAPE) else if (starting) {
                    cancelled = true
                    status.text = "Cancelling…"
                }
            }
            return true
        }
        if (!inputReady) return super.dispatchKeyEvent(event)
        val glfw = KeyMap.glfwKey(code)
        if (glfw == GlfwKeys.UNKNOWN) return super.dispatchKeyEvent(event)
        val down = event.action == KeyEvent.ACTION_DOWN
        if (!down || event.repeatCount == 0) key(glfw, down)
        if (down) {
            val character = event.unicodeChar
            if (character >= 32 && character != 127 && character <= 0xFFFF && !event.isCtrlPressed && !event.isAltPressed) {
                typeCharacter(character.toChar())
            }
        }
        return true
    }

    // ---- link and clipboard --------------------------------------------------------------------------------------------------

    override fun openLink(link: String) {
        val uri = try {
            Uri.parse(link)
        } catch (e: Exception) {
            return
        }
        if (uri.scheme != "https" && uri.scheme != "http") return
        ui.post {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: ActivityNotFoundException) {
                Toast.makeText(this, "No app can open this link", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun clipboardText(): String? {
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = manager.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        return clip.getItemAt(0).coerceToText(this)?.toString()
    }

    private fun setClipboardText(text: String) {
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText("Minecraft", text))
    }

    override fun querySystemClipboard() {
        ui.post { ZLBridge.clipboardReceived(clipboardText() ?: "", "plain") }
    }

    override fun putClipboardData(data: String, mimeType: String) {
        ui.post { setClipboardText(data) }
    }

    override fun onClipboard(type: Int, text: String?): String? {
        when (type) {
            CallbackBridge.CLIPBOARD_COPY -> if (text != null) ui.post { setClipboardText(text) }
            CallbackBridge.CLIPBOARD_PASTE -> return clipboardText()
            CallbackBridge.CLIPBOARD_OPEN -> if (text != null) openLink(text)
        }
        return null
    }
}
