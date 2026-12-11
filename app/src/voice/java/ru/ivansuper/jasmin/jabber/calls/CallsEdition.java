package ru.ivansuper.jasmin.jabber.calls;

import android.content.Context;

/** The app comes in two editions: "voice" with voice calls (WebRTC, native code) and "lite" without; this is the voice one. */
public final class CallsEdition {
    private CallsEdition() {
    }

    public static void install(Context c) {
        if (available()) {
            CallCenter.install(c);
        }
    }

    /** Whether this build and phone can call. */
    public static boolean available() {
        return android.os.Build.VERSION.SDK_INT >= 23;
    }

    public static void start(Context c, String account, String peer) {
        CallActivity.start(c, account, peer);
    }
}
