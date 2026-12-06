package com.mf.minecraftlauncher.core

/** The key numbers of GLFW, the window library the game's LWJGL talks to. Letters and digits use their ASCII codes. */
object GlfwKeys {
    const val UNKNOWN = -1

    const val SPACE = 32
    const val APOSTROPHE = 39
    const val COMMA = 44
    const val MINUS = 45
    const val PERIOD = 46
    const val SLASH = 47
    const val DIGIT_0 = 48
    const val SEMICOLON = 59
    const val EQUAL = 61
    const val LETTER_A = 65
    const val LEFT_BRACKET = 91
    const val BACKSLASH = 92
    const val RIGHT_BRACKET = 93
    const val GRAVE_ACCENT = 96

    const val ESCAPE = 256
    const val ENTER = 257
    const val TAB = 258
    const val BACKSPACE = 259
    const val INSERT = 260
    const val DELETE = 261
    const val RIGHT = 262
    const val LEFT = 263
    const val DOWN = 264
    const val UP = 265
    const val PAGE_UP = 266
    const val PAGE_DOWN = 267
    const val HOME = 268
    const val END = 269
    const val CAPS_LOCK = 280
    const val SCROLL_LOCK = 281
    const val NUM_LOCK = 282
    const val PRINT_SCREEN = 283
    const val PAUSE = 284
    const val F1 = 290
    const val KP_0 = 320
    const val KP_DECIMAL = 330
    const val KP_DIVIDE = 331
    const val KP_MULTIPLY = 332
    const val KP_SUBTRACT = 333
    const val KP_ADD = 334
    const val KP_ENTER = 335
    const val KP_EQUAL = 336
    const val LEFT_SHIFT = 340
    const val LEFT_CONTROL = 341
    const val LEFT_ALT = 342
    const val LEFT_SUPER = 343
    const val RIGHT_SHIFT = 344
    const val RIGHT_CONTROL = 345
    const val RIGHT_ALT = 346
    const val RIGHT_SUPER = 347
    const val MENU = 348
}

/** The modifier bits GLFW sends along with every key and mouse button. */
object GlfwMods {
    const val SHIFT = 0x0001
    const val CONTROL = 0x0002
    const val ALT = 0x0004
    const val SUPER = 0x0008
}

/**
 * Turns Android key codes (the numbers of `android.view.KeyEvent`) into GLFW key codes. The Android numbers are written
 * out here, not read from the Android classes, so that the table can be checked without a phone.
 *
 * Keys that only exist on phones (back, volume, camera, ...) have no entry: the screen that receives them decides what
 * they do.
 */
object KeyMap {
    private const val ANDROID_0 = 7
    private const val ANDROID_A = 29
    private const val ANDROID_F1 = 131
    private const val ANDROID_NUMPAD_0 = 144

    private val table: Map<Int, Int> = buildMap {
        for (i in 0..9) put(ANDROID_0 + i, GlfwKeys.DIGIT_0 + i)
        for (i in 0..25) put(ANDROID_A + i, GlfwKeys.LETTER_A + i)
        for (i in 0..11) put(ANDROID_F1 + i, GlfwKeys.F1 + i)
        for (i in 0..9) put(ANDROID_NUMPAD_0 + i, GlfwKeys.KP_0 + i)

        put(19, GlfwKeys.UP)               // DPAD_UP: the arrow keys of a keyboard arrive as D-pad keys
        put(20, GlfwKeys.DOWN)             // DPAD_DOWN
        put(21, GlfwKeys.LEFT)             // DPAD_LEFT
        put(22, GlfwKeys.RIGHT)            // DPAD_RIGHT
        put(55, GlfwKeys.COMMA)            // COMMA
        put(56, GlfwKeys.PERIOD)           // PERIOD
        put(57, GlfwKeys.LEFT_ALT)         // ALT_LEFT
        put(58, GlfwKeys.RIGHT_ALT)        // ALT_RIGHT
        put(59, GlfwKeys.LEFT_SHIFT)       // SHIFT_LEFT
        put(60, GlfwKeys.RIGHT_SHIFT)      // SHIFT_RIGHT
        put(61, GlfwKeys.TAB)              // TAB
        put(62, GlfwKeys.SPACE)            // SPACE
        put(66, GlfwKeys.ENTER)            // ENTER
        put(67, GlfwKeys.BACKSPACE)        // DEL (the backspace key)
        put(68, GlfwKeys.GRAVE_ACCENT)     // GRAVE
        put(69, GlfwKeys.MINUS)            // MINUS
        put(70, GlfwKeys.EQUAL)            // EQUALS
        put(71, GlfwKeys.LEFT_BRACKET)     // LEFT_BRACKET
        put(72, GlfwKeys.RIGHT_BRACKET)    // RIGHT_BRACKET
        put(73, GlfwKeys.BACKSLASH)        // BACKSLASH
        put(74, GlfwKeys.SEMICOLON)        // SEMICOLON
        put(75, GlfwKeys.APOSTROPHE)       // APOSTROPHE
        put(76, GlfwKeys.SLASH)            // SLASH
        put(82, GlfwKeys.MENU)             // MENU
        put(92, GlfwKeys.PAGE_UP)          // PAGE_UP
        put(93, GlfwKeys.PAGE_DOWN)        // PAGE_DOWN
        put(111, GlfwKeys.ESCAPE)          // ESCAPE
        put(112, GlfwKeys.DELETE)          // FORWARD_DEL (the delete key)
        put(113, GlfwKeys.LEFT_CONTROL)    // CTRL_LEFT
        put(114, GlfwKeys.RIGHT_CONTROL)   // CTRL_RIGHT
        put(115, GlfwKeys.CAPS_LOCK)       // CAPS_LOCK
        put(116, GlfwKeys.SCROLL_LOCK)     // SCROLL_LOCK
        put(117, GlfwKeys.LEFT_SUPER)      // META_LEFT
        put(118, GlfwKeys.RIGHT_SUPER)     // META_RIGHT
        put(120, GlfwKeys.PRINT_SCREEN)    // SYSRQ
        put(121, GlfwKeys.PAUSE)           // BREAK
        put(122, GlfwKeys.HOME)            // MOVE_HOME
        put(123, GlfwKeys.END)             // MOVE_END
        put(124, GlfwKeys.INSERT)          // INSERT
        put(143, GlfwKeys.NUM_LOCK)        // NUM_LOCK
        put(154, GlfwKeys.KP_DIVIDE)       // NUMPAD_DIVIDE
        put(155, GlfwKeys.KP_MULTIPLY)     // NUMPAD_MULTIPLY
        put(156, GlfwKeys.KP_SUBTRACT)     // NUMPAD_SUBTRACT
        put(157, GlfwKeys.KP_ADD)          // NUMPAD_ADD
        put(158, GlfwKeys.KP_DECIMAL)      // NUMPAD_DOT
        put(160, GlfwKeys.KP_ENTER)        // NUMPAD_ENTER
        put(161, GlfwKeys.KP_EQUAL)        // NUMPAD_EQUALS
    }

    /** The GLFW key for an Android key code, or [GlfwKeys.UNKNOWN]. */
    fun glfwKey(androidKeyCode: Int): Int = table[androidKeyCode] ?: GlfwKeys.UNKNOWN

    /** The modifier bit a GLFW key switches on while it is held, or 0 for keys that are not modifiers. */
    fun modifierOf(glfwKey: Int): Int = when (glfwKey) {
        GlfwKeys.LEFT_SHIFT, GlfwKeys.RIGHT_SHIFT -> GlfwMods.SHIFT
        GlfwKeys.LEFT_CONTROL, GlfwKeys.RIGHT_CONTROL -> GlfwMods.CONTROL
        GlfwKeys.LEFT_ALT, GlfwKeys.RIGHT_ALT -> GlfwMods.ALT
        GlfwKeys.LEFT_SUPER, GlfwKeys.RIGHT_SUPER -> GlfwMods.SUPER
        else -> 0
    }

    /** All Android key codes that have a mapping (for tests and diagnostics). */
    fun mappedAndroidKeys(): Set<Int> = table.keys
}
