package com.mf.minecraftlauncher.engine;

/**
 * Loads the game engine's native libraries (built from the engine's C sources, see scripts/sync-engine.sh).
 * The order matters: "exithook" depends on "pojavexec" and must come first in the order the engine was built for.
 */
public final class NativeLibraries {
    private static boolean exitHookLoaded;
    private static boolean engineLoaded;
    private static boolean awtLoaded;

    private NativeLibraries() {
    }

    public static synchronized void loadExitHook() {
        if (exitHookLoaded) return;
        System.loadLibrary("exithook");
        exitHookLoaded = true;
    }

    public static synchronized void loadEngine() {
        if (engineLoaded) return;
        System.loadLibrary("pojavexec");
        engineLoaded = true;
    }

    public static synchronized void loadAwt() {
        if (awtLoaded) return;
        System.loadLibrary("pojavexec_awt");
        awtLoaded = true;
    }
}
