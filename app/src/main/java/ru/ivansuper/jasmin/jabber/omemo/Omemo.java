package ru.ivansuper.jasmin.jabber.omemo;

import org.whispersystems.libsignal.DuplicateMessageException;
import org.whispersystems.libsignal.IdentityKey;
import org.whispersystems.libsignal.SessionBuilder;
import org.whispersystems.libsignal.SessionCipher;
import org.whispersystems.libsignal.NoSessionException;
import org.whispersystems.libsignal.SignalProtocolAddress;
import org.whispersystems.libsignal.ecc.Curve;
import org.whispersystems.libsignal.protocol.CiphertextMessage;
import org.whispersystems.libsignal.protocol.PreKeySignalMessage;
import org.whispersystems.libsignal.protocol.SignalMessage;
import org.whispersystems.libsignal.state.PreKeyBundle;
import org.whispersystems.libsignal.state.SignedPreKeyRecord;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * OMEMO (XEP-0384 in its widely used 0.3 form, namespace eu.siacs.conversations.axolotl) for one Jabber session
 * (build 63): our device list and key bundle in PEP, the contacts' device lists and bundles, and message encryption
 * with libsignal sessions (AES-128-GCM payload, its key and tag sent to every device through the Signal session).
 * Works with Conversations, Gajim, Dino, Monal, Cheogram, Psi+ and others. One-to-one chats only.
 */
@android.annotation.TargetApi(19)
public final class Omemo {
    private static final String TAG = "jasmin/omemo";
    public static final String NS = "eu.siacs.conversations.axolotl";
    public static final String NODE_DEVICES = NS + ".devicelist";
    static final String NODE_BUNDLES = NS + ".bundles:";
    static final String NS_PUBSUB = "http://jabber.org/protocol/pubsub";
    public static final String NS_PUBSUB_EVENT = "http://jabber.org/protocol/pubsub#event";
    public static final String NS_EME = "urn:xmpp:eme:0";
    public static final String NS_HINTS = "urn:xmpp:hints";
    private static final long IQ_TIMEOUT = 15000;
    /** The lock in front of encrypted messages (as Core.LOCK). */
    public static final String LOCK = "🔒 ";
    static final String FALLBACK = "I sent you an OMEMO encrypted message but your client doesn’t seem to support that.";

    /** What XmppSession does for us. */
    public interface Link {
        String bare();

        /** Sends an iq and waits for the answer (null on timeout); never on the reading thread. */
        XmlStream.Node iqWait(String type, String to, String body, long timeoutMs);

        /** Sends an iq without waiting. */
        void iqAsync(String type, String to, String body);

        void send(String stanza);

        boolean isOnline();

        /** b79: the bare JIDs in our roster (empty until it has arrived). */
        List<String> contacts();
    }

    /** Why a message could not be encrypted. */
    public static final class OmemoException extends Exception {
        public OmemoException(String m) {
            super(m);
        }
    }

    public final OmemoStore store;
    private final Link link;
    private final Object cipherLock = new Object();
    private final SecureRandom random = new SecureRandom();
    /** Device lists fetched in this session (fresh), and devices whose bundle failed in it (not tried again). */
    private final Set<String> fetched = Collections.synchronizedSet(new HashSet<String>());
    private final Set<String> broken = Collections.synchronizedSet(new HashSet<String>());
    /** b142: contacts whose device list does not exist on their server (item-not-found): they have no OMEMO. */
    private final Set<String> noList = Collections.synchronizedSet(new HashSet<String>());
    private volatile boolean published;

    public Omemo(File file, Link link) throws IOException {
        this.store = OmemoStore.open(file);
        this.link = link;
    }

    /** JasmineNeo: the object outlives a connection; a new login looks device lists and bundles up again. */
    public void newLogin() {
        fetched.clear();
        broken.clear();
        noList.clear();
        repaired.clear();
        published = false;
    }

    public int deviceId() {
        return store.deviceId();
    }

    /** Our own fingerprint (for the trust dialog). */
    public String ownFingerprint() {
        return OmemoStore.fingerprint(store.getIdentityKeyPair().getPublicKey().serialize());
    }

    // ------------------------------------------------------------------ login: our device and bundle

    /** After login, on a worker thread: our device in our device list, our bundle published. */
    public void start() {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Set<Integer> before = store.devicesOf(link.bare());   // b81: the fetch below replaces it
                    before = before == null ? new LinkedHashSet<Integer>() : new LinkedHashSet<>(before);
                    Set<Integer> own = fetchDevices(link.bare());
                    if (own == null) {
                        own = fetchDevices(link.bare());   // b77: one retry: a list with only us drops our other clients
                    }
                    if (own == null) {
                        Set<Integer> stored = store.devicesOf(link.bare());
                        own = stored == null ? new LinkedHashSet<Integer>() : new LinkedHashSet<>(stored);
                        android.util.Log.w(TAG, link.bare() + ": own device list not answered; keeping " + own);
                    } else {
                        own = new LinkedHashSet<>(own);
                    }
                    publishBundle();
                    if (!own.contains(store.deviceId())) {
                        own.add(store.deviceId());
                        publishDevices(own);
                    }
                    published = true;
                    android.util.Log.i(TAG, link.bare() + ": OMEMO device " + store.deviceId() + " ready");
                    // b74: open the account's device list and the key nodes of all its devices (also those of our
                    // other clients, e.g. Gajim), in case the server made them owner-only: contacts get closed-node then
                    openNode(NODE_DEVICES);
                    // b78: also devices of ours the server does not list but that wrote to us (Gajim whose own
                    // publish the server refused): their key nodes stay closed to contacts otherwise
                    Set<Integer> all = new LinkedHashSet<>(own);
                    all.addAll(before);
                    all.addAll(store.sessionDevices(link.bare()));   // b81: our clients that wrote to us
                    all.remove(store.deviceId());
                    all.add(store.deviceId());
                    // b80: a device of ours that wrote to us (a session proves it) but is missing from the server's
                    // list (its own publish was refused: Gajim on xabber.org) goes back in, or contacts leave it out
                    Set<Integer> listed = new LinkedHashSet<>(own);
                    for (int id : all) {
                        if (!listed.contains(id) && store.containsSession(new SignalProtocolAddress(link.bare(), id))) {
                            listed.add(id);
                        }
                    }
                    if (!listed.equals(own)) {
                        android.util.Log.i(TAG, link.bare() + ": adding our other devices to the list: " + listed);
                        publishDevices(listed);
                    }
                    for (int id : all) {
                        if (id != store.deviceId()) {
                            openNode(NODE_BUNDLES + (id & 0xFFFFFFFFL));
                            // b82: does the server hold that device's keys at all (we are the owner: no access limit)?
                            XmlStream.Node r = link.iqWait("get", "", "<pubsub xmlns='" + NS_PUBSUB + "'><items node='" + NODE_BUNDLES
                                    + (id & 0xFFFFFFFFL) + "' max_items='1'/></pubsub>", IQ_TIMEOUT);
                            XmlStream.Node items = r == null || !r.attr("type").equals("result") ? null : child(r, "pubsub", NS_PUBSUB, "items");
                            XmlStream.Node err = r == null ? null : r.child("error");
                            android.util.Log.i(TAG, link.bare() + ": keys of our device " + (id & 0xFFFFFFFFL) + " on the server: "
                                    + (r == null ? "no answer" : items != null && items.child("item") != null ? "present"
                                    : r.attr("type") + (err == null || err.kids.isEmpty() ? " (empty)" : " " + err.kids.get(0).local())));
                        }
                    }
                    if (!"open".equals(accessOf(NODE_DEVICES))) {
                        // b79: the server keeps our nodes whitelist-only (xabber.org) whatever we configure: then
                        // make our contacts members, who may read a whitelist node (XEP-0060 4.5)
                        List<String> nodes = new ArrayList<>();
                        nodes.add(NODE_DEVICES);
                        for (int id : all) {
                            nodes.add(NODE_BUNDLES + (id & 0xFFFFFFFFL));
                        }
                        whitelistContacts(nodes);
                    }
                } catch (RuntimeException e) {
                    android.util.Log.w(TAG, link.bare() + ": OMEMO start failed: " + e);
                }
            }
        }, "omemo-start");
        t.setDaemon(true);
        t.start();
    }

    private static final String PUBLISH_OPEN = "<publish-options><x xmlns='jabber:x:data' type='submit'>"
            + "<field var='FORM_TYPE' type='hidden'><value>http://jabber.org/protocol/pubsub#publish-options</value></field>"
            + "<field var='pubsub#access_model'><value>open</value></field></x></publish-options>";

    /** Publishes to our PEP node, open to everyone (contacts need it before they are in our roster); without the
     * access option when the server refuses it. */
    private boolean publish(String node, String item) {
        String body = "<pubsub xmlns='" + NS_PUBSUB + "'><publish node='" + XmlStream.escape(node) + "'><item id='current'>" + item + "</item></publish>";
        XmlStream.Node r = link.iqWait("set", "", body + PUBLISH_OPEN + "</pubsub>", IQ_TIMEOUT);
        if (r != null && r.attr("type").equals("result")) {
            return true;
        }
        // b70: the node exists with another access model (some clients make it "whitelist": contacts then get
        // closed-node and cannot encrypt to us). Open it, as Conversations does, and publish again.
        if (openNode(node)) {
            r = link.iqWait("set", "", body + PUBLISH_OPEN + "</pubsub>", IQ_TIMEOUT);
            if (r != null && r.attr("type").equals("result")) {
                return true;
            }
        }
        r = link.iqWait("set", "", body + "</pubsub>", IQ_TIMEOUT);
        return r != null && r.attr("type").equals("result");
    }

    /** Sets a node of ours to access_model=open (b71/b74); true when the server agreed. */
    private boolean openNode(String node) {
        XmlStream.Node c = link.iqWait("set", "", "<pubsub xmlns='" + NS_PUBSUB + "#owner'><configure node='" + XmlStream.escape(node) + "'>"
                + "<x xmlns='jabber:x:data' type='submit'><field var='FORM_TYPE' type='hidden'><value>" + NS_PUBSUB + "#node_config</value></field>"
                + "<field var='pubsub#access_model'><value>open</value></field></x></configure></pubsub>", IQ_TIMEOUT);
        String why = "";
        if (c != null && !c.attr("type").equals("result")) {
            XmlStream.Node err = c.child("error");
            why = err == null || err.kids.isEmpty() ? " ?" : " " + err.kids.get(0).local();
        }
        android.util.Log.i(TAG, link.bare() + ": opening " + node + ": " + (c == null ? "no answer" : c.attr("type")) + why);
        return c != null && c.attr("type").equals("result");
    }

    /** b79: adds the roster's contacts as members of our whitelist-only nodes (waits a little for the roster). */
    private void whitelistContacts(List<String> nodes) {
        List<String> who = link.contacts();
        for (int i = 0; i < 30 && who.isEmpty() && link.isOnline(); i++) {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                return;
            }
            who = link.contacts();
        }
        if (who.isEmpty()) {
            android.util.Log.i(TAG, link.bare() + ": no contacts to let read our OMEMO keys");
            return;
        }
        StringBuilder aff = new StringBuilder();
        for (String j : who) {
            if (!j.equalsIgnoreCase(link.bare())) {
                aff.append("<affiliation jid='").append(XmlStream.escape(j)).append("' affiliation='member'/>");
            }
        }
        for (String node : nodes) {
            XmlStream.Node r = link.iqWait("set", "", "<pubsub xmlns='" + NS_PUBSUB + "#owner'><affiliations node='" + XmlStream.escape(node) + "'>"
                    + aff + "</affiliations></pubsub>", IQ_TIMEOUT);
            String why = "";
            if (r != null && !r.attr("type").equals("result")) {
                XmlStream.Node err = r.child("error");
                why = err == null || err.kids.isEmpty() ? " ?" : " " + err.kids.get(0).local();
            }
            android.util.Log.i(TAG, link.bare() + ": " + who.size() + " contacts as members of " + node + ": "
                    + (r == null ? "no answer" : r.attr("type")) + why);
        }
    }

    /** b78: logs a node's access model as the server reports it (after opening it); returns it. */
    private String accessOf(String node) {
        XmlStream.Node r = link.iqWait("get", "", "<pubsub xmlns='" + NS_PUBSUB + "#owner'><configure node='" + XmlStream.escape(node) + "'/></pubsub>", IQ_TIMEOUT);
        String model = "?";
        if (r != null && r.attr("type").equals("result")) {
            XmlStream.Node ps = r.child("pubsub");
            XmlStream.Node cf = ps == null ? null : ps.child("configure");
            XmlStream.Node x = cf == null ? null : cf.child("x");
            if (x != null) {
                for (XmlStream.Node f : x.kids) {
                    if (f.local().equals("field") && f.attr("var").equals("pubsub#access_model")) {
                        model = f.childText("value");
                    }
                }
            }
        } else if (r != null) {
            XmlStream.Node err = r.child("error");
            model = "error " + (err == null || err.kids.isEmpty() ? "?" : err.kids.get(0).local());
        }
        android.util.Log.i(TAG, link.bare() + ": " + node + " access model: " + model);
        return model;
    }

    // ------------------------------------------------------------------ b83: removing our devices, resetting our keys

    /** Set when this device's keys were reset: it no longer puts itself back into our list. */
    private volatile boolean retired;

    /**
     * Takes devices of ours off our device list, deletes their key nodes and forgets our sessions with them (else
     * the next login would put them back). Blocking: worker thread.
     *
     * @return false when the list could not be read or written
     */
    public boolean removeOwnDevices(Set<Integer> ids) {
        Set<Integer> cur = fetchDevices(link.bare());
        if (cur == null) {
            return false;
        }
        Set<Integer> keep = new LinkedHashSet<>(cur);
        keep.removeAll(ids);
        synchronized (cipherLock) {
            for (int id : ids) {
                store.deleteSession(new SignalProtocolAddress(link.bare(), id));
            }
        }
        boolean ok = publishDevices(keep);
        for (int id : ids) {
            XmlStream.Node r = link.iqWait("set", "", "<pubsub xmlns='" + NS_PUBSUB + "#owner'><delete node='" + NODE_BUNDLES
                    + (id & 0xFFFFFFFFL) + "'/></pubsub>", IQ_TIMEOUT);
            android.util.Log.i(TAG, link.bare() + ": removed our device " + (id & 0xFFFFFFFFL) + " (list " + (ok ? "updated" : "NOT updated")
                    + ", keys " + (r == null ? "no answer" : r.attr("type")) + ")");
        }
        return ok;
    }

    /** Before a key reset: this device leaves our list and its keys go; nothing of it is saved any more. */
    public boolean retire() {
        retired = true;
        Set<Integer> me = new LinkedHashSet<>();
        me.add(store.deviceId());
        boolean ok = removeOwnDevices(me);
        store.retire();
        return ok;
    }

    private boolean publishDevices(Set<Integer> ids) {
        StringBuilder sb = new StringBuilder("<list xmlns='" + NS + "'>");
        for (int id : ids) {
            sb.append("<device id='").append(id & 0xFFFFFFFFL).append("'/>");
        }
        sb.append("</list>");
        if (publish(NODE_DEVICES, sb.toString())) {
            store.setDevices(link.bare(), ids);
            return true;
        }
        return false;
    }

    private void publishBundle() {
        SignedPreKeyRecord spk = store.currentSignedPreKey();
        StringBuilder sb = new StringBuilder("<bundle xmlns='" + NS + "'>");
        sb.append("<signedPreKeyPublic signedPreKeyId='").append(spk.getId()).append("'>")
                .append(XmlStream.base64(spk.getKeyPair().getPublicKey().serialize())).append("</signedPreKeyPublic>");
        sb.append("<signedPreKeySignature>").append(XmlStream.base64(spk.getSignature())).append("</signedPreKeySignature>");
        sb.append("<identityKey>").append(XmlStream.base64(store.getIdentityKeyPair().getPublicKey().serialize())).append("</identityKey>");
        sb.append("<prekeys>");
        for (Map.Entry<Integer, byte[]> e : store.preKeyPublics().entrySet()) {
            sb.append("<preKeyPublic preKeyId='").append(e.getKey()).append("'>").append(XmlStream.base64(e.getValue())).append("</preKeyPublic>");
        }
        sb.append("</prekeys></bundle>");
        publish(NODE_BUNDLES + store.deviceId(), sb.toString());
    }

    // ------------------------------------------------------------------ device lists

    /** A device list from PEP (an event or a fetch). */
    public void onDeviceList(String jid, XmlStream.Node list) {
        Set<Integer> ids = parseList(list);
        store.setDevices(jid, ids);
        fetched.add(jid);
        if (jid.equals(link.bare()) && published && !retired && !ids.contains(store.deviceId())) {
            // another of our clients dropped us from the list: put us back (a worker thread: iqWait)
            final Set<Integer> mine = new LinkedHashSet<>(ids);
            mine.add(store.deviceId());
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    publishDevices(mine);
                }
            }, "omemo-devices");
            t.setDaemon(true);
            t.start();
        }
    }

    private static Set<Integer> parseList(XmlStream.Node list) {
        Set<Integer> ids = new LinkedHashSet<>();
        if (list == null) {
            return ids;
        }
        for (XmlStream.Node d : list.kids) {
            if (d.local().equals("device")) {
                try {
                    long v = Long.parseLong(d.attr("id").trim());
                    if (v > 0 && v <= 0x7FFFFFFFL) {
                        ids.add((int) v);
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return ids;
    }

    /** Fetches a device list (blocking); null when there was no answer, empty when the contact has no OMEMO. */
    private Set<Integer> fetchDevices(String jid) {
        String to = jid.equals(link.bare()) ? "" : jid;
        XmlStream.Node r = link.iqWait("get", to, "<pubsub xmlns='" + NS_PUBSUB + "'><items node='" + NODE_DEVICES + "' max_items='1'/></pubsub>", IQ_TIMEOUT);
        if (r == null) {
            return null;
        }
        Set<Integer> known = store.devicesOf(jid);
        if (!r.attr("type").equals("result")) {
            // b70: an error (no such node, or the server keeps the list from us) says nothing about the contact's
            // devices: keep the ones we know from its messages instead of wiping them (that made messages go plaintext)
            XmlStream.Node err = r.child("error");
            String why = err == null || err.kids.isEmpty() ? "?" : err.kids.get(0).local();
            android.util.Log.i(TAG, "device list of " + jid + ": error " + why + "; keeping " + known);
            if (why.equals("item-not-found")) {
                noList.add(jid);
            }
            if (jid.equals(link.bare())) {
                fetched.add(jid);
            }   // b77: a contact's list is asked again with the next message (it may be opened meanwhile)
            return known;
        }
        XmlStream.Node items = child(r, "pubsub", NS_PUBSUB, "items");
        XmlStream.Node item = items == null ? null : items.child("item");
        Set<Integer> ids = parseList(item == null ? null : item.child("list", NS));
        android.util.Log.i(TAG, "device list of " + jid + ": " + ids + (known == null ? "" : " (known " + known + ")"));
        if (ids.isEmpty() && known != null && !known.isEmpty()) {
            fetched.add(jid);
            return known;   // an empty list, yet the contact wrote to us with OMEMO: keep those devices
        }
        store.setDevices(jid, ids);
        fetched.add(jid);
        return ids;
    }

    private static XmlStream.Node child(XmlStream.Node n, String name, String ns, String inner) {
        XmlStream.Node c = n.child(name, ns);
        return c == null ? null : c.child(inner);
    }

    /** Looks up a contact's devices in the background (when a chat opens), so the first message knows them. */
    public void prefetch(final String jid) {
        if (fetched.contains(jid) || !link.isOnline()) {
            return;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                fetchDevices(jid);
            }
        }, "omemo-prefetch");
        t.setDaemon(true);
        t.start();
    }

    /** b72: drops a contact's stored OMEMO keys and sessions; the next message looks its devices up again. */
    public void forget(String jid) {
        synchronized (cipherLock) {
            store.forget(jid);
        }
        fetched.remove(jid);
        noList.remove(jid);
        String p = jid + "/";
        synchronized (broken) {
            for (java.util.Iterator<String> it = broken.iterator(); it.hasNext(); ) { if (it.next().startsWith(p)) { it.remove(); } }
        }
        android.util.Log.i(TAG, "forgot the OMEMO keys of " + jid);
    }

    /** Whether messages to {@code jid} go encrypted: the chat's setting, or (automatic) whether it has devices. */
    /**
     * b87: whether a plaintext reaction (XEP-0444) may go to this contact. Legacy OMEMO cannot encrypt reactions, so
     * they are allowed only when the chat is surely not encrypted: OMEMO set to Off, or Automatic with a device list
     * fetched in this login that is empty and no session with the contact. Unknown = no reactions.
     */
    boolean plainReactionsSafe(String jid) {
        int mode = store.modeOf(jid);
        if (mode != OmemoStore.MODE_AUTO) {
            return mode == OmemoStore.MODE_OFF;
        }
        Set<Integer> d = store.devicesOf(jid);
        // b142: or the contact has no device list at all (item-not-found: no OMEMO)
        return (fetched.contains(jid) || noList.contains(jid)) && (d == null || d.isEmpty()) && !store.hasSessionWith(jid);
    }

    public boolean wants(String jid) {
        int mode = store.modeOf(jid);
        if (mode != OmemoStore.MODE_AUTO) {
            return mode == OmemoStore.MODE_ON;
        }
        Set<Integer> d = store.devicesOf(jid);
        return d != null && !d.isEmpty() || store.hasSessionWith(jid);   // b70: or it already wrote to us with OMEMO
    }

    // ------------------------------------------------------------------ sessions

    private boolean ensureSession(String jid, int device) {
        SignalProtocolAddress addr = new SignalProtocolAddress(jid, device);
        if (store.containsSession(addr)) {
            return true;
        }
        String k = jid + "/" + device;
        if (broken.contains(k)) {
            return false;
        }
        String to = jid.equals(link.bare()) ? "" : jid;
        XmlStream.Node r = link.iqWait("get", to, "<pubsub xmlns='" + NS_PUBSUB + "'><items node='" + NODE_BUNDLES + device + "' max_items='1'/></pubsub>", IQ_TIMEOUT);
        XmlStream.Node items = r == null || !r.attr("type").equals("result") ? null : child(r, "pubsub", NS_PUBSUB, "items");
        XmlStream.Node item = items == null ? null : items.child("item");
        XmlStream.Node b = item == null ? null : item.child("bundle", NS);
        if (b == null) {
            broken.add(k);
            XmlStream.Node err = r == null ? null : r.child("error");
            android.util.Log.i(TAG, "no bundle for " + k + ": " + (r == null ? "no answer" : r.attr("type")
                    + (err == null || err.kids.isEmpty() ? (items == null ? "" : " (no item)") : " " + err.kids.get(0).local())));
            return false;
        }
        try {
            XmlStream.Node spk = b.child("signedPreKeyPublic");
            int spkId = Integer.parseInt(spk.attr("signedPreKeyId").trim());
            byte[] spkPub = djb(XmlStream.unbase64(spk.text()));
            byte[] sig = XmlStream.unbase64(b.childText("signedPreKeySignature"));
            byte[] ik = djb(XmlStream.unbase64(b.childText("identityKey")));
            List<XmlStream.Node> pks = new ArrayList<>();
            XmlStream.Node pre = b.child("prekeys");
            if (pre != null) {
                for (XmlStream.Node p : pre.kids) {
                    if (p.local().equals("preKeyPublic")) {
                        pks.add(p);
                    }
                }
            }
            if (pks.isEmpty()) {
                throw new IOException("no pre-keys");
            }
            XmlStream.Node pk = pks.get(random.nextInt(pks.size()));
            int pkId = Integer.parseInt(pk.attr("preKeyId").trim());
            PreKeyBundle bundle = new PreKeyBundle(0, device, pkId, Curve.decodePoint(djb(XmlStream.unbase64(pk.text())), 0),
                    spkId, Curve.decodePoint(spkPub, 0), sig, new IdentityKey(ik, 0));
            synchronized (cipherLock) {
                new SessionBuilder(store, addr).process(bundle);
            }
            return true;
        } catch (Exception e) {
            broken.add(k);
            android.util.Log.w(TAG, "bad bundle for " + k + ": " + e);
            return false;
        }
    }

    private static byte[] djb(byte[] k) {
        if (k != null && k.length == 32) {
            byte[] r = new byte[33];
            r[0] = 5;
            System.arraycopy(k, 0, r, 1, 32);
            return r;
        }
        return k;
    }

    // ------------------------------------------------------------------ sending

    /**
     * The {@code <message/>} carrying {@code text} OMEMO-encrypted to the contact's trusted devices and our other ones.
     * Blocking (fetches device lists and bundles): call on a worker thread.
     */
    public String encryptMessage(String to, String text, String id, String extra) throws OmemoException {
        String jid = XmlStream.bareJid(to);
        List<SignalProtocolAddress> targets = targets(jid, true);
        android.util.Log.i(TAG, "encrypting to " + jid + " for " + targets);   // b73: which devices get the key
        byte[] key = new byte[16], iv = new byte[12];
        random.nextBytes(key);
        random.nextBytes(iv);
        byte[] sealed;
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            sealed = c.doFinal(text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new OmemoException("encryption failed: " + e.getMessage());
        }
        byte[] payload = java.util.Arrays.copyOf(sealed, sealed.length - 16);
        byte[] material = new byte[32];
        System.arraycopy(key, 0, material, 0, 16);
        System.arraycopy(sealed, sealed.length - 16, material, 16, 16);
        String header = header(targets, material, iv);
        return "<message to='" + XmlStream.escape(jid) + "' type='chat' id='" + XmlStream.escape(id) + "'>"
                + "<encrypted xmlns='" + NS + "'>" + header + "<payload>" + XmlStream.base64(payload) + "</payload></encrypted>"
                + "<encryption xmlns='" + NS_EME + "' namespace='" + NS + "' name='OMEMO'/><store xmlns='" + NS_HINTS + "'/>"
                + "<body>" + XmlStream.escape(FALLBACK) + "</body>" + extra + "</message>";
    }

    /**
     * b92: a group chat message (type groupchat, to the room) encrypted for the trusted devices of every member and our
     * own other ones. A member without usable OMEMO devices stops it: they could not read it.
     */
    String encryptGroupMessage(String room, List<String> members, String text, String id) throws OmemoException {
        java.util.LinkedHashSet<SignalProtocolAddress> all = new java.util.LinkedHashSet<>();
        for (String j : members) {
            all.addAll(targets(XmlStream.bareJid(j), true));
        }
        List<SignalProtocolAddress> targets = new ArrayList<>(all);
        android.util.Log.i(TAG, "encrypting to group chat " + room + " for " + targets);
        byte[] key = new byte[16], iv = new byte[12];
        random.nextBytes(key);
        random.nextBytes(iv);
        byte[] sealed;
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            sealed = c.doFinal(text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new OmemoException("encryption failed: " + e.getMessage());
        }
        byte[] payload = java.util.Arrays.copyOf(sealed, sealed.length - 16);
        byte[] material = new byte[32];
        System.arraycopy(key, 0, material, 0, 16);
        System.arraycopy(sealed, sealed.length - 16, material, 16, 16);
        String header = header(targets, material, iv);
        return "<message to='" + XmlStream.escape(room) + "' type='groupchat' id='" + XmlStream.escape(id) + "'>"
                + "<encrypted xmlns='" + NS + "'>" + header + "<payload>" + XmlStream.base64(payload) + "</payload></encrypted>"
                + "<encryption xmlns='" + NS_EME + "' namespace='" + NS + "' name='OMEMO'/><store xmlns='" + NS_HINTS + "'/>"
                + "<body>" + XmlStream.escape(FALLBACK) + "</body></message>";
    }

    /** The devices a message goes to: the contact's (trusted, with a session) and our own other ones. */
    private List<SignalProtocolAddress> targets(String jid, boolean needContact) throws OmemoException {
        if (!fetched.contains(jid)) {
            fetchDevices(jid);
        }
        if (!fetched.contains(link.bare())) {
            fetchDevices(link.bare());
        }
        Set<Integer> theirs = store.devicesOf(jid);
        if (theirs == null || theirs.isEmpty()) {
            throw new OmemoException(jid + " has no OMEMO devices (or they cannot be looked up)");
        }
        List<SignalProtocolAddress> out = new ArrayList<>();
        int untrusted = 0;
        for (int d : theirs) {
            if (ensureSession(jid, d)) {
                if (store.trustOf(jid, d) == OmemoStore.TRUST_UNTRUSTED) {
                    untrusted++;
                } else {
                    out.add(new SignalProtocolAddress(jid, d));
                }
            }
        }
        if (out.isEmpty() && needContact) {
            throw new OmemoException(untrusted > 0
                    ? jid + "'s OMEMO devices are not trusted: verify them in the chat's OMEMO fingerprints"
                    : "No OMEMO session with " + jid + " could be set up (its keys cannot be read)");
        }
        Set<Integer> mine = store.devicesOf(link.bare());
        if (mine != null) {
            for (int d : mine) {
                if (d != store.deviceId() && ensureSession(link.bare(), d) && store.trustOf(link.bare(), d) != OmemoStore.TRUST_UNTRUSTED) {
                    out.add(new SignalProtocolAddress(link.bare(), d));
                }
            }
        }
        return out;
    }

    private String header(List<SignalProtocolAddress> targets, byte[] material, byte[] iv) throws OmemoException {
        StringBuilder sb = new StringBuilder("<header sid='" + (store.deviceId() & 0xFFFFFFFFL) + "'>");
        synchronized (cipherLock) {
            for (SignalProtocolAddress a : targets) {
                try {
                    CiphertextMessage m = new SessionCipher(store, a).encrypt(material);
                    boolean pre = m.getType() == CiphertextMessage.PREKEY_TYPE;
                    sb.append("<key rid='").append(a.getDeviceId() & 0xFFFFFFFFL).append("'").append(pre ? " prekey='true'" : "").append(">")
                            .append(XmlStream.base64(m.serialize())).append("</key>");
                } catch (Exception e) {
                    android.util.Log.w(TAG, "cannot encrypt for " + a + ": " + e);
                }
            }
        }
        sb.append("<iv>").append(XmlStream.base64(iv)).append("</iv></header>");
        if (sb.indexOf("<key ") < 0) {
            throw new OmemoException("no OMEMO device to encrypt for");
        }
        return sb.toString();
    }

    /** An empty OMEMO message to one device: completes the session the contact started with a pre-key message. */
    private void sendKeyTransport(final SignalProtocolAddress a) {
        try {
            byte[] material = new byte[32], iv = new byte[12];
            random.nextBytes(material);
            random.nextBytes(iv);
            List<SignalProtocolAddress> one = new ArrayList<>();
            one.add(a);
            String h = header(one, material, iv);
            link.send("<message to='" + XmlStream.escape(a.getName()) + "' type='chat'><encrypted xmlns='" + NS + "'>" + h
                    + "</encrypted><store xmlns='" + NS_HINTS + "'/></message>");
        } catch (OmemoException e) {
            android.util.Log.w(TAG, "key transport to " + a + " failed: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ receiving

    /** Returned by {@link #decrypt} for a message to leave out (one we have shown already, or our own echo). */
    public static final String SKIP = "\u0000skip";

    /**
     * The text of an OMEMO message from {@code sender} (a bare JID; ours for carbons of our other devices), prefixed
     * with the lock; null when it carries only keys; {@link #SKIP} for a message read before; a bracketed note when it
     * cannot be read here.
     */
    public String decrypt(XmlStream.Node enc, String sender) {
        XmlStream.Node header = enc.child("header");
        if (header == null) {
            return null;
        }
        int sid;
        try {
            sid = (int) Long.parseLong(header.attr("sid").trim());
        } catch (NumberFormatException e) {
            return null;
        }
        String payload = enc.childText("payload").trim();
        android.util.Log.i(TAG, "OMEMO from " + sender + " device " + (sid & 0xFFFFFFFFL) + (payload.length() == 0 ? " (key only)" : ""));   // b73
        if (sender.equals(link.bare()) && sid == store.deviceId()) {
            return SKIP; // our own message coming back
        }
        XmlStream.Node mine = null;
        for (XmlStream.Node k : header.kids) {
            if (k.local().equals("key")) {
                try {
                    if ((int) Long.parseLong(k.attr("rid").trim()) == store.deviceId()) {
                        mine = k;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (mine == null) {
            return payload.length() == 0 ? null : LOCK + "[OMEMO message not encrypted for this device]";
        }
        SignalProtocolAddress addr = new SignalProtocolAddress(sender, sid);
        String pre = mine.attr("prekey");
        boolean preKey = pre.equals("true") || pre.equals("1");
        byte[] material;
        int before = store.preKeyCount();
        try {
            byte[] raw = XmlStream.unbase64(mine.text());
            synchronized (cipherLock) {
                SessionCipher c = new SessionCipher(store, addr);
                material = preKey ? c.decrypt(new PreKeySignalMessage(raw)) : c.decrypt(new SignalMessage(raw));
            }
        } catch (DuplicateMessageException e) {
            return SKIP;
        } catch (Exception e) {
            android.util.Log.w(TAG, "cannot decrypt from " + addr + ": " + e);
            if (e instanceof NoSessionException) {
                repair(addr);
            } else {
                noteDevice(sender, sid);   // e.g. an old archived message on a replaced session: keep the session
            }
            return payload.length() == 0 ? null : LOCK + "[OMEMO message could not be decrypted: " + e.getClass().getSimpleName() + "]";
        }
        noteDevice(sender, sid);
        if (preKey) {
            // the contact used one of our pre-keys: replace it, and answer so it stops sending pre-key messages
            if (store.preKeyCount() < before || store.preKeyCount() < OmemoStore.PREKEYS) {
                store.refillPreKeys();
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        publishBundle();
                    }
                }, "omemo-bundle");
                t.setDaemon(true);
                t.start();
            }
            sendKeyTransport(addr);
        }
        if (payload.length() == 0) {
            return null; // keys only
        }
        try {
            byte[] key, ct;
            byte[] pl = XmlStream.unbase64(payload);
            if (material.length >= 32) { // key || GCM tag
                key = java.util.Arrays.copyOf(material, 16);
                ct = new byte[pl.length + 16];
                System.arraycopy(pl, 0, ct, 0, pl.length);
                System.arraycopy(material, 16, ct, pl.length, 16);
            } else { // older clients: the tag at the end of the payload
                key = material;
                ct = pl;
            }
            byte[] iv = XmlStream.unbase64(header.childText("iv"));
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            String text = new String(c.doFinal(ct), StandardCharsets.UTF_8);
            String warn = store.trustOf(sender, sid) == OmemoStore.TRUST_UNTRUSTED ? "[untrusted device] " : "";
            return LOCK + warn + text;
        } catch (Exception e) {
            android.util.Log.w(TAG, "bad payload from " + addr + ": " + e);
            return LOCK + "[OMEMO message could not be decrypted]";
        }
    }

    /** b80: when each device's session was last rebuilt (Long.MAX_VALUE once done): at most once a minute, once done. */
    private final Map<String, Long> repaired = Collections.synchronizedMap(new java.util.HashMap<String, Long>());

    /**
     * b77: a device wrote to us on a session we do not have (keys forgotten, profile re-added, a new client such as
     * Gajim on the same account) Note the device, so our messages go to it from now
     * on, start a new session from its published keys and send it an empty pre-key message: its client then
     * replaces the old session and the next messages both ways can be read.
     */
    private void repair(final SignalProtocolAddress addr) {
        final String jid = addr.getName();
        final int device = addr.getDeviceId();
        noteDevice(jid, device);
        final String key = jid + "/" + device;
        long now = System.currentTimeMillis();
        synchronized (repaired) {
            Long last = repaired.get(key);
            if (last != null && (last == Long.MAX_VALUE || now - last < 60000L) || !link.isOnline()) {
                return;
            }
            repaired.put(key, now);
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                broken.remove(jid + "/" + device);
                if (ensureSession(jid, device)) {
                    android.util.Log.i(TAG, "repairing the OMEMO session with " + addr);
                    sendKeyTransport(addr);
                    repaired.put(key, Long.MAX_VALUE);
                } else {
                    android.util.Log.w(TAG, "cannot repair the OMEMO session with " + addr + ": its keys cannot be read");
                }
            }
        }, "omemo-repair");
        t.setDaemon(true);
        t.start();
    }

    /** A device we got a message from is in its owner's list (until the list says otherwise). */
    private void noteDevice(String jid, int sid) {
        Set<Integer> d = store.devicesOf(jid);
        if (d == null) {
            d = new LinkedHashSet<>();
        }
        if (d.add(sid)) {
            store.setDevices(jid, d);
        }
    }

    // ------------------------------------------------------------------ the trust dialog

    /** One device of a contact (or of ours) for the fingerprint list. */
    public static final class DeviceInfo {
        public String jid;
        public int device;
        public String fingerprint; // "" when no session yet
        public int trust;
        public boolean own;
    }

    /** The contact's and our other devices, setting up sessions to learn their keys (blocking). */
    public List<DeviceInfo> devicesForTrust(String jid) {
        List<DeviceInfo> out = new ArrayList<>();
        for (String who : new String[]{jid, link.bare()}) {
            if (!fetched.contains(who) && link.isOnline()) {
                fetchDevices(who);
            }
            Set<Integer> ids = store.devicesOf(who);
            if (ids == null) {
                continue;
            }
            for (int d : ids) {
                if (who.equals(link.bare()) && d == store.deviceId()) {
                    continue;
                }
                if (link.isOnline()) {
                    ensureSession(who, d);
                }
                DeviceInfo i = new DeviceInfo();
                i.jid = who;
                i.device = d;
                byte[] ik = store.identityOf(who, d);
                i.fingerprint = ik == null ? "" : OmemoStore.fingerprint(ik);
                i.trust = store.trustOf(who, d);
                i.own = who.equals(link.bare());
                out.add(i);
            }
        }
        return out;
    }
}
