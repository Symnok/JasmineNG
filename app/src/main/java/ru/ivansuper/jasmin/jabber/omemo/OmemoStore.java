package ru.ivansuper.jasmin.jabber.omemo;

import org.whispersystems.libsignal.IdentityKey;
import org.whispersystems.libsignal.IdentityKeyPair;
import org.whispersystems.libsignal.InvalidKeyIdException;
import org.whispersystems.libsignal.SignalProtocolAddress;
import org.whispersystems.libsignal.state.PreKeyRecord;
import org.whispersystems.libsignal.state.SessionRecord;
import org.whispersystems.libsignal.state.SignalProtocolStore;
import org.whispersystems.libsignal.state.SignedPreKeyRecord;
import org.whispersystems.libsignal.util.KeyHelper;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * OMEMO keys and sessions of one Jabber profile (build 63), for libsignal: our identity, device id and pre-keys, the
 * sessions with each device of our contacts, their identity keys and our trust in them, the device lists we know and
 * the per-chat encryption setting. Kept in one file ({@code omemo-<jid>.dat} next to Core's profiles), rewritten
 * after every change. Plain Java: the desktop test uses it.
 */
public final class OmemoStore implements SignalProtocolStore {
    static final int PREKEYS = 100;
    /** Trust in a device's identity key: blind trust (until the contact has a verified device), verified, distrusted. */
    public static final int TRUST_BLIND = 0, TRUST_VERIFIED = 1, TRUST_UNTRUSTED = 2;
    /** Per-chat setting: follow whether the contact has OMEMO devices, always on, off. */
    public static final int MODE_AUTO = 0, MODE_ON = 1, MODE_OFF = 2;

    private static final int FORMAT = 1;
    private final File file;
    private IdentityKeyPair identity;
    private int registrationId, deviceId, nextPreKeyId = 1, signedPreKeyId = 1;
    private long signedPreKeyTime;
    private final TreeMap<Integer, byte[]> preKeys = new TreeMap<>();
    private final TreeMap<Integer, byte[]> signedPreKeys = new TreeMap<>();
    private final Map<String, byte[]> sessions = new LinkedHashMap<>();     // "jid/device"
    private final Map<String, byte[]> identities = new LinkedHashMap<>();   // "jid/device" -> serialized identity key
    private final Map<String, Integer> trust = new LinkedHashMap<>();       // "jid/device"
    private final Map<String, Set<Integer>> devices = new LinkedHashMap<>(); // jid -> its device ids
    private final Map<String, Integer> modes = new LinkedHashMap<>();       // jid -> MODE_*

    private OmemoStore(File file) {
        this.file = file;
    }

    /** The store in {@code file}, made (new identity, device id and pre-keys) when there is none. */
    static synchronized OmemoStore open(File file) throws IOException {
        OmemoStore s = new OmemoStore(file);
        if (file.exists()) {
            s.load();
        } else {
            s.create();
            s.save();
        }
        return s;
    }

    private void create() {
        try {
            identity = KeyHelper.generateIdentityKeyPair();
            registrationId = KeyHelper.generateRegistrationId(false);
            deviceId = 1 + new SecureRandom().nextInt(0x7FFFFFFE);
            SignedPreKeyRecord spk = KeyHelper.generateSignedPreKey(identity, signedPreKeyId);
            signedPreKeys.put(signedPreKeyId, spk.serialize());
            signedPreKeyTime = System.currentTimeMillis();
            refillPreKeys();
        } catch (org.whispersystems.libsignal.InvalidKeyException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Tops the one-time pre-keys up to {@link #PREKEYS}; true if any were made. */
    synchronized boolean refillPreKeys() {
        int need = PREKEYS - preKeys.size();
        if (need <= 0) {
            return false;
        }
        for (PreKeyRecord r : KeyHelper.generatePreKeys(nextPreKeyId, need)) {
            preKeys.put(r.getId(), r.serialize());
        }
        nextPreKeyId = (nextPreKeyId + need) % 0xFFFFFE + 1;
        save();
        return true;
    }

    // ------------------------------------------------------------------ our device

    synchronized int deviceId() {
        return deviceId;
    }

    synchronized int signedPreKeyId() {
        return signedPreKeyId;
    }

    synchronized Map<Integer, byte[]> preKeyPublics() {
        Map<Integer, byte[]> out = new TreeMap<>();
        for (Map.Entry<Integer, byte[]> e : preKeys.entrySet()) {
            try {
                out.put(e.getKey(), new PreKeyRecord(e.getValue()).getKeyPair().getPublicKey().serialize());
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    synchronized SignedPreKeyRecord currentSignedPreKey() {
        try {
            return new SignedPreKeyRecord(signedPreKeys.get(signedPreKeyId));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ contacts' devices, trust, chat setting

    private static String key(String jid, int device) {
        return jid + "/" + device;
    }

    synchronized Set<Integer> devicesOf(String jid) {
        Set<Integer> d = devices.get(jid);
        return d == null ? null : new LinkedHashSet<>(d);
    }

    /** Sets a device list; true when it changed. */
    synchronized boolean setDevices(String jid, Set<Integer> ids) {
        Set<Integer> old = devices.get(jid);
        if (old != null && old.equals(ids)) {
            return false;
        }
        devices.put(jid, new LinkedHashSet<>(ids));
        save();
        return true;
    }

    synchronized int trustOf(String jid, int device) {
        Integer t = trust.get(key(jid, device));
        return t == null ? TRUST_BLIND : t;
    }

    public synchronized void setTrust(String jid, int device, int level) {
        trust.put(key(jid, device), level);
        save();
    }

    /** The identity key (33 bytes) of a contact's device, or null when not met yet. */
    synchronized byte[] identityOf(String jid, int device) {
        return identities.get(key(jid, device));
    }

    public synchronized int modeOf(String jid) {
        Integer m = modes.get(jid);
        return m == null ? MODE_AUTO : m;
    }

    public synchronized void setMode(String jid, int mode) {
        if (mode == MODE_AUTO) {
            modes.remove(jid);
        } else {
            modes.put(jid, mode);
        }
        save();
    }

    private boolean anyVerified(String jid) {
        String p = jid + "/";
        for (Map.Entry<String, Integer> e : trust.entrySet()) {
            if (e.getKey().startsWith(p) && e.getValue() == TRUST_VERIFIED) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ IdentityKeyStore

    @Override
    public synchronized IdentityKeyPair getIdentityKeyPair() {
        return identity;
    }

    @Override
    public synchronized int getLocalRegistrationId() {
        return registrationId;
    }

    /**
     * Remembers a device's identity key. A new device is trusted blindly unless the contact already has a verified one
     * (then it waits for verification); a device whose key changed is distrusted.
     */
    @Override
    public synchronized boolean saveIdentity(SignalProtocolAddress address, IdentityKey identityKey) {
        String k = key(address.getName(), address.getDeviceId());
        byte[] now = identityKey.serialize();
        byte[] old = identities.get(k);
        if (old != null && java.util.Arrays.equals(old, now)) {
            return false;
        }
        identities.put(k, now);
        if (old != null) {
            trust.put(k, TRUST_UNTRUSTED);
        } else if (!trust.containsKey(k)) {
            trust.put(k, anyVerified(address.getName()) ? TRUST_UNTRUSTED : TRUST_BLIND);
        }
        save();
        return old != null;
    }

    /** Whom we encrypt to is decided by the trust above; libsignal itself never refuses a key. */
    @Override
    public boolean isTrustedIdentity(SignalProtocolAddress address, IdentityKey identityKey, Direction direction) {
        return true;
    }

    @Override
    public synchronized IdentityKey getIdentity(SignalProtocolAddress address) {
        byte[] b = identities.get(key(address.getName(), address.getDeviceId()));
        try {
            return b == null ? null : new IdentityKey(b, 0);
        } catch (org.whispersystems.libsignal.InvalidKeyException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ PreKeyStore

    @Override
    public synchronized PreKeyRecord loadPreKey(int id) throws InvalidKeyIdException {
        byte[] b = preKeys.get(id);
        if (b == null) {
            throw new InvalidKeyIdException("no pre-key " + id);
        }
        try {
            return new PreKeyRecord(b);
        } catch (IOException e) {
            throw new InvalidKeyIdException(e);
        }
    }

    @Override
    public synchronized void storePreKey(int id, PreKeyRecord record) {
        preKeys.put(id, record.serialize());
        save();
    }

    @Override
    public synchronized boolean containsPreKey(int id) {
        return preKeys.containsKey(id);
    }

    @Override
    public synchronized void removePreKey(int id) {
        if (preKeys.remove(id) != null) {
            save();
        }
    }

    synchronized int preKeyCount() {
        return preKeys.size();
    }

    // ------------------------------------------------------------------ SignedPreKeyStore

    @Override
    public synchronized SignedPreKeyRecord loadSignedPreKey(int id) throws InvalidKeyIdException {
        byte[] b = signedPreKeys.get(id);
        if (b == null) {
            throw new InvalidKeyIdException("no signed pre-key " + id);
        }
        try {
            return new SignedPreKeyRecord(b);
        } catch (IOException e) {
            throw new InvalidKeyIdException(e);
        }
    }

    @Override
    public synchronized List<SignedPreKeyRecord> loadSignedPreKeys() {
        List<SignedPreKeyRecord> out = new ArrayList<>();
        for (byte[] b : signedPreKeys.values()) {
            try {
                out.add(new SignedPreKeyRecord(b));
            } catch (IOException ignored) {
            }
        }
        return out;
    }

    @Override
    public synchronized void storeSignedPreKey(int id, SignedPreKeyRecord record) {
        signedPreKeys.put(id, record.serialize());
        save();
    }

    @Override
    public synchronized boolean containsSignedPreKey(int id) {
        return signedPreKeys.containsKey(id);
    }

    @Override
    public synchronized void removeSignedPreKey(int id) {
        if (signedPreKeys.remove(id) != null) {
            save();
        }
    }

    // ------------------------------------------------------------------ SessionStore

    @Override
    public synchronized SessionRecord loadSession(SignalProtocolAddress address) {
        byte[] b = sessions.get(key(address.getName(), address.getDeviceId()));
        if (b != null) {
            try {
                return new SessionRecord(b);
            } catch (IOException ignored) {
            }
        }
        return new SessionRecord();
    }

    @Override
    public synchronized List<Integer> getSubDeviceSessions(String name) {
        List<Integer> out = new ArrayList<>();
        String p = name + "/";
        for (String k : sessions.keySet()) {
            if (k.startsWith(p)) {
                try {
                    out.add(Integer.parseInt(k.substring(p.length())));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return out;
    }

    @Override
    public synchronized void storeSession(SignalProtocolAddress address, SessionRecord record) {
        sessions.put(key(address.getName(), address.getDeviceId()), record.serialize());
        save();
    }

    /** b72: forgets everything about jid's devices (sessions, keys, trust, device list); the chat setting stays. */
    synchronized void forget(String jid) {
        String p = jid + "/";
        for (java.util.Iterator<String> it = sessions.keySet().iterator(); it.hasNext(); ) { if (it.next().startsWith(p)) { it.remove(); } }
        for (java.util.Iterator<String> it = identities.keySet().iterator(); it.hasNext(); ) { if (it.next().startsWith(p)) { it.remove(); } }
        for (java.util.Iterator<String> it = trust.keySet().iterator(); it.hasNext(); ) { if (it.next().startsWith(p)) { it.remove(); } }
        devices.remove(jid);
        save();
    }

    /** b70: whether we have an OMEMO session with any device of jid (it wrote to us, or we to it). */
    synchronized boolean hasSessionWith(String jid) {
        String p = jid + "/";
        for (String k : sessions.keySet()) {
            if (k.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /** b81: the devices of jid we have a session with. */
    synchronized Set<Integer> sessionDevices(String jid) {
        Set<Integer> out = new java.util.LinkedHashSet<>();
        String p = jid + "/";
        for (String k : sessions.keySet()) {
            if (k.startsWith(p)) {
                try {
                    out.add(Integer.parseInt(k.substring(p.length())));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return out;
    }

    @Override
    public synchronized boolean containsSession(SignalProtocolAddress address) {
        byte[] b = sessions.get(key(address.getName(), address.getDeviceId()));
        if (b == null) {
            return false;
        }
        try {
            return new SessionRecord(b).getSessionState().hasSenderChain();
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public synchronized void deleteSession(SignalProtocolAddress address) {
        if (sessions.remove(key(address.getName(), address.getDeviceId())) != null) {
            save();
        }
    }

    @Override
    public synchronized void deleteAllSessions(String name) {
        for (Integer d : getSubDeviceSessions(name)) {
            sessions.remove(key(name, d));
        }
        save();
    }

    // ------------------------------------------------------------------ the file

    private static void wb(DataOutputStream o, byte[] b) throws IOException {
        o.writeInt(b.length);
        o.write(b);
    }

    private static byte[] rb(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > 1 << 22) {
            throw new IOException("bad length");
        }
        byte[] b = new byte[n];
        in.readFully(b);
        return b;
    }

    private static void writeBytesMap(DataOutputStream o, Map<?, byte[]> m) throws IOException {
        o.writeInt(m.size());
        for (Map.Entry<?, byte[]> e : m.entrySet()) {
            o.writeUTF(String.valueOf(e.getKey()));
            wb(o, e.getValue());
        }
    }

    /** b83: set once the keys are reset: a late save from a worker thread must not bring the old file back. */
    private boolean retired;

    synchronized void retire() {
        retired = true;
    }

    /** b83: the chats' encryption choices (kept over a key reset). */
    public synchronized Map<String, Integer> modes() {
        return new LinkedHashMap<>(modes);
    }

    /** Told after every change (any thread): the chat shows the encryption state. */
    public volatile Runnable changed;

    synchronized void save() {
        Runnable r = changed;
        if (r != null) {
            r.run();
        }
        if (retired) {
            return;
        }
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            DataOutputStream o = new DataOutputStream(bo);
            o.writeInt(FORMAT);
            wb(o, identity.serialize());
            o.writeInt(registrationId);
            o.writeInt(deviceId);
            o.writeInt(nextPreKeyId);
            o.writeInt(signedPreKeyId);
            o.writeLong(signedPreKeyTime);
            writeBytesMap(o, preKeys);
            writeBytesMap(o, signedPreKeys);
            writeBytesMap(o, sessions);
            writeBytesMap(o, identities);
            o.writeInt(trust.size());
            for (Map.Entry<String, Integer> e : trust.entrySet()) {
                o.writeUTF(e.getKey());
                o.writeInt(e.getValue());
            }
            o.writeInt(devices.size());
            for (Map.Entry<String, Set<Integer>> e : devices.entrySet()) {
                o.writeUTF(e.getKey());
                o.writeInt(e.getValue().size());
                for (int d : e.getValue()) {
                    o.writeInt(d);
                }
            }
            o.writeInt(modes.size());
            for (Map.Entry<String, Integer> e : modes.entrySet()) {
                o.writeUTF(e.getKey());
                o.writeInt(e.getValue());
            }
            o.flush();
            File tmp = new File(file.getPath() + ".tmp");
            FileOutputStream fo = new FileOutputStream(tmp);
            try {
                fo.write(bo.toByteArray());
                fo.getFD().sync();
            } finally {
                fo.close();
            }
            if (!tmp.renameTo(file)) {
                file.delete();
                if (!tmp.renameTo(file)) {
                    throw new IOException("cannot replace " + file);
                }
            }
        } catch (IOException e) {
            android.util.Log.e("jasmin/omemo", "cannot save " + file + ": " + e);
        }
    }

    private void load() throws IOException {
        DataInputStream in = new DataInputStream(new FileInputStream(file));
        try {
            if (in.readInt() != FORMAT) {
                throw new IOException("unknown OMEMO store format");
            }
            try {
                identity = new IdentityKeyPair(rb(in));
            } catch (org.whispersystems.libsignal.InvalidKeyException e) {
                throw new IOException(e);
            }
            registrationId = in.readInt();
            deviceId = in.readInt();
            nextPreKeyId = in.readInt();
            signedPreKeyId = in.readInt();
            signedPreKeyTime = in.readLong();
            int n = in.readInt();
            for (int i = 0; i < n; i++) {
                preKeys.put(Integer.parseInt(in.readUTF()), rb(in));
            }
            n = in.readInt();
            for (int i = 0; i < n; i++) {
                signedPreKeys.put(Integer.parseInt(in.readUTF()), rb(in));
            }
            n = in.readInt();
            for (int i = 0; i < n; i++) {
                sessions.put(in.readUTF(), rb(in));
            }
            n = in.readInt();
            for (int i = 0; i < n; i++) {
                identities.put(in.readUTF(), rb(in));
            }
            n = in.readInt();
            for (int i = 0; i < n; i++) {
                trust.put(in.readUTF(), in.readInt());
            }
            n = in.readInt();
            for (int i = 0; i < n; i++) {
                String jid = in.readUTF();
                int k = in.readInt();
                Set<Integer> s = new LinkedHashSet<>();
                for (int j = 0; j < k; j++) {
                    s.add(in.readInt());
                }
                devices.put(jid, s);
            }
            n = in.readInt();
            for (int i = 0; i < n; i++) {
                modes.put(in.readUTF(), in.readInt());
            }
        } finally {
            in.close();
        }
    }

    /** Hex fingerprint of an identity key (the 32 key bytes, in groups of 8), as Conversations shows it. */
    public static String fingerprint(byte[] identityKey) {
        StringBuilder sb = new StringBuilder();
        int start = identityKey.length == 33 ? 1 : 0;
        for (int i = start; i < identityKey.length; i++) {
            if (i > start && (i - start) % 4 == 0) {
                sb.append(' ');
            }
            sb.append(String.format(java.util.Locale.US, "%02x", identityKey[i] & 0xFF));
        }
        return sb.toString();
    }
}
