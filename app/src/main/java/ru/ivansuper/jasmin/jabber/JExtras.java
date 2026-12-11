package ru.ivansuper.jasmin.jabber;

import android.annotation.TargetApi;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import ru.ivansuper.jasmin.jabber.XML_ENGINE.Node;
import ru.ivansuper.jasmin.jabber.calls.Calls;
import ru.ivansuper.jasmin.jabber.calls.CallsEdition;
import ru.ivansuper.jasmin.jabber.calls.Jingle;
import ru.ivansuper.jasmin.jabber.omemo.Omemo;
import ru.ivansuper.jasmin.jabber.omemo.XmlStream;
import ru.ivansuper.jasmin.locale.Locale;
import ru.ivansuper.jasmin.resources;

/**
 * What a Jabber profile has beyond plain XMPP, taken over from QipIM for Android: OMEMO encryption,
 * HTTP file upload (XEP-0363) and voice calls. OMEMO needs Android 5 (AES-GCM); below that it is off.
 */
@TargetApi(21)
public final class JExtras {
    private static final String TAG = "jasmin/extras";
    public static final boolean OMEMO = Build.VERSION.SDK_INT >= 21;
    private static final String NS_UPLOAD = "urn:xmpp:http:upload:0";
    private static final String DISCO = "http://jabber.org/protocol/disco#";

    private final JProfile p;
    private volatile Omemo omemo;
    private final Calls calls;
    /** OMEMO messages go out one after another, in the order they were written. */
    private final ExecutorService sender = Executors.newSingleThreadExecutor();

    private volatile String uploadJid = "";
    private volatile long uploadMax;

    JExtras(JProfile profile) {
        p = profile;
        calls = CallsEdition.available() ? new Calls(new CallLink()) : null;
    }

    private String bare() {
        return XmlStream.bareJid(p.getFullJID());
    }

    // ------------------------------------------------------------------ connection

    void onConnected() {
        if (OMEMO) {
            try {
                startOmemo();
            } catch (Throwable e) {
                Log.w(TAG, "OMEMO unavailable", e);
                p.svc.showToast(p.getFullJID() + ": OMEMO: " + e.getMessage(), 1);
            }
        }
        p.svc.handleChatHeaderChanged();
        Thread t = new Thread(this::findUpload, "upload service");
        t.setDaemon(true);
        t.start();
    }

    void onDisconnected() {
        uploadJid = "";
        p.svc.handleChatHeaderChanged();
        if (calls != null) {
            calls.onOffline();
        }
    }

    private File omemoFile() {
        File dir = new File(resources.dataPath + p.getFullJID());
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return new File(dir, "omemo.dat");
    }

    private synchronized Omemo openOmemo() throws Exception {
        if (omemo == null) {
            omemo = new Omemo(omemoFile(), new OmemoLink());
            omemo.store.changed = () -> p.svc.handleChatHeaderChanged();
        }
        return omemo;
    }

    private synchronized void startOmemo() throws Exception {
        Omemo o = openOmemo();
        o.newLogin();
        o.start();
    }

    /** Finds the server's HTTP upload service (worker thread). */
    private void findUpload() {
        String host = p.host;
        List<String> candidates = new ArrayList<>();
        candidates.add(host);
        XmlStream.Node r = iqWait("get", host, "<query xmlns='" + DISCO + "items'/>", 15000);
        XmlStream.Node q = r == null ? null : r.child("query");
        if (q != null) {
            for (XmlStream.Node i : q.kids) {
                if (i.local().equals("item") && i.attr("jid").length() > 0 && i.attr("node").length() == 0) {
                    candidates.add(i.attr("jid"));
                }
            }
        }
        for (String jid : candidates) {
            XmlStream.Node info = iqWait("get", jid, "<query xmlns='" + DISCO + "info'/>", 10000);
            XmlStream.Node iq = info == null ? null : info.child("query");
            if (iq == null) {
                continue;
            }
            boolean upload = false;
            long max = 0;
            for (XmlStream.Node k : iq.kids) {
                if (k.local().equals("feature") && k.attr("var").equals(NS_UPLOAD)) {
                    upload = true;
                } else if (k.local().equals("x")) {
                    for (XmlStream.Node f : k.kids) {
                        if (f.attr("var").equals("max-file-size")) {
                            try {
                                max = Long.parseLong(f.childText("value").trim());
                            } catch (NumberFormatException ignored) {
                            }
                        }
                    }
                }
            }
            // a server may list the feature on its own domain too; the component that says the limit comes later
            if (upload && (!jid.equals(host) || max > 0 || candidates.size() == 1)) {
                uploadMax = max;
                uploadJid = jid;
                Log.i(TAG, "upload service " + jid + ", at most " + max);
                return;
            }
        }
    }

    public boolean canUpload() {
        return p.connected && uploadJid.length() > 0;
    }

    public long uploadLimit() {
        return uploadMax;
    }

    /** Asks for an upload slot (worker thread): the slot node, or null with {@code why[0]} set. */
    public XmlStream.Node requestSlot(String name, long size, String type, String[] why) {
        XmlStream.Node r = iqWait("get", uploadJid, "<request xmlns='" + NS_UPLOAD + "' filename='" + XmlStream.escape(name)
                + "' size='" + size + "' content-type='" + XmlStream.escape(type) + "'/>", 30000);
        XmlStream.Node slot = r == null ? null : r.child("slot");
        if (slot == null) {
            XmlStream.Node e = r == null ? null : r.child("error");
            why[0] = e == null ? "timeout" : e.childText("text").length() > 0 ? e.childText("text")
                    : e.kids.isEmpty() ? "error" : e.kids.get(0).local();
        }
        return slot;
    }

    // ------------------------------------------------------------------ iq

    /** Sends an iq and waits for the answer (null on timeout). Never on the reading thread. */
    public XmlStream.Node iqWait(String type, String to, String body, long timeoutMs) {
        if (!p.connected) {
            return null;
        }
        final CountDownLatch latch = new CountDownLatch(1);
        final XmlStream.Node[] reply = new XmlStream.Node[1];
        // the id cannot be guessed, so the answer needs no check of its sender
        PacketHandler h = new PacketHandler("jn" + Jingle.randomId(16), false) {
            @Override
            public void execute() {
                reply[0] = XmlStream.from(this.slot);
                latch.countDown();
            }
        };
        p.putPacketHandler(h);
        send(iq(h.getID(), type, to, body));
        long end = System.currentTimeMillis() + timeoutMs;
        try {
            while (!latch.await(500, TimeUnit.MILLISECONDS)) {
                if (!p.connected || System.currentTimeMillis() > end) {
                    p.removePacketHandler(h);
                    return null;
                }
            }
        } catch (InterruptedException e) {
            return null;
        }
        return reply[0];
    }

    private static String iq(String id, String type, String to, String body) {
        return "<iq type='" + type + "'" + (to == null || to.length() == 0 ? "" : " to='" + XmlStream.escape(to) + "'")
                + " id='" + id + "'>" + body + "</iq>";
    }

    void send(String stanza) {
        p.stream.write(new XMLPacket(stanza, null), p);
    }

    /** An iq for us (true: nothing else to do with it). Reading thread. */
    boolean onIq(Node n) {
        String type = n.getParameter("type"), id = n.getParameter("id");
        if (id != null && ("result".equals(type) || "error".equals(type))
                && (id.startsWith("ji-") || id.startsWith("jt-") || id.startsWith("ja-"))) {
            return true; // the answer to something sent without waiting
        }
        if (calls != null && "set".equals(type) && n.findFirstLocalNodeByNameAndNamespace("jingle", Jingle.NS) != null) {
            calls.onJingle(XmlStream.from(n));
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ messages

    /** PEP events and call proposals (true: nothing else to do with it). Reading thread. */
    boolean onMessage(Node n) {
        Node event = n.findFirstLocalNodeByNameAndNamespace("event", Omemo.NS_PUBSUB_EVENT);
        if (event != null) {
            Omemo o = omemo;
            Node items = event.findFirstLocalNodeByName("items");
            if (o != null && items != null && Omemo.NODE_DEVICES.equals(items.getParameter("node"))) {
                XmlStream.Node it = XmlStream.from(items).child("item");
                String who = XmlStream.bareJid(n.getParameter("from"));
                o.onDeviceList(who.length() == 0 ? bare() : who, it == null ? null : it.child("list", Omemo.NS));
            }
            return true;
        }
        for (Node k : n.childs) {
            if (Jingle.NS_JMI.equals(k.getParameter("xmlns"))) {
                if (calls != null) {
                    calls.onMessage(XmlStream.from(n), false);
                }
                return true;
            }
        }
        return false;
    }

    /**
     * The text of an OMEMO message; null when the message is not one, "" when there is nothing to show (keys only,
     * or read before). Reading thread.
     */
    String decrypt(Node n) {
        Node enc = OMEMO ? n.findFirstLocalNodeByNameAndNamespace("encrypted", Omemo.NS) : null;
        if (enc == null) {
            return null;
        }
        Omemo o;
        try {
            o = openOmemo(); // messages kept for us may come before the login is complete
        } catch (Throwable e) {
            Log.w(TAG, "OMEMO unavailable", e);
            return null;
        }
        String t = o.decrypt(XmlStream.from(enc), XmlStream.bareJid(n.getParameter("from")));
        if (t == null || t.equals(Omemo.SKIP)) {
            return "";
        }
        return t.startsWith(Omemo.LOCK) ? t.substring(Omemo.LOCK.length()) : t;
    }

    // ------------------------------------------------------------------ OMEMO for the chat

    public Omemo omemo() {
        return omemo;
    }

    /** Whether messages to this contact go out encrypted. */
    public boolean wants(JContact c) {
        Omemo o = omemo;
        return o != null && !c.conf_pm && o.wants(XmlStream.bareJid(c.ID));
    }

    /** The chat was opened: learn the contact's devices, so that the first message is encrypted already. */
    public void prefetch(JContact c) {
        Omemo o = omemo;
        if (o != null && !c.conf_pm) {
            o.prefetch(XmlStream.bareJid(c.ID));
        }
    }

    /** Encrypts and sends on the worker thread; never falls back to plain text. */
    void sendEncrypted(final JContact to, final String text, final String id) {
        sender.execute(() -> {
            try {
                Omemo o = omemo;
                if (o == null) {
                    throw new Omemo.OmemoException("OMEMO is off");
                }
                send(o.encryptMessage(to.ID, text, id, "<active xmlns='http://jabber.org/protocol/chatstates'/>"
                        + "<request xmlns='urn:xmpp:receipts'/>"));
            } catch (Exception e) {
                Log.w(TAG, "not sent: " + e);
                p.svc.showToast(Locale.getString("s_omemo_not_sent") + "\n" + e.getMessage(), 1);
            }
        });
    }

    /** New OMEMO keys for this profile (worker thread). */
    public synchronized boolean resetOmemo() {
        Omemo o = omemo;
        if (o == null || !p.connected) {
            return false;
        }
        Map<String, Integer> modes = o.store.modes();
        o.retire();
        omemo = null;
        //noinspection ResultOfMethodCallIgnored
        omemoFile().delete();
        try {
            startOmemo();
        } catch (Exception e) {
            Log.w(TAG, "OMEMO reset: " + e);
            return false;
        }
        for (Map.Entry<String, Integer> e : modes.entrySet()) {
            omemo.store.setMode(e.getKey(), e.getValue());
        }
        return true;
    }

    public Calls calls() {
        return calls;
    }

    // ------------------------------------------------------------------ links

    private final class OmemoLink implements Omemo.Link {
        @Override
        public String bare() {
            return JExtras.this.bare();
        }

        @Override
        public XmlStream.Node iqWait(String type, String to, String body, long timeoutMs) {
            return JExtras.this.iqWait(type, to, body, timeoutMs);
        }

        @Override
        public void iqAsync(String type, String to, String body) {
            JExtras.this.send(iq("ja-" + Jingle.randomId(8), type, to, body));
        }

        @Override
        public void send(String stanza) {
            JExtras.this.send(stanza);
        }

        @Override
        public boolean isOnline() {
            return p.connected;
        }

        @Override
        public List<String> contacts() {
            List<String> out = new ArrayList<>();
            for (JContact c : p.getOnlyContacts()) {
                if (!c.conf_pm) {
                    out.add(XmlStream.bareJid(c.ID));
                }
            }
            return out;
        }
    }

    private final class CallLink implements Calls.Link {
        @Override
        public String bare() {
            return JExtras.this.bare();
        }

        @Override
        public String fullJid() {
            return p.getFullJIDWithResource();
        }

        @Override
        public boolean inRoster(String jid) {
            JContact c = p.getContactByJID(XmlStream.bareJid(jid));
            return c != null && !c.conf_pm;
        }

        @Override
        public XmlStream.Node iqWait(String type, String to, String body, long timeoutMs) {
            return JExtras.this.iqWait(type, to, body, timeoutMs);
        }

        @Override
        public void send(String stanza) {
            JExtras.this.send(stanza);
        }

        @Override
        public boolean isOnline() {
            return p.connected;
        }
    }
}
