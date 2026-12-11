package ru.ivansuper.jasmin.jabber.calls;

import android.content.SharedPreferences;
import android.preference.PreferenceManager;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import ru.ivansuper.jasmin.jabber.JProfile;
import ru.ivansuper.jasmin.resources;

/**
 * Where ICQ voice calls get their relay (TURN server) from, as an ICQ server has none: a Jabber account whose server
 * hands one out (XEP-0215), one of the program's own or one entered for this only, or a TURN server entered by hand.
 * Without any of them the online Jabber profiles are asked, as for Jabber calls; a call is tried also without a relay.
 */
public final class IcqRelay {
    private static final String TAG = "jasmin/call";
    /** The switch, a setting like the others (kept in the settings backup). */
    public static final String ENABLED = "ms_icq_calls";
    /** The rest may hold passwords: not named ms_..., so that the plain settings backup leaves it out. */
    public static final String MODE = "icqcall_mode", JID = "icqcall_jid", PASSWORD = "icqcall_pass",
            TURN = "icqcall_turn", TURN_USER = "icqcall_turn_user", TURN_PASSWORD = "icqcall_turn_pass";
    public static final int NONE = 0, PROFILE = 1, ACCOUNT = 2, OWN_TURN = 3;
    private static final long CACHE_MS = 10 * 60 * 1000L;

    /** Why no relay was found; the message is the key of a text. */
    public static final class Failure extends Exception {
        Failure(String key) {
            super(key);
        }
    }

    private static volatile List<String[]> cached;
    private static volatile long cachedAt;
    /** Counts the changes of the settings, so that a login under way does not bring back the old ones. */
    private static volatile int generation;

    private IcqRelay() {
    }

    private static SharedPreferences prefs() {
        return PreferenceManager.getDefaultSharedPreferences(resources.ctx);
    }

    /** Whether ICQ voice calls are there and switched on. */
    public static boolean enabled() {
        return CallsEdition.available() && resources.ctx != null && prefs().getBoolean(ENABLED, false);
    }

    public static int mode() {
        return prefs().getInt(MODE, NONE);
    }

    /** The settings have changed. */
    public static void changed() {
        generation++;
        cached = null;
    }

    /** STUN/TURN servers for a call: {url, username, password}. Blocking. */
    static List<String[]> servers() {
        List<String[]> own = new ArrayList<>();
        try {
            own = configured();
        } catch (Failure e) {
            Log.w(TAG, "ICQ calls: no relay: " + e.getMessage());
        }
        return Calls.withBorrowed(own, null);
    }

    /** Looks for the relay in advance. */
    static void prepare() {
        Thread t = new Thread(() -> servers(), "ICQ call relay");
        t.setDaemon(true);
        t.start();
    }

    /** The servers of the settings' relay; empty when none is set. One at a time: a second call waits for the first. */
    private static synchronized List<String[]> configured() throws Failure {
        List<String[]> c = cached;
        if (c != null && System.currentTimeMillis() - cachedAt < CACHE_MS) {
            return c;
        }
        int now = generation;
        SharedPreferences sp = prefs();
        List<String[]> out = new ArrayList<>();
        int mode = sp.getInt(MODE, NONE);
        if (mode == NONE) {
            return out;
        }
        if (mode == OWN_TURN) {
            for (String u : sp.getString(TURN, "").split("[,\\s]+")) {
                if (u.length() > 0) {
                    boolean scheme = u.startsWith("turn:") || u.startsWith("turns:");
                    out.add(new String[]{scheme ? u : "turn:" + u, sp.getString(TURN_USER, ""), sp.getString(TURN_PASSWORD, "")});
                }
            }
            return out;
        }
        String jid = sp.getString(JID, "");
        JProfile p = CallPeers.profile(jid);
        if (p == null && mode == PROFILE) {
            throw new Failure("s_icqcall_err_account"); // the account was deleted
        }
        Calls online = p != null && p.connected ? p.extras.calls() : null;
        if (online != null) {
            out = Calls.serversOf(online.link);
        } else if (mode == PROFILE) {
            out = RelayLogin.fetch(jid, p.PASS, p.isServerAutomatic() ? "" : p.server, p.port);
        } else {
            out = RelayLogin.fetch(jid, sp.getString(PASSWORD, ""), "", 5222);
        }
        if (!Calls.hasTurn(out)) {
            throw new Failure("s_icqcall_err_no_turn");
        }
        if (now == generation) {
            cachedAt = System.currentTimeMillis();
            cached = out;
        }
        return out;
    }

    /** The Check button: the relay's address when it works, else a Failure. Blocking. */
    public static String check() throws Failure {
        changed();
        List<String[]> ice = configured();
        if (!Calls.hasTurn(ice)) {
            ice = Calls.withBorrowed(new ArrayList<String[]>(), null);
            if (!Calls.hasTurn(ice)) {
                throw new Failure("s_icqcall_none");
            }
        }
        List<String[]> turn = new ArrayList<>();
        for (String[] s : ice) {
            if (!s[0].startsWith("stun:")) {
                turn.add(s);
            }
        }
        if (!works(turn)) {
            changed();
            throw new Failure("s_icqcall_err_dead");
        }
        return turn.get(0)[0].replaceFirst("^turns?:", "").replaceFirst("\\?.*$", "");
    }

    /** Whether the relay gives us an address. */
    private static boolean works(List<String[]> turn) {
        Calls.MediaFactory f = Calls.mediaFactory;
        if (f == null) {
            return false;
        }
        final CountDownLatch found = new CountDownLatch(1);
        Calls.Media m = f.create();
        try {
            m.setTrickle(false);
            m.start(turn, new Calls.Media.Events() {
                @Override
                public void onLocalSdp(String sdp) {
                }

                @Override
                public void onLocalCandidate(String mid, int index, String candidate) {
                    if (Calls.kind(candidate).startsWith("relay")) {
                        found.countDown();
                    }
                }

                @Override
                public void onConnected() {
                }

                @Override
                public void onDisconnected() {
                }

                @Override
                public void onFailed(String why) {
                }

                @Override
                public void onRoute(String route) {
                }

                @Override
                public void onGatheringDone() {
                }
            });
            m.createOffer();
            return found.await(12, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            return false;
        } finally {
            m.close();
        }
    }
}
