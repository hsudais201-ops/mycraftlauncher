package com.mf.minecraftlauncher.core

import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

/** The mouse buttons in GLFW's numbering. */
object MouseButtons {
    const val LEFT = 0
    const val RIGHT = 1
    const val MIDDLE = 2
}

/**
 * Where the touch controls send what the player does. Positions are in pixels of the game's window (not of the phone's
 * screen), keys are GLFW key codes.
 */
interface InputSink {
    fun key(glfwKey: Int, down: Boolean)

    fun mouseButton(button: Int, down: Boolean)

    /** Puts the mouse pointer at this position. While the game has taken the mouse (playing) only the changes matter. */
    fun cursorTo(x: Float, y: Float)

    fun scroll(dx: Double, dy: Double)
}

/** What a button on the screen does. */
sealed interface ControlAction {
    /** Holds [glfwKey] while the finger is on the button; with [toggle] a tap switches the key on or off instead. */
    data class Key(val glfwKey: Int, val toggle: Boolean = false) : ControlAction

    /** Holds a mouse button while the finger is on the button. */
    data class Mouse(val button: Int) : ControlAction

    /** The round pad that holds W, A, S and D. */
    data object Walk : ControlAction

    /** Opens the on-screen keyboard. */
    data object Keyboard : ControlAction
}

/** A round button: [id] is stable, [label] is what is written on it, the numbers are in pixels of the screen. */
data class Control(
    val id: String,
    val label: String,
    val cx: Float,
    val cy: Float,
    val radius: Float,
    val action: ControlAction
) {
    /** How far [x], [y] is from the middle, in radii: 1.0 is the edge. */
    fun distanceInRadii(x: Float, y: Float): Float = hypot(x - cx, y - cy) / radius
}

/** Where the buttons are: thumbs at the bottom, menu buttons at the top, the hotbar numbers along the top middle. */
object ControlLayout {
    private fun letter(c: Char): Int = GlfwKeys.LETTER_A + (c - 'A')

    /** The size every button is measured in: a ninth of the height, but never more than a sixteenth of the width. */
    fun unit(width: Int, height: Int): Float = min(height / 9f, width / 16f)

    fun compute(width: Int, height: Int): List<Control> {
        if (width <= 0 || height <= 0) return emptyList()
        val u = unit(width, height)
        val w = width.toFloat()
        val h = height.toFloat()
        val list = ArrayList<Control>()
        fun add(id: String, label: String, cx: Float, cy: Float, radiusInUnits: Float, action: ControlAction) {
            list.add(Control(id, label, cx, cy, radiusInUnits * u, action))
        }

        // left thumb
        add("walk", "", 2.3f * u, h - 2.3f * u, 2.0f, ControlAction.Walk)
        add("sprint", "Run", 2.3f * u, h - 5.2f * u, 0.75f, ControlAction.Key(GlfwKeys.LEFT_CONTROL, toggle = true))

        // right thumb
        add("jump", "Jump", w - 2.0f * u, h - 2.0f * u, 1.1f, ControlAction.Key(GlfwKeys.SPACE))
        add("hit", "Hit", w - 4.3f * u, h - 1.6f * u, 0.95f, ControlAction.Mouse(MouseButtons.LEFT))
        add("use", "Use", w - 2.0f * u, h - 4.5f * u, 0.9f, ControlAction.Mouse(MouseButtons.RIGHT))
        add("sneak", "Sneak", w - 4.4f * u, h - 3.7f * u, 0.8f, ControlAction.Key(GlfwKeys.LEFT_SHIFT, toggle = true))

        // top left: pause menu, inventory, chat
        add("menu", "Menu", 0.9f * u, 0.9f * u, 0.5f, ControlAction.Key(GlfwKeys.ESCAPE))
        add("inventory", "Bag", 2.1f * u, 0.9f * u, 0.5f, ControlAction.Key(letter('E')))
        add("chat", "Chat", 3.3f * u, 0.9f * u, 0.5f, ControlAction.Key(letter('T')))

        // top right: keyboard, camera view, drop item
        add("keyboard", "Abc", w - 0.9f * u, 0.9f * u, 0.5f, ControlAction.Keyboard)
        add("view", "View", w - 2.1f * u, 0.9f * u, 0.5f, ControlAction.Key(GlfwKeys.F1 + 4))
        add("drop", "Drop", w - 3.3f * u, 0.9f * u, 0.5f, ControlAction.Key(letter('Q')))

        // hotbar slots 1 to 9, top middle
        for (slot in 1..9) {
            add("slot$slot", slot.toString(), w / 2f + (slot - 5) * 0.9f * u, 0.8f * u, 0.4f, ControlAction.Key(GlfwKeys.DIGIT_0 + slot))
        }
        return list
    }
}

/**
 * Turns fingers on the screen into what the game understands: keys, mouse buttons, mouse movement and scrolling.
 *
 * While playing (the game has taken the mouse): the move pad holds W/A/S/D, the round buttons hold their key or mouse
 * button, and a finger on the free area turns the camera. A short tap there uses or places (right click), holding the
 * finger still for a moment hits or breaks (left button, held until the finger lifts).
 *
 * In menus (the mouse pointer is visible): a finger is the mouse, with the left button down while it touches. Holding
 * it still for a moment makes a right click instead. Two fingers moving up or down scroll.
 *
 * The class knows nothing about Android: touch events come in as plain numbers together with their time in milliseconds,
 * and [tick] has to be called every few milliseconds to time holds and clicks.
 */
class TouchInput(
    private val sink: InputSink,
    private val onKeyboard: () -> Unit = {},
    /** Called once when the Menu button is held for [QUIT_HOLD_MS]: the way to stop a game that does not answer. */
    private val onQuit: () -> Unit = {}
) {
    companion object {
        /** Holding the finger still this long (playing) presses the left mouse button. */
        const val HOLD_TO_BREAK_MS = 350L

        /** Holding the finger still this long (in a menu) makes a right click. */
        const val MENU_HOLD_MS = 500L

        /** A click is a press followed, this much later, by the release: the game can miss a press that ends in the same instant. */
        const val CLICK_LENGTH_MS = 40L

        /** The middle of the move pad that does nothing, as a part of its radius. */
        const val WALK_DEAD_ZONE = 0.28f

        /** A tolerance for the finger: a touch this many radii from a button's middle still counts. */
        const val TOUCH_SLACK = 1.15f

        /** Two-finger scrolling: one step of the mouse wheel per this many units of movement. */
        const val SCROLL_STEP_UNITS = 0.6f

        /** How long the Menu button has to be held to ask for the game to be stopped. */
        const val QUIT_HOLD_MS = 1500L
    }

    private enum class Role { CAMERA, POINTER, SCROLL, IGNORED }

    private abstract class Touch(val id: Int)

    private class OnControl(id: Int, val control: Control, val startTime: Long) : Touch(id) {
        var walkKeys: Set<Int> = emptySet()
        var quitAsked = false
    }

    private class Free(id: Int, val startX: Float, val startY: Float, val startTime: Long, var role: Role) : Touch(id) {
        var lastX = startX
        var lastY = startY
        var moved = false
        var pendingDx = 0f
        var pendingDy = 0f
        var leftHeld = false
        var longDone = false
    }

    private class Release(val time: Long, val action: () -> Unit)

    private var viewW = 0f
    private var viewH = 0f
    private var winW = 0f
    private var winH = 0f
    private var unitPx = 1f

    /** How far the camera turns for a finger movement, 1.0 is the same distance in the game's window. */
    var sensitivity: Float = 1f

    /** A finger has to move this far (in screen pixels) before a touch counts as a movement and not as a tap. */
    var slopPx: Float = 12f

    var controls: List<Control> = emptyList()
        private set

    /** True while the game has taken the mouse (playing), false while a menu shows the pointer. */
    var grabbing: Boolean = false
        private set

    private val touches = LinkedHashMap<Int, Touch>()
    private val toggled = LinkedHashSet<String>()
    private val pending = ArrayList<Release>()
    private var virtualX = 0f
    private var virtualY = 0f
    private var scrollAccum = 0f
    private var scrollAverageY = 0f

    /**
     * Tells the size of the screen view the touches come from and of the game's window the game sees. Whatever is
     * held at that moment is let go: the buttons move.
     */
    fun resize(viewWidth: Int, viewHeight: Int, windowWidth: Int, windowHeight: Int) {
        releaseEverything()
        viewW = viewWidth.toFloat()
        viewH = viewHeight.toFloat()
        winW = windowWidth.toFloat()
        winH = windowHeight.toFloat()
        unitPx = ControlLayout.unit(viewWidth, viewHeight).coerceAtLeast(1f)
        controls = ControlLayout.compute(viewWidth, viewHeight)
    }

    /** True while a finger is on [control] or (for the switches) it is on. */
    fun isActive(control: Control): Boolean =
        control.id in toggled || touches.values.any { it is OnControl && it.control.id == control.id }

    private fun gameX(x: Float): Float = if (viewW > 0f) x * winW / viewW else x
    private fun gameY(y: Float): Float = if (viewH > 0f) y * winH / viewH else y
    private fun scaleX(): Float = if (viewW > 0f) winW / viewW else 1f
    private fun scaleY(): Float = if (viewH > 0f) winH / viewH else 1f

    private fun hitTest(x: Float, y: Float): Control? =
        controls.filter { it.distanceInRadii(x, y) <= TOUCH_SLACK }.minByOrNull { it.distanceInRadii(x, y) }

    // ---- the game takes or gives back the mouse -------------------------------------------------------------------

    fun setGrabbing(grab: Boolean) {
        if (grab == grabbing) return
        for (touch in touches.values) {
            if (touch is Free) {
                if (touch.leftHeld) {
                    sink.mouseButton(MouseButtons.LEFT, false)
                    touch.leftHeld = false
                }
                touch.role = Role.IGNORED
            }
        }
        grabbing = grab
        if (grab) {
            virtualX = winW / 2f
            virtualY = winH / 2f
            sink.cursorTo(virtualX, virtualY)
        }
    }

    // ---- fingers ---------------------------------------------------------------------------------------------------

    fun pointerDown(id: Int, x: Float, y: Float, timeMs: Long) {
        tick(timeMs)
        if (touches.containsKey(id)) pointerUp(id, timeMs)
        val control = hitTest(x, y)
        if (control != null) {
            val touch = OnControl(id, control, timeMs)
            touches[id] = touch
            pressControl(touch, x, y)
            return
        }
        val others = touches.values.filterIsInstance<Free>().filter { it.role == Role.CAMERA || it.role == Role.POINTER }
        if (grabbing) {
            touches[id] = Free(id, x, y, timeMs, if (others.isEmpty()) Role.CAMERA else Role.IGNORED)
        } else if (others.isEmpty()) {
            val free = Free(id, x, y, timeMs, Role.POINTER)
            touches[id] = free
            sink.cursorTo(gameX(x), gameY(y))
            sink.mouseButton(MouseButtons.LEFT, true)
            free.leftHeld = true
        } else {
            // a second finger in a menu: the two of them scroll
            val first = others.first()
            if (first.leftHeld) {
                sink.mouseButton(MouseButtons.LEFT, false)
                first.leftHeld = false
            }
            first.role = Role.SCROLL
            val second = Free(id, x, y, timeMs, Role.SCROLL)
            touches[id] = second
            scrollAccum = 0f
            scrollAverageY = (first.lastY + second.lastY) / 2f
        }
    }

    fun pointerMove(id: Int, x: Float, y: Float, timeMs: Long) {
        tick(timeMs)
        when (val touch = touches[id] ?: return) {
            is OnControl -> if (touch.control.action == ControlAction.Walk) updateWalk(touch, x, y)
            is Free -> when (touch.role) {
                Role.CAMERA -> moveCamera(touch, x, y)
                Role.POINTER -> movePointer(touch, x, y)
                Role.SCROLL -> moveScroll(touch, x, y)
                Role.IGNORED -> {
                    touch.lastX = x
                    touch.lastY = y
                }
            }
        }
    }

    fun pointerUp(id: Int, timeMs: Long) {
        tick(timeMs)
        when (val touch = touches.remove(id) ?: return) {
            is OnControl -> releaseControl(touch)
            is Free -> when (touch.role) {
                Role.CAMERA -> {
                    if (touch.leftHeld) sink.mouseButton(MouseButtons.LEFT, false)
                    else if (!touch.moved) click(MouseButtons.RIGHT, timeMs)
                }
                Role.POINTER -> if (touch.leftHeld) sink.mouseButton(MouseButtons.LEFT, false)
                Role.SCROLL -> {
                    // the finger that stays on the screen must not click when it lifts
                    touches.values.filterIsInstance<Free>().filter { it.role == Role.SCROLL }.forEach { it.role = Role.IGNORED }
                }
                Role.IGNORED -> {}
            }
        }
    }

    /** The system took the touches away (another app came on top, the screen turned off): let go of everything. */
    fun cancelAll() {
        releaseEverything()
    }

    // ---- time ------------------------------------------------------------------------------------------------------

    /** Times holds and finishes clicks; call it every few milliseconds while the game is on screen. */
    fun tick(timeMs: Long) {
        if (pending.isNotEmpty()) {
            val due = pending.filter { it.time <= timeMs }.sortedBy { it.time }
            pending.removeAll(due.toSet())
            due.forEach { it.action() }
        }
        for (touch in touches.values.toList()) {
            if (touch is OnControl) {
                if (!touch.quitAsked && touch.control.id == "menu" && timeMs - touch.startTime >= QUIT_HOLD_MS) {
                    touch.quitAsked = true
                    onQuit()
                }
                continue
            }
            if (touch !is Free || touch.moved) continue
            when (touch.role) {
                Role.CAMERA -> if (!touch.leftHeld && timeMs - touch.startTime >= HOLD_TO_BREAK_MS) {
                    touch.leftHeld = true
                    sink.mouseButton(MouseButtons.LEFT, true)
                }
                Role.POINTER -> if (!touch.longDone && timeMs - touch.startTime >= MENU_HOLD_MS) {
                    touch.longDone = true
                    if (touch.leftHeld) {
                        sink.mouseButton(MouseButtons.LEFT, false)
                        touch.leftHeld = false
                    }
                    click(MouseButtons.RIGHT, timeMs)
                }
                else -> {}
            }
        }
    }

    private fun click(button: Int, timeMs: Long) {
        sink.mouseButton(button, true)
        pending.add(Release(timeMs + CLICK_LENGTH_MS) { sink.mouseButton(button, false) })
    }

    // ---- the free area -----------------------------------------------------------------------------------------------

    private fun moveCamera(touch: Free, x: Float, y: Float) {
        val dx = x - touch.lastX
        val dy = y - touch.lastY
        touch.lastX = x
        touch.lastY = y
        val sendX: Float
        val sendY: Float
        if (!touch.moved) {
            touch.pendingDx += dx
            touch.pendingDy += dy
            if (hypot(x - touch.startX, y - touch.startY) < slopPx) return
            touch.moved = true
            sendX = touch.pendingDx
            sendY = touch.pendingDy
            touch.pendingDx = 0f
            touch.pendingDy = 0f
        } else {
            sendX = dx
            sendY = dy
        }
        virtualX += sendX * scaleX() * sensitivity
        virtualY += sendY * scaleY() * sensitivity
        sink.cursorTo(virtualX, virtualY)
    }

    private fun movePointer(touch: Free, x: Float, y: Float) {
        touch.lastX = x
        touch.lastY = y
        if (!touch.moved && hypot(x - touch.startX, y - touch.startY) >= slopPx) touch.moved = true
        if (!touch.longDone) sink.cursorTo(gameX(x), gameY(y))
    }

    private fun moveScroll(touch: Free, x: Float, y: Float) {
        touch.lastX = x
        touch.lastY = y
        val scrolling = touches.values.filterIsInstance<Free>().filter { it.role == Role.SCROLL }
        if (scrolling.size < 2) return
        val average = scrolling.map { it.lastY }.average().toFloat()
        scrollAccum += average - scrollAverageY
        scrollAverageY = average
        val step = SCROLL_STEP_UNITS * unitPx
        while (scrollAccum >= step) {
            sink.scroll(0.0, 1.0)
            scrollAccum -= step
        }
        while (scrollAccum <= -step) {
            sink.scroll(0.0, -1.0)
            scrollAccum += step
        }
    }

    // ---- the buttons -----------------------------------------------------------------------------------------------

    private fun pressControl(touch: OnControl, x: Float, y: Float) {
        when (val action = touch.control.action) {
            is ControlAction.Key -> if (action.toggle) {
                if (toggled.remove(touch.control.id)) {
                    sink.key(action.glfwKey, false)
                } else {
                    toggled.add(touch.control.id)
                    sink.key(action.glfwKey, true)
                }
            } else {
                sink.key(action.glfwKey, true)
            }
            is ControlAction.Mouse -> sink.mouseButton(action.button, true)
            ControlAction.Walk -> updateWalk(touch, x, y)
            ControlAction.Keyboard -> onKeyboard()
        }
    }

    private fun releaseControl(touch: OnControl) {
        when (val action = touch.control.action) {
            is ControlAction.Key -> if (!action.toggle) sink.key(action.glfwKey, false)
            is ControlAction.Mouse -> sink.mouseButton(action.button, false)
            ControlAction.Walk -> setWalkKeys(touch, emptySet())
            ControlAction.Keyboard -> {}
        }
    }

    private fun updateWalk(touch: OnControl, x: Float, y: Float) {
        val c = touch.control
        val dx = x - c.cx
        val dy = y - c.cy
        if (hypot(dx, dy) < c.radius * WALK_DEAD_ZONE) {
            setWalkKeys(touch, emptySet())
            return
        }
        val degrees = Math.toDegrees(atan2(-dy.toDouble(), dx.toDouble()))
        val sector = (Math.floor((degrees + 22.5 + 360.0) % 360.0 / 45.0)).toInt()
        val w = GlfwKeys.LETTER_A + ('W' - 'A')
        val a = GlfwKeys.LETTER_A
        val s = GlfwKeys.LETTER_A + ('S' - 'A')
        val d = GlfwKeys.LETTER_A + ('D' - 'A')
        val keys = when (sector) {
            0 -> setOf(d)
            1 -> setOf(w, d)
            2 -> setOf(w)
            3 -> setOf(w, a)
            4 -> setOf(a)
            5 -> setOf(s, a)
            6 -> setOf(s)
            else -> setOf(s, d)
        }
        setWalkKeys(touch, keys)
    }

    private fun setWalkKeys(touch: OnControl, keys: Set<Int>) {
        for (key in touch.walkKeys) if (key !in keys) sink.key(key, false)
        for (key in keys) if (key !in touch.walkKeys) sink.key(key, true)
        touch.walkKeys = keys
    }

    // ---- letting go ------------------------------------------------------------------------------------------------

    private fun releaseEverything() {
        for (touch in touches.values.toList()) {
            when (touch) {
                is OnControl -> releaseControl(touch)
                is Free -> if (touch.leftHeld) sink.mouseButton(MouseButtons.LEFT, false)
            }
        }
        touches.clear()
        for (id in toggled.toList()) {
            val action = controls.firstOrNull { it.id == id }?.action
            if (action is ControlAction.Key) sink.key(action.glfwKey, false)
        }
        toggled.clear()
        // clicks that were started finish now, so no button stays pressed
        val due = pending.sortedBy { it.time }
        pending.clear()
        due.forEach { it.action() }
        scrollAccum = 0f
    }
}
