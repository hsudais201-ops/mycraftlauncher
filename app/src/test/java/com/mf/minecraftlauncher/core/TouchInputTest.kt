package com.mf.minecraftlauncher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

private class Recorder : InputSink {
    val events = ArrayList<String>()
    override fun key(glfwKey: Int, down: Boolean) {
        events.add("key $glfwKey ${if (down) "down" else "up"}")
    }

    override fun mouseButton(button: Int, down: Boolean) {
        events.add("mouse $button ${if (down) "down" else "up"}")
    }

    override fun cursorTo(x: Float, y: Float) {
        events.add("cursor $x $y")
    }

    override fun scroll(dx: Double, dy: Double) {
        events.add("scroll $dx $dy")
    }

    /** What happened since the last call. */
    fun take(): List<String> {
        val copy = events.toList()
        events.clear()
        return copy
    }
}

class TouchInputTest {
    private val sink = Recorder()
    private var keyboardRequests = 0
    private var quitRequests = 0
    private val input = TouchInput(sink, { keyboardRequests++ }, { quitRequests++ })

    // a 1280 x 720 screen: one unit is 80 px
    private fun setup(viewW: Int = 1280, viewH: Int = 720, winW: Int = 1280, winH: Int = 720) {
        input.resize(viewW, viewH, winW, winH)
        sink.take()
    }

    private fun control(id: String): Control = input.controls.first { it.id == id }

    private fun play() {
        input.setGrabbing(true)
        sink.take()
    }

    private val w = GlfwKeys.LETTER_A + ('W' - 'A')
    private val a = GlfwKeys.LETTER_A
    private val s = GlfwKeys.LETTER_A + ('S' - 'A')
    private val d = GlfwKeys.LETTER_A + ('D' - 'A')

    // ---- the layout --------------------------------------------------------------------------------------------------

    @Test fun theButtonsFitEveryScreenShape() {
        val sizes = listOf(
            1280 to 720, 1920 to 1080, 960 to 540, 2400 to 1080, 1024 to 768, 800 to 480, 2560 to 1440,
            854 to 480, 1560 to 720, 2340 to 1080, 640 to 360, 1600 to 720, 2000 to 1200, 1440 to 720, 3200 to 1440
        )
        for ((width, height) in sizes) {
            val controls = ControlLayout.compute(width, height)
            val label = "${width}x$height"
            assertEquals(label, controls.map { it.id }.toSet().size, controls.size)
            for (c in controls) {
                assertTrue("$label ${c.id} left", c.cx - c.radius >= -0.01f)
                assertTrue("$label ${c.id} right", c.cx + c.radius <= width + 0.01f)
                assertTrue("$label ${c.id} top", c.cy - c.radius >= -0.01f)
                assertTrue("$label ${c.id} bottom", c.cy + c.radius <= height + 0.01f)
            }
            for (i in controls.indices) for (j in i + 1 until controls.size) {
                val p = controls[i]
                val q = controls[j]
                assertTrue("$label ${p.id} touches ${q.id}", hypot(p.cx - q.cx, p.cy - q.cy) >= p.radius + q.radius - 0.01f)
            }
        }
    }

    @Test fun noButtonsForAnEmptyScreen() {
        assertTrue(ControlLayout.compute(0, 720).isEmpty())
        assertTrue(ControlLayout.compute(1280, 0).isEmpty())
    }

    @Test fun theHotbarSlotsAreTheNumberKeysOneToNineInOrder() {
        val controls = ControlLayout.compute(1280, 720)
        var lastX = -1f
        for (slot in 1..9) {
            val c = controls.first { it.id == "slot$slot" }
            assertEquals(ControlAction.Key(GlfwKeys.DIGIT_0 + slot), c.action)
            assertEquals(slot.toString(), c.label)
            assertTrue(c.cx > lastX)
            lastX = c.cx
        }
        assertEquals(640f, controls.first { it.id == "slot5" }.cx, 0.01f)
    }

    @Test fun theMainButtonsDoWhatTheirNamesSay() {
        val byId = ControlLayout.compute(1280, 720).associateBy { it.id }
        assertEquals(ControlAction.Walk, byId.getValue("walk").action)
        assertEquals(ControlAction.Key(GlfwKeys.SPACE), byId.getValue("jump").action)
        assertEquals(ControlAction.Key(GlfwKeys.LEFT_SHIFT, toggle = true), byId.getValue("sneak").action)
        assertEquals(ControlAction.Key(GlfwKeys.LEFT_CONTROL, toggle = true), byId.getValue("sprint").action)
        assertEquals(ControlAction.Mouse(MouseButtons.LEFT), byId.getValue("hit").action)
        assertEquals(ControlAction.Mouse(MouseButtons.RIGHT), byId.getValue("use").action)
        assertEquals(ControlAction.Key(GlfwKeys.ESCAPE), byId.getValue("menu").action)
        assertEquals(ControlAction.Key('E'.code), byId.getValue("inventory").action)
        assertEquals(ControlAction.Key('T'.code), byId.getValue("chat").action)
        assertEquals(ControlAction.Key('Q'.code), byId.getValue("drop").action)
        assertEquals(ControlAction.Key(GlfwKeys.F1 + 4), byId.getValue("view").action)
        assertEquals(ControlAction.Keyboard, byId.getValue("keyboard").action)
    }

    // ---- playing: the free area ---------------------------------------------------------------------------------------

    @Test fun takingTheMouseCentersThePointer() {
        setup()
        input.setGrabbing(true)
        assertEquals(listOf("cursor 640.0 360.0"), sink.take())
        input.setGrabbing(true)
        assertTrue("nothing changes when it is already taken", sink.take().isEmpty())
    }

    @Test fun aShortTapWhilePlayingIsARightClickThatEndsLater() {
        setup(); play()
        input.pointerDown(0, 640f, 360f, 0)
        input.pointerUp(0, 100)
        assertEquals(listOf("mouse 1 down"), sink.take())
        input.tick(120)
        assertTrue("the release comes after the click time", sink.take().isEmpty())
        input.tick(100 + TouchInput.CLICK_LENGTH_MS)
        assertEquals(listOf("mouse 1 up"), sink.take())
    }

    @Test fun holdingStillWhilePlayingPressesTheLeftButtonUntilTheFingerLifts() {
        setup(); play()
        input.pointerDown(0, 640f, 360f, 0)
        input.tick(TouchInput.HOLD_TO_BREAK_MS - 1)
        assertTrue(sink.take().isEmpty())
        input.tick(TouchInput.HOLD_TO_BREAK_MS)
        assertEquals(listOf("mouse 0 down"), sink.take())
        input.tick(2000)
        assertTrue("it is pressed once", sink.take().isEmpty())
        input.pointerUp(0, 2100)
        assertEquals(listOf("mouse 0 up"), sink.take())
    }

    @Test fun aTapThatCameJustBeforeTheHoldTimeIsStillATap() {
        setup(); play()
        input.pointerDown(0, 640f, 360f, 0)
        input.pointerUp(0, TouchInput.HOLD_TO_BREAK_MS - 1)
        assertEquals(listOf("mouse 1 down"), sink.take())
    }

    @Test fun theHoldIsNoticedEvenWhenTheTimerDidNotRunBeforeTheFingerLifted() {
        setup(); play()
        input.pointerDown(0, 640f, 360f, 0)
        input.pointerUp(0, 500)
        // the clock check inside pointerUp pressed and then released the left button: it was a hold, not a tap
        assertEquals(listOf("mouse 0 down", "mouse 0 up"), sink.take())
    }

    @Test fun draggingTurnsTheCameraByTheMovementAfterTheFirstFewPixels() {
        setup(); play()
        input.slopPx = 12f
        input.pointerDown(0, 640f, 360f, 0)
        input.pointerMove(0, 645f, 360f, 10)
        assertTrue("a small shake is not a movement", sink.take().isEmpty())
        input.pointerMove(0, 660f, 360f, 20)
        assertEquals("what was held back is sent along", listOf("cursor 660.0 360.0"), sink.take())
        input.pointerMove(0, 670f, 365f, 30)
        assertEquals(listOf("cursor 670.0 365.0"), sink.take())
        input.pointerUp(0, 40)
        assertTrue("a drag is neither a tap nor a hold", sink.take().isEmpty())
        input.tick(5000)
        assertTrue(sink.take().isEmpty())
    }

    @Test fun aFingerThatMovedNeverTurnsIntoAHold() {
        setup(); play()
        input.pointerDown(0, 640f, 360f, 0)
        input.pointerMove(0, 700f, 360f, 100)
        sink.take()
        input.tick(1000)
        assertTrue(sink.take().isEmpty())
    }

    @Test fun lookingAroundWhileHoldingKeepsTheLeftButton() {
        setup(); play()
        input.pointerDown(0, 640f, 360f, 0)
        input.tick(400)
        assertEquals(listOf("mouse 0 down"), sink.take())
        input.pointerMove(0, 700f, 360f, 500)
        assertEquals(listOf("cursor 700.0 360.0"), sink.take())
        input.pointerUp(0, 600)
        assertEquals(listOf("mouse 0 up"), sink.take())
    }

    @Test fun theCameraFollowsTheGameWindowNotTheScreen() {
        setup(viewW = 1000, viewH = 500, winW = 500, winH = 250)
        play()
        assertEquals(0, sink.events.size)
        input.pointerDown(0, 500f, 250f, 0)
        input.pointerMove(0, 540f, 250f, 10)
        // 40 screen pixels are 20 window pixels; the pointer started in the middle of the window (250, 125)
        assertEquals(listOf("cursor 270.0 125.0"), sink.take())
    }

    @Test fun theSensitivityScalesTheCamera() {
        setup()
        input.sensitivity = 2f
        play()
        input.pointerDown(0, 640f, 360f, 0)
        input.pointerMove(0, 660f, 360f, 10)
        assertEquals(listOf("cursor 680.0 360.0"), sink.take())
    }

    @Test fun aSecondFingerOnTheFreeAreaDoesNothingWhilePlaying() {
        setup(); play()
        input.pointerDown(0, 640f, 360f, 0)
        input.pointerDown(1, 700f, 300f, 10)
        input.pointerMove(1, 760f, 300f, 20)
        input.pointerUp(1, 30)
        assertTrue(sink.take().isEmpty())
        input.pointerMove(0, 670f, 360f, 40)
        assertEquals(listOf("cursor 670.0 360.0"), sink.take())
    }

    // ---- playing: the buttons -----------------------------------------------------------------------------------------

    @Test fun theMovePadHoldsTheKeyOfTheDirectionAndLetsGo() {
        setup(); play()
        val pad = control("walk")
        input.pointerDown(0, pad.cx, pad.cy - 100f, 0)
        assertEquals(listOf("key $w down"), sink.take())
        input.pointerMove(0, pad.cx + 100f, pad.cy - 100f, 10)
        assertEquals(listOf("key $d down"), sink.take())
        input.pointerMove(0, pad.cx + 100f, pad.cy, 20)
        assertEquals(listOf("key $w up"), sink.take())
        input.pointerMove(0, pad.cx, pad.cy, 30)
        assertEquals("the middle of the pad is a pause", listOf("key $d up"), sink.take())
        input.pointerMove(0, pad.cx - 100f, pad.cy + 100f, 40)
        assertEquals(setOf("key $s down", "key $a down"), sink.take().toSet())
        input.pointerUp(0, 50)
        assertEquals(setOf("key $s up", "key $a up"), sink.take().toSet())
    }

    @Test fun theMovePadReadsAllEightDirections() {
        setup(); play()
        val pad = control("walk")
        val expected = mapOf(
            0.0 to setOf(d), 45.0 to setOf(w, d), 90.0 to setOf(w), 135.0 to setOf(w, a),
            180.0 to setOf(a), 225.0 to setOf(s, a), 270.0 to setOf(s), 315.0 to setOf(s, d)
        )
        for ((degrees, keys) in expected) {
            val radians = Math.toRadians(degrees)
            val x = pad.cx + (100.0 * Math.cos(radians)).toFloat()
            val y = pad.cy - (100.0 * Math.sin(radians)).toFloat()
            input.pointerDown(0, x, y, 0)
            val pressed = sink.take().filter { it.endsWith("down") }.map { it.split(" ")[1].toInt() }.toSet()
            assertEquals("$degrees degrees", keys, pressed)
            input.pointerUp(0, 10)
            sink.take()
        }
    }

    @Test fun theFingerMayLeaveThePadWithoutLosingIt() {
        setup(); play()
        val pad = control("walk")
        input.pointerDown(0, pad.cx, pad.cy - 100f, 0)
        sink.take()
        input.pointerMove(0, pad.cx, pad.cy - 600f, 10)
        assertTrue("still going forward", sink.take().isEmpty())
        input.pointerUp(0, 20)
        assertEquals(listOf("key $w up"), sink.take())
    }

    @Test fun jumpHitAndUseAreHeldWhileTouched() {
        setup(); play()
        val jump = control("jump")
        input.pointerDown(0, jump.cx, jump.cy, 0)
        assertEquals(listOf("key ${GlfwKeys.SPACE} down"), sink.take())
        input.pointerUp(0, 10)
        assertEquals(listOf("key ${GlfwKeys.SPACE} up"), sink.take())

        val hit = control("hit")
        input.pointerDown(0, hit.cx, hit.cy, 20)
        input.tick(5000)
        assertEquals("a button needs no timer", listOf("mouse 0 down"), sink.take())
        input.pointerUp(0, 5100)
        assertEquals(listOf("mouse 0 up"), sink.take())

        val use = control("use")
        input.pointerDown(0, use.cx, use.cy, 6000)
        input.pointerUp(0, 6050)
        assertEquals(listOf("mouse 1 down", "mouse 1 up"), sink.take())
    }

    @Test fun sneakAndRunAreSwitchesThatStayOnAfterTheTap() {
        setup(); play()
        val sneak = control("sneak")
        assertFalse(input.isActive(sneak))
        input.pointerDown(0, sneak.cx, sneak.cy, 0)
        input.pointerUp(0, 10)
        assertEquals(listOf("key ${GlfwKeys.LEFT_SHIFT} down"), sink.take())
        assertTrue(input.isActive(sneak))
        input.pointerDown(0, sneak.cx, sneak.cy, 20)
        input.pointerUp(0, 30)
        assertEquals(listOf("key ${GlfwKeys.LEFT_SHIFT} up"), sink.take())
        assertFalse(input.isActive(sneak))
    }

    @Test fun aButtonShowsAsActiveWhileAFingerIsOnIt() {
        setup(); play()
        val jump = control("jump")
        input.pointerDown(0, jump.cx, jump.cy, 0)
        assertTrue(input.isActive(jump))
        input.pointerUp(0, 10)
        assertFalse(input.isActive(jump))
    }

    @Test fun theHotbarNumbersSendTheirKeys() {
        setup(); play()
        val slot = control("slot3")
        input.pointerDown(0, slot.cx, slot.cy, 0)
        input.pointerUp(0, 10)
        assertEquals(listOf("key ${'3'.code} down", "key ${'3'.code} up"), sink.take())
    }

    @Test fun theKeyboardButtonOpensTheKeyboardAndSendsNothing() {
        setup(); play()
        val keyboard = control("keyboard")
        input.pointerDown(0, keyboard.cx, keyboard.cy, 0)
        input.pointerUp(0, 10)
        assertEquals(1, keyboardRequests)
        assertTrue(sink.take().isEmpty())
    }

    @Test fun oneThumbOnThePadAndOneOnTheCameraWorkTogether() {
        setup(); play()
        val pad = control("walk")
        input.pointerDown(0, pad.cx, pad.cy - 100f, 0)
        input.pointerDown(1, 700f, 360f, 5)
        input.pointerMove(1, 740f, 360f, 10)
        input.pointerMove(0, pad.cx + 100f, pad.cy - 100f, 15)
        input.pointerUp(1, 20)
        input.pointerUp(0, 30)
        assertEquals(
            listOf("key $w down", "cursor 680.0 360.0", "key $d down", "key $w up", "key $d up"),
            sink.take()
        )
    }

    @Test fun aTouchJustOutsideAButtonStillHitsItButAFarOneDoesNot() {
        setup(); play()
        val jump = control("jump")
        input.pointerDown(0, jump.cx + jump.radius * 1.1f, jump.cy, 0)
        assertEquals(listOf("key ${GlfwKeys.SPACE} down"), sink.take())
        input.pointerUp(0, 10)
        sink.take()
        input.pointerDown(0, jump.cx + jump.radius * 1.4f, jump.cy, 20)
        input.pointerUp(0, 30)
        assertEquals("the free area: a tap is a right click", "mouse 1 down", sink.take().first())
    }

    @Test fun theNearestButtonWinsWhereTheToleranceOfTwoOverlap() {
        setup(); play()
        val jump = control("jump")
        val hit = control("hit")
        val gap = hypot(jump.cx - hit.cx, jump.cy - hit.cy)
        var tried = 0
        var t = 0f
        while (t <= gap) {
            // a point on the line from the middle of "hit" to the middle of "jump"
            val x = hit.cx + (jump.cx - hit.cx) * (t / gap)
            val y = hit.cy + (jump.cy - hit.cy) * (t / gap)
            val nearHit = hit.distanceInRadii(x, y)
            val nearJump = jump.distanceInRadii(x, y)
            if (nearHit <= TouchInput.TOUCH_SLACK && nearJump <= TouchInput.TOUCH_SLACK && nearHit != nearJump) {
                tried++
                input.pointerDown(0, x, y, 0)
                val first = sink.take().first()
                input.pointerUp(0, 1)
                sink.take()
                assertEquals("at $t", if (nearHit < nearJump) "mouse 0 down" else "key ${GlfwKeys.SPACE} down", first)
            }
            t += 0.25f
        }
        assertTrue("the two tolerances overlap somewhere, so there is something to decide", tried > 0)
    }

    // ---- menus --------------------------------------------------------------------------------------------------------

    @Test fun inAMenuAFingerIsTheMouseWithTheLeftButtonDown() {
        setup()
        input.pointerDown(0, 300f, 200f, 0)
        assertEquals(listOf("cursor 300.0 200.0", "mouse 0 down"), sink.take())
        input.pointerMove(0, 320f, 210f, 10)
        assertEquals(listOf("cursor 320.0 210.0"), sink.take())
        input.pointerUp(0, 20)
        assertEquals(listOf("mouse 0 up"), sink.take())
    }

    @Test fun inAMenuThePositionFollowsTheGameWindowSize() {
        setup(viewW = 1000, viewH = 500, winW = 500, winH = 250)
        input.pointerDown(0, 300f, 200f, 0)
        assertEquals(listOf("cursor 150.0 100.0", "mouse 0 down"), sink.take())
    }

    @Test fun holdingStillInAMenuTurnsIntoARightClick() {
        setup()
        input.pointerDown(0, 300f, 200f, 0)
        sink.take()
        input.tick(TouchInput.MENU_HOLD_MS - 1)
        assertTrue(sink.take().isEmpty())
        input.tick(TouchInput.MENU_HOLD_MS)
        assertEquals(listOf("mouse 0 up", "mouse 1 down"), sink.take())
        input.tick(TouchInput.MENU_HOLD_MS + TouchInput.CLICK_LENGTH_MS)
        assertEquals(listOf("mouse 1 up"), sink.take())
        input.pointerMove(0, 330f, 200f, 800)
        assertTrue("after the right click the finger no longer moves the pointer", sink.take().isEmpty())
        input.pointerUp(0, 900)
        assertTrue(sink.take().isEmpty())
    }

    @Test fun draggingInAMenuNeverBecomesARightClick() {
        setup()
        input.pointerDown(0, 300f, 200f, 0)
        input.pointerMove(0, 360f, 200f, 100)
        sink.take()
        input.tick(2000)
        assertTrue(sink.take().isEmpty())
        input.pointerUp(0, 2100)
        assertEquals(listOf("mouse 0 up"), sink.take())
    }

    @Test fun twoFingersScrollInAMenuAndDoNotClick() {
        setup()
        input.pointerDown(0, 300f, 200f, 0)
        sink.take()
        input.pointerDown(1, 400f, 200f, 10)
        assertEquals("the first finger's press ends when the second arrives", listOf("mouse 0 up"), sink.take())
        input.pointerMove(0, 300f, 260f, 20)
        assertTrue("half a step so far", sink.take().isEmpty())
        input.pointerMove(1, 400f, 260f, 30)
        assertEquals(listOf("scroll 0.0 1.0"), sink.take())
        input.pointerMove(0, 300f, 130f, 40)
        input.pointerMove(1, 400f, 130f, 50)
        // 130 px up from 260 is 2.7 steps of 48 px, 12 px were left over from before: 118 px are two whole steps
        assertEquals(listOf("scroll 0.0 -1.0", "scroll 0.0 -1.0"), sink.take())
        input.pointerUp(0, 60)
        input.pointerUp(1, 70)
        assertTrue(sink.take().isEmpty())
    }

    @Test fun theFingerLeftAfterScrollingDoesNotClick() {
        setup()
        input.pointerDown(0, 300f, 200f, 0)
        input.pointerDown(1, 400f, 200f, 10)
        sink.take()
        input.pointerUp(1, 20)
        input.pointerMove(0, 320f, 220f, 30)
        input.pointerUp(0, 40)
        input.tick(5000)
        assertTrue(sink.take().isEmpty())
    }

    @Test fun aButtonWorksInAMenuToo() {
        setup()
        val menu = control("menu")
        input.pointerDown(0, menu.cx, menu.cy, 0)
        input.pointerUp(0, 10)
        assertEquals(listOf("key ${GlfwKeys.ESCAPE} down", "key ${GlfwKeys.ESCAPE} up"), sink.take())
    }

    // ---- changes of mode, interruptions -------------------------------------------------------------------------------

    @Test fun theGameTakingTheMouseEndsAHeldLeftButton() {
        setup(); play()
        input.pointerDown(0, 640f, 360f, 0)
        input.tick(400)
        sink.take()
        input.setGrabbing(false)
        assertEquals(listOf("mouse 0 up"), sink.take())
        input.pointerMove(0, 700f, 360f, 500)
        input.pointerUp(0, 600)
        assertTrue("the finger started in the old mode and does nothing now", sink.take().isEmpty())
    }

    @Test fun aMenuOpeningUnderAFingerEndsItsPress() {
        setup()
        input.pointerDown(0, 300f, 200f, 0)
        sink.take()
        input.setGrabbing(true)
        assertEquals(listOf("mouse 0 up", "cursor 640.0 360.0"), sink.take())
        input.pointerUp(0, 100)
        assertTrue(sink.take().isEmpty())
    }

    @Test fun cancelLetsGoOfEverythingThatIsHeld() {
        setup(); play()
        val pad = control("walk")
        val sneak = control("sneak")
        val jump = control("jump")
        input.pointerDown(0, pad.cx, pad.cy - 100f, 0)
        input.pointerDown(1, jump.cx, jump.cy, 0)
        input.pointerDown(2, sneak.cx, sneak.cy, 0)
        input.pointerUp(2, 5)
        input.pointerDown(3, 640f, 360f, 6)
        input.tick(500)
        sink.take()
        input.cancelAll()
        assertEquals(
            setOf("key $w up", "key ${GlfwKeys.SPACE} up", "mouse 0 up", "key ${GlfwKeys.LEFT_SHIFT} up"),
            sink.take().toSet()
        )
        assertFalse(input.isActive(sneak))
        input.pointerUp(0, 600)
        input.pointerUp(1, 600)
        input.pointerUp(3, 600)
        assertTrue("nothing is released twice", sink.take().isEmpty())
    }

    @Test fun cancelFinishesAClickThatWasStarted() {
        setup(); play()
        input.pointerDown(0, 640f, 360f, 0)
        input.pointerUp(0, 100)
        assertEquals(listOf("mouse 1 down"), sink.take())
        input.cancelAll()
        assertEquals(listOf("mouse 1 up"), sink.take())
        input.tick(10_000)
        assertTrue(sink.take().isEmpty())
    }

    @Test fun newSizesLetGoOfWhatIsHeldAndMoveTheButtons() {
        setup()
        val jump = control("jump")
        input.pointerDown(0, jump.cx, jump.cy, 0)
        sink.take()
        input.resize(1920, 1080, 1920, 1080)
        assertEquals(listOf("key ${GlfwKeys.SPACE} up"), sink.take())
        assertEquals(1920f - 2.0f * 120f, control("jump").cx, 0.01f)
    }

    @Test fun aFingerThatLiftsTwiceIsHarmless() {
        setup(); play()
        input.pointerUp(7, 0)
        input.pointerMove(7, 10f, 10f, 1)
        assertTrue(sink.take().isEmpty())
    }

    // ---- holding Menu stops the game ---------------------------------------------------------------------------------

    @Test fun holdingMenuAsksToQuitOnceAfterTheHoldTime() {
        setup()
        val menu = control("menu")
        input.pointerDown(1, menu.cx, menu.cy, 1000)
        input.tick(1000 + TouchInput.QUIT_HOLD_MS - 1)
        assertEquals("not yet", 0, quitRequests)
        input.tick(1000 + TouchInput.QUIT_HOLD_MS)
        assertEquals(1, quitRequests)
        input.tick(1000 + TouchInput.QUIT_HOLD_MS + 5000)
        assertEquals("only once per hold", 1, quitRequests)
        input.pointerUp(1, 9000)
        assertEquals(1, quitRequests)
    }

    @Test fun aTapOnMenuStillOnlyPressesEscape() {
        setup()
        val menu = control("menu")
        input.pointerDown(1, menu.cx, menu.cy, 1000)
        input.pointerUp(1, 1100)
        input.tick(5000)
        assertEquals(0, quitRequests)
        assertEquals(listOf("key ${GlfwKeys.ESCAPE} down", "key ${GlfwKeys.ESCAPE} up"), sink.take())
    }

    @Test fun holdingOtherButtonsNeverAsksToQuit() {
        setup()
        for (id in listOf("jump", "hit", "use", "inventory", "chat", "keyboard", "view", "drop", "slot1", "walk")) {
            val c = control(id)
            input.pointerDown(1, c.cx, c.cy, 1000)
            input.tick(20000)
            input.pointerUp(1, 20001)
        }
        assertEquals(0, quitRequests)
    }

    @Test fun holdingMenuAgainAsksAgain() {
        setup()
        val menu = control("menu")
        for (round in 0 until 2) {
            val start = 1000L + round * 10000
            input.pointerDown(1, menu.cx, menu.cy, start)
            input.tick(start + TouchInput.QUIT_HOLD_MS)
            input.pointerUp(1, start + TouchInput.QUIT_HOLD_MS + 10)
        }
        assertEquals(2, quitRequests)
    }

    @Test fun aHeldMenuThatIsLetGoBeforeTheTimeDoesNotAsk() {
        setup()
        val menu = control("menu")
        input.pointerDown(1, menu.cx, menu.cy, 1000)
        input.tick(2000)
        input.pointerUp(1, 2400)
        input.tick(30000)
        assertEquals(0, quitRequests)
    }
}
