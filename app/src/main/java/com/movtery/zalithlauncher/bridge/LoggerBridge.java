package com.movtery.zalithlauncher.bridge;

import androidx.annotation.Keep;

import com.mf.minecraftlauncher.engine.NativeLibraries;

/** The engine's log file. Native methods are exported by libpojavexec.so under this class name. */
@Keep
public final class LoggerBridge {
    private LoggerBridge() {
    }

    /** Starts a new log file; whatever was in it is gone. */
    @Keep public static native void start(String filePath);

    /** Writes one line into the log. */
    @Keep public static native void append(String log);

    /** Gets every line that is written to the log. */
    @Keep public static native void setListener(EventLogListener listener);

    @Keep
    public interface EventLogListener {
        @Keep
        void onEventLogged(String text);
    }

    public static void appendTitle(String title) {
        append("==================== " + title + " ====================");
    }

    public static void appendInfo(String info) {
        append("> " + info);
    }

    static {
        NativeLibraries.loadEngine();
    }
}
