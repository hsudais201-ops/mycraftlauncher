package com.oracle.dalvik;

import androidx.annotation.Keep;

/** Starts the game's Java VM inside the app process. Exported by libpojavexec.so under this name. */
@Keep
public final class VMLauncher {
    private VMLauncher() {
    }

    /** Runs the Java launcher with [args] (the first is the `java` program) and returns its exit code when the VM ends. */
    @Keep public static native int launchJVM(String[] args);
}
