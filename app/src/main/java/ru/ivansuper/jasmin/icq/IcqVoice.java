package ru.ivansuper.jasmin.icq;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.UnsupportedEncodingException;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;

import ru.ivansuper.jasmin.chats.ContactMarks;
import ru.ivansuper.jasmin.jabber.calls.CallPeers;
import ru.ivansuper.jasmin.jabber.calls.CallsEdition;
import ru.ivansuper.jasmin.jabber.calls.IcqCalls;
import ru.ivansuper.jasmin.jabber.calls.IcqRelay;
import ru.ivansuper.jasmin.resources;
import ru.ivansuper.jasmin.utilities;

// Based on QipIM by Symnok - https://github.com/Symnok/QipIM-Android (GPL-3.0-only)
/**
 * Voice calls of one ICQ profile, as Jimm.Online and QipIM make them: the call signals are channel-2 rendezvous
 * messages with the "JimmVoiceCalls01" capability; a long signal goes in parts.
 */
public final class IcqVoice {
    private static final String TAG = "jasmin/call";
    /** "JimmVoiceCalls01" */
    public static final String CAPABILITY = "4A696D6D566F69636543616C6C733031";
    /** At most this much of a signal per message: kicq.ru drops the connection of a client that sends 1800. */
    private static final int PART = 700;
    /** Jimm.Online passes an offer cut in parts to nobody, so there it goes whole, as from its own client. */
    private static final int PART_JIMM = 1800;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ICQProfile profile;
    private final IcqCalls calls;
    /** Parts waiting for the rest: sender and signal id -> parts by index (reading thread only). */
    private final Map<String, byte[][]> parts = new HashMap<>();

    IcqVoice(ICQProfile p) {
        profile = p;
        calls = !CallsEdition.available() ? null : new IcqCalls(new IcqCalls.Link() {
            @Override
            public String account() {
                return CallPeers.icqAccount(profile);
            }

            @Override
            public boolean isOnline() {
                return profile.connected;
            }

            @Override
            public boolean inList(String uin) {
                return known(uin);
            }

            @Override
            public boolean send(String to, String json) {
                return IcqVoice.this.send(to, json);
            }
        });
    }

    /** A contact of ours that is not blocked. */
    private boolean known(String uin) {
        ICQContact c = profile.contactlist.getContactByUIN(uin);
        return c != null && c.added && !ContactMarks.blocked(profile, uin);
    }

    // ------------------------------------------------------------------ who can be called

    private static SharedPreferences memory() {
        return resources.ctx.getSharedPreferences("icq_voice", Context.MODE_PRIVATE);
    }

    /** A contact came online: whether its client takes calls is kept, so it can be called while it looks offline. */
    void online(ICQContact c) {
        if (calls == null) {
            return;
        }
        String key = profile.ID + " " + c.ID;
        boolean can = c.capabilities.list.contains(CAPABILITY);
        if (can != memory().getBoolean(key, false)) {
            SharedPreferences.Editor e = memory().edit();
            if (can) {
                e.putBoolean(key, true);
            } else {
                e.remove(key);
            }
            e.commit();
        }
    }

    /** Whether the contact has a call button. */
    public boolean canCall(ICQContact c) {
        return calls != null && c.added && IcqRelay.enabled() && memory().getBoolean(profile.ID + " " + c.ID, false);
    }

    public boolean call(String uin) {
        return calls != null && IcqRelay.enabled() && calls.call(uin) != null;
    }

    void disconnected() {
        if (calls != null) {
            calls.onOffline();
        }
    }

    // ------------------------------------------------------------------ signals

    private boolean send(final String to, String json) {
        if (!profile.connected) {
            return false;
        }
        byte[] data;
        try {
            data = json.getBytes("UTF-8");
        } catch (UnsupportedEncodingException e) {
            return false;
        }
        int size = profile.network.network == OscarNetwork.JIMM ? PART_JIMM : PART;
        int total = (data.length + size - 1) / size;
        if (total < 1 || total > 255) {
            return false;
        }
        int id = RANDOM.nextInt();
        Log.i(TAG, "ICQ call signal: " + data.length + " bytes in " + total + " parts");
        for (int i = 0; i < total; i++) {
            byte[] chunk = ByteBuffer.normalizeBytes(data, i * size, Math.min(size, data.length - i * size));
            final ByteBuffer body = message(to, id, i, total, chunk);
            // not all at once (rate limits); on the main thread, as everything the user sends, so the numbering holds
            profile.svc.runOnUi(new Runnable() {
                @Override
                public void run() {
                    if (profile.connected) {
                        profile.userSend(FLAP.createFlap((byte) 2, profile.sequence, SNAC.createSnac(4, 6, 0, 6, body)));
                    }
                }
            }, i * 150L);
        }
        return true;
    }

    private static ByteBuffer message(String to, int id, int index, int total, byte[] chunk) {
        ByteBuffer cookie = new ByteBuffer(8);
        cookie.writeDWord(id + index);
        cookie.writeDWord(3);
        ByteBuffer step = new ByteBuffer(2);
        step.writeWord(1);
        ByteBuffer part = new ByteBuffer(7 + chunk.length);
        part.writeByte((byte) 'C');
        part.writeDWord(id);
        part.writeByte((byte) index);
        part.writeByte((byte) total);
        part.write(chunk);
        ByteBuffer rv = new ByteBuffer(64 + chunk.length);
        rv.writeWord(0); // request
        rv.write(cookie.getBytes());
        rv.write(utilities.hexStringToBytesArray(CAPABILITY));
        rv.writeIcqTLV(step, 0x0A);
        rv.writeIcqTLV(part, 0x2711);
        ByteBuffer out = new ByteBuffer(512 + chunk.length);
        out.write(cookie.getBytes());
        out.writeWord(2);
        out.writeByte((byte) to.length());
        out.writeStringAscii(to);
        out.writeIcqTLV(rv, 5);
        return out;
    }

    /** A part of a call signal (reading thread). */
    void received(String from, byte[] p) {
        Log.i(TAG, "ICQ call signal part from " + from + ": " + p.length + " bytes"
                + (p.length < 7 ? "" : ", " + (char) p[0] + " part " + (p[5] & 0xff) + " of " + (p[6] & 0xff)));
        if (calls == null || !IcqRelay.enabled() || p.length < 7 || p[0] != 'C' || !known(from)) {
            return;
        }
        int index = p[5] & 0xff, total = p[6] & 0xff;
        if (index >= total) {
            return;
        }
        byte[] whole = ByteBuffer.normalizeBytes(p, 7, p.length - 7);
        if (total > 1) {
            String key = from + "/" + utilities.convertToHex(ByteBuffer.normalizeBytes(p, 1, 4));
            byte[][] have = parts.get(key);
            if (have == null || have.length != total) {
                if (parts.size() > 20) {
                    parts.clear(); // signals that never became whole
                }
                have = new byte[total][];
                parts.put(key, have);
            }
            have[index] = whole;
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            for (byte[] b : have) {
                if (b == null) {
                    return;
                }
                all.write(b, 0, b.length);
            }
            parts.remove(key);
            whole = all.toByteArray();
        }
        try {
            calls.onSignal(from, new String(whole, "UTF-8"));
        } catch (UnsupportedEncodingException ignored) {
        }
    }
}
