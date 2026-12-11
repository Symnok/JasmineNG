package ru.ivansuper.jasmin.jabber.calls;

import android.content.Context;

/** The app comes in two editions: "voice" with voice calls (WebRTC, native code) and "lite" without; this is the lite one. */
public final class CallsEdition {
    private CallsEdition() {
    }

    public static void install(Context c) {
    }

    /** Whether this build and phone can call. */
    public static boolean available() {
        return false;
    }

    public static void start(Context c, String account, String peer) {
    }
}
