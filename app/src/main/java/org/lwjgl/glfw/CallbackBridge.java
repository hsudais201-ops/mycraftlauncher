package org.lwjgl.glfw;

import androidx.annotation.Keep;

import com.mf.minecraftlauncher.engine.NativeLibraries;

/**
 * The app's end of the input and window bridge between Android and the game (the game's LWJGL has a counterpart of the
 * same name that runs inside the game's Java VM). The engine's native code registers the {@code native} methods below by
 * their exact names and signatures when libpojavexec.so is loaded, and calls the static methods in the second half.
 *
 * Coordinates are in pixels of the game window (not of the screen view). Keys use GLFW key codes.
 */
@Keep
public final class CallbackBridge {
    public static final int CLIPBOARD_COPY = 2000;
    public static final int CLIPBOARD_PASTE = 2001;
    public static final int CLIPBOARD_OPEN = 2002;

    public static final int MOUSE_LEFT = 0;
    public static final int MOUSE_RIGHT = 1;
    public static final int MOUSE_MIDDLE = 2;

    public static final int MOD_SHIFT = 0x0001;
    public static final int MOD_CONTROL = 0x0002;
    public static final int MOD_ALT = 0x0004;

    /** Window attributes for {@link #setWindowAttrib}: GLFW_FOCUSED and GLFW_HOVERED. */
    public static final int ATTRIB_FOCUSED = 0x20001;
    public static final int ATTRIB_HOVERED = 0x2000B;

    /** What the game screen has to do when the game asks something of Android. */
    public interface Listener {
        /** The game took or gave back the mouse (true while playing, false in menus). */
        void onGrabStateChanged(boolean grabbing);

        /** The first picture has been drawn. */
        void onGraphicOutput();

        /** Copies [text] ([type] CLIPBOARD_COPY), returns the clipboard text ([type] CLIPBOARD_PASTE) or opens [text] as a link. */
        String onClipboard(int type, String text);
    }

    private static volatile Listener listener;
    private static volatile boolean grabbing;
    private static volatile int modifiers;
    private static volatile float mouseX;
    private static volatile float mouseY;

    private CallbackBridge() {
    }

    public static void setListener(Listener newListener) {
        listener = newListener;
    }

    public static boolean isGrabbing() {
        return grabbing;
    }

    public static float getMouseX() {
        return mouseX;
    }

    public static float getMouseY() {
        return mouseY;
    }

    // ---- input, called from the game screen ----

    public static void sendCursorPos(float x, float y) {
        mouseX = x;
        mouseY = y;
        nativeSendCursorPos(x, y);
    }

    public static void sendMouseButton(int button, boolean down) {
        nativeSendMouseButton(button, down ? 1 : 0, modifiers);
    }

    public static void sendScroll(double dx, double dy) {
        nativeSendScroll(dx, dy);
    }

    /** A key by its GLFW code; [scancode] may be 0. */
    public static void sendKey(int glfwKey, int scancode, boolean down) {
        nativeSendKey(glfwKey, scancode, down ? 1 : 0, modifiers);
    }

    /** A typed character (also from the on-screen keyboard); the game shows it in text boxes and chat. */
    public static void sendChar(char c) {
        nativeSendCharMods(c, modifiers);
        nativeSendChar(c);
    }

    public static void setModifier(int bit, boolean on) {
        modifiers = on ? (modifiers | bit) : (modifiers & ~bit);
    }

    /**
     * Has to be called before the game starts: true for games that read input through an event queue (every version
     * whose version file has the new-style "arguments" list), false for the older ones.
     */
    public static void setUseInputStackQueue(boolean useQueue) {
        nativeSetUseInputStackQueue(useQueue);
    }

    public static void setWindowAttrib(int attrib, boolean on) {
        nativeSetWindowAttrib(attrib, on ? 1 : 0);
    }

    public static void sendScreenSize(int width, int height) {
        nativeSendScreenSize(width, height);
    }

    public static void resetInputState() {
        nativeResetInputState();
        modifiers = 0;
    }

    // ---- called by the engine's native code (names and signatures are looked up there) ----

    @Keep
    private static String accessAndroidClipboard(int type, String text) {
        Listener l = listener;
        return l == null ? null : l.onClipboard(type, text);
    }

    @Keep
    private static void onGrabStateChanged(boolean grab) {
        grabbing = grab;
        Listener l = listener;
        if (l != null) l.onGrabStateChanged(grab);
    }

    @Keep
    private static void onCursorShapeChanged(int shape) {
        // phones have no mouse pointer to reshape
    }

    @Keep
    private static void onGraphicOutput() {
        Listener l = listener;
        if (l != null) l.onGraphicOutput();
    }

    @Keep
    private static void onDirectInputEnable() {
        // direct game pad input is not offered
    }

    /** SDL games ask the app to prepare SDL here; this launcher does not support that, so the answer is no. */
    @Keep
    private static boolean notifyLauncher(int type, int[] action) {
        return false;
    }

    // ---- registered by the engine's native code (JNI_OnLoad of libpojavexec.so) ----

    @Keep private static native void nativeSetUseInputStackQueue(boolean useInputStackQueue);
    @Keep private static native boolean nativeSendChar(char codepoint);
    @Keep private static native boolean nativeSendCharMods(char codepoint, int mods);
    @Keep private static native void nativeSendKey(int key, int scancode, int action, int mods);
    @Keep private static native void nativeSendCursorPos(float x, float y);
    @Keep private static native void nativeSendMouseButton(int button, int action, int mods);
    @Keep private static native void nativeResetInputState();
    @Keep private static native void nativeSendScroll(double xoffset, double yoffset);
    @Keep private static native void nativeSendScreenSize(int width, int height);

    // ---- looked up by name in libpojavexec.so ----

    @Keep public static native void nativeSetWindowAttrib(int attrib, int value);
    @Keep public static native void nativeSetGrabbing(boolean grab);
    @Keep public static native int getCurrentFps();

    static {
        NativeLibraries.loadEngine();
    }
}
