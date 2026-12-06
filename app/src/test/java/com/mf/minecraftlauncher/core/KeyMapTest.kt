package com.mf.minecraftlauncher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Android key numbers used here are those of `android.view.KeyEvent`; they were compared with the constants of the
 * real `KeyEvent.java` (AOSP) and, entry by entry, with the key table of the Zalith Launcher 2 engine when the table was
 * written (see mycraft-core-STATUS.md). These tests protect the table against later edits.
 */
class KeyMapTest {
    @Test fun lettersUseTheirAsciiCodes() {
        for (i in 0..25) assertEquals("letter $i", 'A'.code + i, KeyMap.glfwKey(29 + i))
    }

    @Test fun digitsUseTheirAsciiCodes() {
        for (i in 0..9) assertEquals("digit $i", '0'.code + i, KeyMap.glfwKey(7 + i))
    }

    @Test fun functionKeysAndTheNumberPad() {
        assertEquals(290, KeyMap.glfwKey(131))   // F1
        assertEquals(301, KeyMap.glfwKey(142))   // F12
        assertEquals(320, KeyMap.glfwKey(144))   // NUMPAD_0
        assertEquals(329, KeyMap.glfwKey(153))   // NUMPAD_9
        assertEquals(335, KeyMap.glfwKey(160))   // NUMPAD_ENTER, not the same as ENTER
        assertEquals(257, KeyMap.glfwKey(66))    // ENTER
    }

    @Test fun theKeysOfTheGameControls() {
        assertEquals(87, KeyMap.glfwKey(51))     // W
        assertEquals(65, KeyMap.glfwKey(29))     // A
        assertEquals(83, KeyMap.glfwKey(47))     // S
        assertEquals(68, KeyMap.glfwKey(32))     // D
        assertEquals(32, KeyMap.glfwKey(62))     // SPACE
        assertEquals(256, KeyMap.glfwKey(111))   // ESCAPE
        assertEquals(258, KeyMap.glfwKey(61))    // TAB
        assertEquals(259, KeyMap.glfwKey(67))    // DEL is the backspace key
        assertEquals(261, KeyMap.glfwKey(112))   // FORWARD_DEL is the delete key
        assertEquals(340, KeyMap.glfwKey(59))    // SHIFT_LEFT
        assertEquals(341, KeyMap.glfwKey(113))   // CTRL_LEFT
        assertEquals(342, KeyMap.glfwKey(57))    // ALT_LEFT
        assertEquals(69, KeyMap.glfwKey(33))     // E
        assertEquals(81, KeyMap.glfwKey(45))     // Q
    }

    @Test fun arrowKeysArriveAsDpadKeys() {
        assertEquals(265, KeyMap.glfwKey(19))
        assertEquals(264, KeyMap.glfwKey(20))
        assertEquals(263, KeyMap.glfwKey(21))
        assertEquals(262, KeyMap.glfwKey(22))
    }

    /** The numbers are those of GLFW's `glfw3.h`, written out here on purpose so that a slip in the table is caught. */
    @Test fun navigationAndLockKeys() {
        assertEquals(260, KeyMap.glfwKey(124))   // INSERT
        assertEquals(266, KeyMap.glfwKey(92))    // PAGE_UP
        assertEquals(267, KeyMap.glfwKey(93))    // PAGE_DOWN
        assertEquals(268, KeyMap.glfwKey(122))   // MOVE_HOME
        assertEquals(269, KeyMap.glfwKey(123))   // MOVE_END
        assertEquals(280, KeyMap.glfwKey(115))   // CAPS_LOCK
        assertEquals(281, KeyMap.glfwKey(116))   // SCROLL_LOCK
        assertEquals(282, KeyMap.glfwKey(143))   // NUM_LOCK
        assertEquals(283, KeyMap.glfwKey(120))   // SYSRQ is Print Screen
        assertEquals(284, KeyMap.glfwKey(121))   // BREAK is Pause
        assertEquals(343, KeyMap.glfwKey(117))   // META_LEFT
        assertEquals(347, KeyMap.glfwKey(118))   // META_RIGHT
        assertEquals(348, KeyMap.glfwKey(82))    // MENU
        assertEquals(284, GlfwKeys.PAUSE)
        assertEquals(348, GlfwKeys.MENU)
    }

    @Test fun punctuation() {
        assertEquals(44, KeyMap.glfwKey(55))     // COMMA
        assertEquals(46, KeyMap.glfwKey(56))     // PERIOD
        assertEquals(47, KeyMap.glfwKey(76))     // SLASH
        assertEquals(96, KeyMap.glfwKey(68))     // GRAVE
        assertEquals(45, KeyMap.glfwKey(69))     // MINUS
        assertEquals(61, KeyMap.glfwKey(70))     // EQUALS
        assertEquals(91, KeyMap.glfwKey(71))     // LEFT_BRACKET
        assertEquals(93, KeyMap.glfwKey(72))     // RIGHT_BRACKET
        assertEquals(92, KeyMap.glfwKey(73))     // BACKSLASH
        assertEquals(59, KeyMap.glfwKey(74))     // SEMICOLON
        assertEquals(39, KeyMap.glfwKey(75))     // APOSTROPHE
    }

    @Test fun keysOnlyPhonesHaveAreNotMapped() {
        for (code in listOf(0, 1, 2, 3, 4, 5, 6, 24, 25, 26, 27, 28, 84, 85, 164, 999, -5)) {
            assertEquals("code $code", GlfwKeys.UNKNOWN, KeyMap.glfwKey(code))
        }
    }

    @Test fun noTwoAndroidKeysShareAGameKey() {
        val keys = KeyMap.mappedAndroidKeys()
        val targets = keys.map { KeyMap.glfwKey(it) }
        assertEquals(keys.size, targets.toSet().size)
        assertTrue(targets.none { it == GlfwKeys.UNKNOWN })
        assertEquals("the table has all 105 entries", 105, keys.size)
    }

    @Test fun modifierKeysSwitchTheirBitOn() {
        assertEquals(GlfwMods.SHIFT, KeyMap.modifierOf(KeyMap.glfwKey(59)))
        assertEquals(GlfwMods.SHIFT, KeyMap.modifierOf(KeyMap.glfwKey(60)))
        assertEquals(GlfwMods.CONTROL, KeyMap.modifierOf(KeyMap.glfwKey(113)))
        assertEquals(GlfwMods.CONTROL, KeyMap.modifierOf(KeyMap.glfwKey(114)))
        assertEquals(GlfwMods.ALT, KeyMap.modifierOf(KeyMap.glfwKey(57)))
        assertEquals(GlfwMods.ALT, KeyMap.modifierOf(KeyMap.glfwKey(58)))
        assertEquals(GlfwMods.SUPER, KeyMap.modifierOf(KeyMap.glfwKey(117)))
        assertEquals(GlfwMods.SUPER, KeyMap.modifierOf(KeyMap.glfwKey(118)))
        assertEquals(0, KeyMap.modifierOf(KeyMap.glfwKey(51)))
        assertEquals(0, KeyMap.modifierOf(GlfwKeys.CAPS_LOCK))
        assertEquals(0, KeyMap.modifierOf(GlfwKeys.UNKNOWN))
    }

    @Test fun theBitsAreTheOnesTheBridgeUses() {
        // org.lwjgl.glfw.CallbackBridge (Java) has its own copy of these three numbers
        assertEquals(0x1, GlfwMods.SHIFT)
        assertEquals(0x2, GlfwMods.CONTROL)
        assertEquals(0x4, GlfwMods.ALT)
        assertEquals(0x8, GlfwMods.SUPER)
    }
}
