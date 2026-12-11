package ru.ivansuper.jasmin.jabber.calls;

import android.content.SharedPreferences;
import android.preference.PreferenceManager;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ru.ivansuper.jasmin.icq.ICQProfile;
import ru.ivansuper.jasmin.icq.OscarUpload;
import ru.ivansuper.jasmin.jabber.JProfile;
import ru.ivansuper.jasmin.resources;

/**
 * Where ICQ voice calls get their relay (TURN server) from, as an ICQ server has none: a Jabber account whose server
 * hands one out (XEP-0215), one of the program's own or one entered for this only, or a TURN server entered by hand.
 * An ICQ account may have a relay of its own instead (Own). Without any of them the online Jabber profiles are asked, as for Jabber calls; a call is tried also without a relay.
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
        /** Goes into the text. */
        public final String arg;

        Failure(String key) {
            this(key, "");
        }

        Failure(String key, String arg) {
            super(key);
            this.arg = arg;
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

    // ------------------------------------------------------------------ an account's own relay

    /** Where one ICQ account's calls get their relay from; kept like the rest, out of the plain settings backup. */
    public static final class Own {
        public static final int GENERAL = 0, TURN = 1, JIMM = 2;
        public int mode = GENERAL;
        public String turn = "", user = "", password = "";

        private String signature() {
            return mode + "\n" + turn + "\n" + user + "\n" + password;
        }
    }

    private static final String OWN = "icqcall_own_";
    private static final String JIMM_SITE = "jimm.online";
    /** How long a call waits for the account's relay to prove itself, and how long one that failed is left alone. */
    private static final int OWN_TEST_SECONDS = 5;
    private static final long OWN_RETRY_MS = 60 * 1000L;

    private static final class Known {
        String signature;
        long until;
        List<String[]> ice; // null = it does not work
    }

    private static final Map<String, Known> known = new HashMap<>();
    private static final Object ownLock = new Object();

    /** Whether the accounts of this OSCAR server are Jimm.Online's, so that their password may go to its site. */
    public static boolean isJimm(String server) {
        String h = server == null ? "" : server.trim().toLowerCase(Locale.ROOT);
        return h.equals(JIMM_SITE) || h.endsWith("." + JIMM_SITE);
    }

    public static Own own(String uin) {
        SharedPreferences sp = prefs();
        Own o = new Own();
        o.mode = sp.getInt(OWN + "mode:" + uin, Own.GENERAL);
        o.turn = sp.getString(OWN + "turn:" + uin, "");
        o.user = sp.getString(OWN + "user:" + uin, "");
        o.password = sp.getString(OWN + "pass:" + uin, "");
        return o;
    }

    public static void saveOwn(String uin, Own o) {
        SharedPreferences.Editor e = prefs().edit();
        e.putInt(OWN + "mode:" + uin, o.mode);
        e.putString(OWN + "turn:" + uin, o.turn);
        e.putString(OWN + "user:" + uin, o.user);
        e.putString(OWN + "pass:" + uin, o.password);
        e.commit();
        synchronized (known) {
            known.remove(uin);
        }
    }

    /** The account was deleted. */
    public static void forgetOwn(String uin) {
        SharedPreferences.Editor e = prefs().edit();
        for (String k : new String[]{"mode:", "turn:", "user:", "pass:"}) {
            e.remove(OWN + k + uin);
        }
        e.commit();
        synchronized (known) {
            known.remove(uin);
        }
    }

    private static List<String[]> typed(String addresses, String user, String password) {
        List<String[]> out = new ArrayList<>();
        for (String u : addresses.split("[,\\s]+")) {
            if (u.length() > 0) {
                boolean scheme = u.startsWith("turn:") || u.startsWith("turns:");
                out.add(new String[]{scheme ? u : "turn:" + u, user, password});
            }
        }
        return out;
    }

    /** The servers of an account's own relay. Blocking. */
    private static List<String[]> fetch(Own o, String uin, String password, boolean fresh) throws Failure {
        if (o.mode == Own.TURN) {
            return typed(o.turn, o.user, o.password);
        }
        String body;
        try {
            body = OscarUpload.callRelay(JIMM_SITE, uin, password, fresh);
        } catch (OscarUpload.NoAccountException | OscarUpload.LoginException e) {
            throw new Failure("s_icqcall_err_jimm_login");
        } catch (OscarUpload.RefusedException e) {
            throw new Failure("s_icqcall_err_jimm", String.valueOf(e.code));
        } catch (IOException e) {
            Log.w(TAG, "Jimm.Online's relay: " + e.getMessage());
            throw new Failure("s_icqcall_err_jimm_connect");
        }
        List<String[]> out = new ArrayList<>();
        try {
            collect(new JSONTokener(body).nextValue(), "", "", out);
        } catch (JSONException ignored) {
        }
        if (!Calls.hasTurn(out)) {
            // the names only: the values are passwords
            Log.w(TAG, "Jimm.Online's relay: not understood: " + names(body));
            throw new Failure("s_icqcall_err_jimm", "JSON");
        }
        return out;
    }

    /** The names of the fields in a JSON answer. */
    private static String names(String json) {
        StringBuilder o = new StringBuilder();
        Matcher m = Pattern.compile("\"(\\w{1,40})\"\\s*:").matcher(json);
        while (m.find()) {
            o.append(m.group(1)).append(' ');
        }
        return o.toString();
    }

    /** Finds the servers in an answer, however it wraps them: objects with "urls" and their login. */
    private static void collect(Object o, String user, String password, List<String[]> out) {
        if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int i = 0; i < a.length(); i++) {
                Object v = a.opt(i);
                if (v instanceof String) {
                    url((String) v, user, password, out);
                } else {
                    collect(v, user, password, out);
                }
            }
        } else if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            user = first(j, user, "username", "user", "login");
            password = first(j, password, "credential", "password", "pass");
            for (Iterator<String> it = j.keys(); it.hasNext(); ) {
                Object v = j.opt(it.next());
                if (v instanceof String) {
                    url((String) v, user, password, out);
                } else {
                    collect(v, user, password, out);
                }
            }
        }
    }

    private static void url(String u, String user, String password, List<String[]> out) {
        if (u.matches("(stun|turns?):\\S+")) {
            out.add(new String[]{u, user, password});
        }
    }

    private static String first(JSONObject j, String otherwise, String... names) {
        for (String n : names) {
            Object v = j.opt(n);
            if (v instanceof String || v instanceof Number) {
                return v.toString();
            }
        }
        return otherwise;
    }

    /** When a login that tells its own end ("1790000000:name") stops working; else far away. */
    private static long expiry(List<String[]> ice) {
        long end = Long.MAX_VALUE;
        for (String[] s : ice) {
            if (s[1] != null && s[1].matches("\\d{10}(:.*)?")) {
                end = Math.min(end, Long.parseLong(s[1].substring(0, 10)) * 1000);
            }
        }
        return end;
    }

    /** The working servers of an account's own relay; null = it has none, or it does not work now. Blocking. */
    private static List<String[]> ownServers(String account) {
        ICQProfile p = CallPeers.icqProfile(account);
        if (p == null) {
            return null;
        }
        Own o = own(p.ID);
        if (o.mode == Own.GENERAL || (o.mode == Own.JIMM && !isJimm(p.network.getServer()))) {
            return null;
        }
        synchronized (ownLock) { // answering waits for the look-up begun when it started to ring
            String sig = o.signature();
            synchronized (known) {
                Known k = known.get(p.ID);
                if (k != null && k.signature.equals(sig) && System.currentTimeMillis() < k.until) {
                    return k.ice;
                }
            }
            Known k = new Known();
            k.signature = sig;
            try {
                List<String[]> ice = fetch(o, p.ID, p.password, false);
                if (works(turnOnly(ice), OWN_TEST_SECONDS)) {
                    k.ice = ice;
                } else {
                    Log.w(TAG, "ICQ calls: the account's own relay does not answer");
                }
            } catch (Failure e) {
                Log.w(TAG, "ICQ calls: the account's own relay: " + e.getMessage() + " " + e.arg);
            }
            long now = System.currentTimeMillis();
            k.until = k.ice == null ? now + OWN_RETRY_MS : Math.min(now + CACHE_MS, expiry(k.ice) - 5 * 60 * 1000L);
            synchronized (known) {
                known.put(p.ID, k); // its signature tells whether it is still what is set
            }
            return k.ice;
        }
    }

    /** The Check button of an account: what is typed in its dialog now. Blocking. */
    public static String check(Own o, String uin, String password) throws Failure {
        return o.mode == Own.GENERAL ? check() : proved(fetch(o, uin, password, true));
    }

    // ------------------------------------------------------------------ for a call

    /** STUN/TURN servers for a call of this account: {url, username, password}. Blocking. */
    static List<String[]> servers(String account) {
        List<String[]> mine = ownServers(account);
        if (mine != null) {
            Log.i(TAG, "ICQ calls: the account's own relay");
            return Calls.withBorrowed(mine, null); // it has one, so none is borrowed
        }
        List<String[]> own = new ArrayList<>();
        try {
            own = configured();
        } catch (Failure e) {
            Log.w(TAG, "ICQ calls: no relay: " + e.getMessage());
        }
        return Calls.withBorrowed(own, null);
    }

    /** Looks for the relay in advance. */
    static void prepare(String account) {
        Thread t = new Thread(() -> servers(account), "ICQ call relay");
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
            return typed(sp.getString(TURN, ""), sp.getString(TURN_USER, ""), sp.getString(TURN_PASSWORD, ""));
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
        return proved(ice);
    }

    private static List<String[]> turnOnly(List<String[]> ice) {
        List<String[]> turn = new ArrayList<>();
        for (String[] s : ice) {
            if (!s[0].startsWith("stun:")) {
                turn.add(s);
            }
        }
        return turn;
    }

    /** The relay's address, when it works. */
    private static String proved(List<String[]> ice) throws Failure {
        List<String[]> turn = turnOnly(ice);
        if (turn.isEmpty() || !works(turn, 12)) {
            changed();
            throw new Failure("s_icqcall_err_dead");
        }
        return turn.get(0)[0].replaceFirst("^turns?:", "").replaceFirst("\\?.*$", "");
    }

    /** Whether the relay gives us an address. */
    private static boolean works(List<String[]> turn, int seconds) {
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
            return found.await(seconds, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            return false;
        } finally {
            m.close();
        }
    }
}
