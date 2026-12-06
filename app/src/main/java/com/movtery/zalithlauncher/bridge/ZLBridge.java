package com.movtery.zalithlauncher.bridge;

import android.content.Context;

import androidx.annotation.Keep;

import com.mf.minecraftlauncher.engine.NativeLibraries;

/**
 * The native methods of the game engine. The engine's C code (libpojavexec.so, libexithook.so) exports them under the
 * name of this class, so neither the package nor the method names can be changed. Nothing but declarations lives here.
 */
@Keep
public final class ZLBridge {
    private ZLBridge() {
    }

    // Start-up of the game
    @Keep public static native void initializeGameExitHook();
    @Keep public static native void setupExitMethod(Context context);
    @Keep public static native void setLdLibraryPath(String ldLibraryPath);
    @Keep public static native boolean dlopen(String libPath);
    @Keep public static native int chdir(String path);

    // Window
    @Keep public static native void setupBridgeWindow(Object surface);
    @Keep public static native void releaseBridgeWindow();
    @Keep public static native void moveWindow(int xOffset, int yOffset);
    @Keep public static native int[] renderAWTScreenFrame();

    // Input of the AWT layer (used by games that open Java windows, for example some launchers inside mods)
    @Keep public static native void sendInputData(int type, int i1, int i2, int i3, int i4);
    @Keep public static native void clipboardReceived(String data, String mimeTypeSub);

    /** The address of the app's own Java VM; the game's native code uses it to call back into the app. */
    @Keep public static native long getJavaVMPointer();

    /** Makes a global reference to [object] and returns its address as hexadecimal text. */
    @Keep public static native String jObjectToString(Object object);

    static {
        NativeLibraries.loadExitHook();
        NativeLibraries.loadEngine();
        NativeLibraries.loadAwt();
    }
}
