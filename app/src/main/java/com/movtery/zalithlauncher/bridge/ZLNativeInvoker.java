package com.movtery.zalithlauncher.bridge;

import androidx.annotation.Keep;

/**
 * What the engine's native code calls when the game wants something from Android: it ended, wants to open a link or
 * touches the clipboard. The names are looked up by the native code, see stdio_is.c and awt_bridge.c of the engine.
 */
@Keep
public final class ZLNativeInvoker {
    private ZLNativeInvoker() {
    }

    /** The app side of those calls; set by the game screen before the game starts. */
    public interface Handler {
        void onGameExit(int exitCode, boolean isSignal);

        void openLink(String link);

        /** Reads the clipboard and answers through {@link ZLBridge#clipboardReceived}. */
        void querySystemClipboard();

        void putClipboardData(String data, String mimeType);
    }

    private static volatile Handler handler;

    public static void setHandler(Handler newHandler) {
        handler = newHandler;
    }

    @Keep
    public static void jvmExit(int exitCode, boolean isSignal) {
        Handler h = handler;
        if (h != null) h.onGameExit(exitCode, isSignal);
    }

    @Keep
    public static void openLink(String link) {
        Handler h = handler;
        if (h != null) h.openLink(link);
    }

    @Keep
    public static void querySystemClipboard() {
        Handler h = handler;
        if (h != null) h.querySystemClipboard();
    }

    @Keep
    public static void putClipboardData(String data, String mimeType) {
        Handler h = handler;
        if (h != null) h.putClipboardData(data, mimeType);
    }
}
