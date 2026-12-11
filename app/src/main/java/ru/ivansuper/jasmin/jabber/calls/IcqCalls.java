/*
 * QipIM - voice calls
 * Copyright (C) 2026 Symnok
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * This file is part of QipIM: https://github.com/Symnok/QipIM-Android
 * Based on QipIM by Symnok - https://github.com/Symnok/QipIM-Android (changed for JasmineNG, 2026)
 *
 * This program is free software: you can redistribute it and/or modify it under the terms of the
 * GNU General Public License version 3 as published by the Free Software Foundation, with the
 * additional terms in the LICENSE file (GPLv3 section 7): any copy or modified version must keep
 * the attribution "Based on QipIM by Symnok - https://github.com/Symnok/QipIM-Android" in its
 * About screen and README, and must use its own name and application ID.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details: COPYING, or
 * https://www.gnu.org/licenses/gpl-3.0.html
 */
package ru.ivansuper.jasmin.jabber.calls;

import android.util.Log;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Build 160: one-to-one ICQ voice calls of one OSCAR session, in Jimm.Online's format so QipIM and Jimm can call each
 * other: small JSON signals ({"t": "offer" | "answer" | "ringing" | "decline" | "busy" | "hangup" | "candidate",
 * "id": 16 hex digits, "sdp": ...}) carried by channel-2 rendezvous messages with the "JimmVoiceCalls01" capability
 * (icq.IcqVoice splits and joins them). The offer and the answer carry the whole description with every address
 * (no trickling), so a call needs one message each way. The sound is WebRTC, as for Jabber calls; the STUN/TURN
 * servers are those of the user's Jabber profiles and settings (an ICQ server has none).
 */
public final class IcqCalls implements CallEngine {
    private static final String TAG = "jasmin/call";
    private static final int RING_SECONDS = 60, SETUP_SECONDS = 30, GATHER_SECONDS = 5;
    /** b162: the description goes out this long after the last address was found (or at GATHER_SECONDS). */
    private static final int QUIET_MS = 1200, MIN_WAIT_MS = 2500;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** What the calls need from their ICQ session. */
    public interface Link {
        /** The account as the call screens know it: "icq:" and the number. */
        String account();

        boolean isOnline();

        /** Calls are taken from contacts in the list only. */
        boolean inList(String uin);

        /** Sends one signal (JSON) to a contact; false when it could not go out. */
        boolean send(String to, String json);
    }

    final Link link;
    private final Map<String, Calls.Call> calls = new HashMap<>(); // call id -> call (call thread only)
    private ScheduledExecutorService thread;

    public IcqCalls(Link link) {
        this.link = link;
    }

    private synchronized ScheduledExecutorService thread() {
        if (thread == null) {
            thread = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "ICQ calls " + link.account());
                t.setDaemon(true);
                return t;
            });
        }
        return thread;
    }

    @Override
    public void post(Runnable r) {
        thread().execute(() -> {
            try {
                r.run();
            } catch (RuntimeException e) {
                Log.w(TAG, "ICQ call step failed: " + e, e);
            }
        });
    }

    private void later(Calls.Call c, int seconds, Runnable r) {
        final int t = ++c.timer;
        thread().schedule(() -> post(() -> {
            if (c.timer == t && !c.ended()) {
                r.run();
            }
        }), seconds, TimeUnit.SECONDS);
    }

    private void set(Calls.Call c, int state) {
        if (c.ended() || c.state == state) {
            return;
        }
        c.state = state;
        Calls.uiChanged(c);
    }

    private void end(Calls.Call c, String why) {
        if (c.ended()) {
            return;
        }
        Log.i(TAG, "ICQ call " + c.sid + " with " + c.peer + " ended: " + why);
        c.timer++;
        c.state = Calls.ENDED;
        c.endReason = why;
        if (c.media != null) {
            c.media.close();
            c.media = null;
        }
        calls.remove(c.sid);
        Calls.release(c);
        Calls.uiChanged(c);
    }

    private void signal(Calls.Call c, String type, String sdp) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("t", type);
        m.put("id", c.sid);
        if (sdp != null) {
            m.put("sdp", sdp);
        }
        Log.i(TAG, "ICQ call signal to " + c.peer + ": " + type + (sdp == null ? "" : " (with description)"));
        if (!link.send(c.peer, toJson(m))) {
            Log.w(TAG, "ICQ call " + c.sid + ": " + type + " not sent");
        }
    }

    // ------------------------------------------------------------------ starting a call (any thread)

    /** Calls a contact; null when another call runs, the media is missing or we are offline. */
    public Calls.Call call(String peer) {
        if (!link.isOnline() || Calls.mediaFactory == null) {
            return null;
        }
        byte[] r = new byte[8];
        RANDOM.nextBytes(r);
        final Calls.Call c = new Calls.Call(this, "icq", link.account(), hex(r), peer, true);
        if (!Calls.claim(c)) {
            return null;
        }
        c.state = Calls.OUT_CALLING;
        post(() -> {
            calls.put(c.sid, c);
            Log.i(TAG, "ICQ: calling " + c.peer + " (" + c.sid + ")");
            Calls.uiChanged(c);
            // the offer goes out once its addresses are found (sendDescription)
            startMedia(c, () -> c.media.createOffer());
            later(c, RING_SECONDS, () -> {
                if (c.state == Calls.OUT_CALLING || c.state == Calls.OUT_RINGING) {
                    signal(c, "hangup", null);
                    end(c, "No answer");
                }
            });
        });
        return c;
    }

    // ------------------------------------------------------------------ signals (reading thread)

    /** A whole signal from a contact (IcqVoice joined its parts). */
    public void onSignal(String from, String json) {
        // b166: every signal as it came (the description shortened), to learn what Jimm.Online sends
        Log.i(TAG, "ICQ call signal from " + from + ": " + json.replaceAll("\"sdp\"\\s*:\\s*\"(v=0[^\"]{0,40})[^\"]*\"", "\"sdp\":\"$1...\""));
        final Map<String, String> m = parseJson(json);
        if (m == null) {
            Log.w(TAG, "ICQ call signal from " + from + " not understood");
            return;
        }
        post(() -> handle(from, m));
    }

    private void handle(String from, Map<String, String> m) {
        String t = str(m, "t"), id = str(m, "id");
        Calls.Call c = calls.get(id);
        Log.i(TAG, "ICQ call signal " + t + " " + id + " from " + from);
        if (c != null && !c.peer.equals(from)) {
            return; // only the other side of the call may change it
        }
        switch (t) {
            case "offer": {
                if (c != null || str(m, "sdp").length() == 0) {
                    return;
                }
                if (Calls.mediaFactory == null || !link.inList(from)) {
                    Log.i(TAG, "ICQ call from " + from + " ignored: not in the contact list");
                    return;
                }
                if (str(m, "sdp").contains("m=video") && !str(m, "sdp").contains("m=audio")) {
                    return;
                }
                final Calls.Call in = new Calls.Call(this, "icq", link.account(), id, from, false);
                in.state = Calls.IN_RINGING;
                in.remoteSdp = str(m, "sdp");
                if (!Calls.claim(in)) {
                    signal(in, "busy", null);
                    Calls.uiMissed(link.account(), from, "busy");
                    return;
                }
                calls.put(id, in);
                signal(in, "ringing", null);
                IcqRelay.prepare(link.account()); // while the phone rings, so that answering is quick
                Calls.uiChanged(in);
                later(in, RING_SECONDS, () -> {
                    if (in.state == Calls.IN_RINGING) {
                        signal(in, "hangup", null);
                        end(in, "Missed");
                        Calls.uiMissed(in.account, in.peer, "no answer");
                    }
                });
                return;
            }
            case "ringing":
                if (c != null && c.outgoing && c.state == Calls.OUT_CALLING) {
                    set(c, Calls.OUT_RINGING);
                }
                return;
            case "answer": {
                if (c == null || !c.outgoing || !(c.state == Calls.OUT_CALLING || c.state == Calls.OUT_RINGING) || c.media == null) {
                    return;
                }
                set(c, Calls.CONNECTING);
                c.media.setRemoteAnswer(str(m, "sdp"));
                remoteIsSet(c);
                later(c, SETUP_SECONDS, () -> {
                    if (c.state == Calls.CONNECTING) {
                        signal(c, "hangup", null);
                        end(c, c.noRelay ? "No relay" : "Could not connect");
                    }
                });
                return;
            }
            case "candidate": {
                if (c == null) {
                    return;
                }
                String cand = str(m, "candidate").length() > 0 ? str(m, "candidate") : str(m, "c");
                String mid = str(m, "sdpMid").length() > 0 ? str(m, "sdpMid") : str(m, "mid").length() > 0 ? str(m, "mid") : "0";
                int idx = num(m, "sdpMLineIndex", num(m, "idx", 0));
                if (cand.length() == 0) {
                    return;
                }
                if (c.remoteSet && c.media != null) {
                    c.media.addRemoteCandidate(mid, idx, cand);
                } else {
                    c.inCandidates.add(new String[]{mid, String.valueOf(idx), cand});
                }
                return;
            }
            case "decline":
            case "busy":
            case "hangup":
            case "cancel":
            case "timeout": {
                if (c == null) {
                    return;
                }
                boolean ringing = c.state == Calls.IN_RINGING;
                end(c, t.equals("busy") ? "Busy" : t.equals("decline") ? (c.outgoing ? "Declined" : "Ended")
                        : c.outgoing && c.connectedAt == 0 && !t.equals("hangup") ? "No answer"
                        : c.state == Calls.ACTIVE || c.state == Calls.RECONNECTING ? "Ended" : "Cancelled");
                if (ringing) {
                    Calls.uiMissed(c.account, c.peer, "cancelled");
                }
                return;
            }
            default: // something newer: nothing to do
        }
    }

    private void remoteIsSet(Calls.Call c) {
        c.remoteSet = true;
        for (String[] k : c.inCandidates) {
            c.media.addRemoteCandidate(k[0], Integer.parseInt(k[1]), k[2]);
        }
        c.inCandidates.clear();
    }

    // ------------------------------------------------------------------ the user's actions (call thread)

    @Override
    public void doAccept(Calls.Call c) {
        if (c.ended() || c.outgoing || c.state != Calls.IN_RINGING) {
            return;
        }
        set(c, Calls.CONNECTING);
        // b165: Jimm.Online has an "accept" signal (its app names it next to offer/answer); a Jimm caller may wait for
        // it before it plays our sound (164: Jimm heard nothing although our packets flowed). Sent at once, the
        // answer with the description follows when its addresses are found.
        signal(c, "accept", null);
        startMedia(c, () -> {
            c.media.setRemoteOffer(c.remoteSdp); // our answer goes out once its addresses are found
            remoteIsSet(c);
        });
        later(c, SETUP_SECONDS, () -> {
            if (c.state == Calls.CONNECTING) {
                signal(c, "hangup", null);
                end(c, c.noRelay ? "No relay" : "Could not connect");
            }
        });
    }

    @Override
    public void doDecline(Calls.Call c, String reason) {
        if (c.ended() || c.outgoing || c.state != Calls.IN_RINGING) {
            return;
        }
        signal(c, "decline", null);
        end(c, "Declined");
    }

    @Override
    public void doHangup(Calls.Call c) {
        if (c.ended()) {
            return;
        }
        if (c.state == Calls.IN_RINGING) {
            doDecline(c, "decline");
            return;
        }
        signal(c, "hangup", null);
        end(c, c.state == Calls.OUT_CALLING || c.state == Calls.OUT_RINGING ? "Cancelled" : "Ended");
    }

    @Override
    public void doMute(Calls.Call c, boolean m) {
        c.muted = m;
        if (c.media != null) {
            c.media.setMuted(m);
        }
        Calls.uiChanged(c);
    }

    // ------------------------------------------------------------------ media

    /** Finds the STUN/TURN servers (may take some seconds), then makes the media and goes on with {@code then}. */
    private void startMedia(Calls.Call c, Runnable then) {
        Calls.MediaFactory f = Calls.mediaFactory;
        if (f == null) {
            signal(c, "hangup", null);
            end(c, "Calls are not available");
            return;
        }
        Thread t = new Thread(() -> {
            List<String[]> ice = IcqRelay.servers(link.account());
            post(() -> {
                if (!c.ended()) {
                    c.noRelay = !Calls.hasTurn(ice);
                    createMedia(f, c, ice);
                    then.run();
                }
            });
        }, "ICQ call relay");
        t.setDaemon(true);
        t.start();
    }

    private void createMedia(Calls.MediaFactory f, Calls.Call c, List<String[]> ice) {
        c.media = f.create();
        c.media.setTrickle(false);
        c.media.setMuted(c.muted);
        c.media.start(ice, new Calls.Media.Events() {
            @Override
            public void onLocalSdp(String sdp) {
                post(() -> {
                    // the description is there; its addresses follow. b162: WebRTC may report "gathering complete"
                    // before it found any (161 sent offers with none), so the description goes out once the addresses
                    // stopped coming (a relay one is usually last), and at the latest after GATHER_SECONDS
                    c.gatherStart = System.currentTimeMillis();
                    thread().schedule(() -> post(() -> sendDescription(c)), GATHER_SECONDS, TimeUnit.SECONDS);
                });
            }

            @Override
            public void onLocalCandidate(String mid, int index, String candidate) {
                post(() -> {
                    c.lastCandidate = System.currentTimeMillis();
                    c.candidates++;
                    if (Calls.kind(candidate).startsWith("relay")) {
                        c.haveRelay = true;
                    }
                    thread().schedule(() -> post(() -> maybeSend(c)), QUIET_MS, TimeUnit.MILLISECONDS);
                });
            }

            @Override
            public void onGatheringDone() {
                post(() -> {
                    c.gatheringDone = true;
                    maybeSend(c);
                });
            }

            @Override
            public void onConnected() {
                post(() -> {
                    if (c.ended()) {
                        return;
                    }
                    if (c.connectedAt == 0) {
                        c.connectedAt = System.currentTimeMillis();
                    }
                    c.timer++;
                    set(c, Calls.ACTIVE);
                });
            }

            @Override
            public void onDisconnected() {
                post(() -> {
                    if (c.state == Calls.ACTIVE) {
                        set(c, Calls.RECONNECTING);
                    }
                });
            }

            @Override
            public void onFailed(String why) {
                post(() -> {
                    if (!c.ended()) {
                        Log.w(TAG, "ICQ call " + c.sid + " media failed: " + why);
                        signal(c, "hangup", null);
                        end(c, c.noRelay ? "No relay" : "Connection failed");
                    }
                });
            }

            @Override
            public void onRoute(String route) {
                post(() -> {
                    if (!c.ended() && !route.equals(c.route)) {
                        Log.i(TAG, "ICQ call " + c.sid + " runs " + route);
                        c.route = route;
                        Calls.uiChanged(c);
                    }
                });
            }
        });
    }

    /** b162: sends our description once the addresses have stopped coming. */
    private void maybeSend(Calls.Call c) {
        if (c.candidates == 0) {
            return; // nothing found yet: an early "complete" or a slow network
        }
        long now = System.currentTimeMillis();
        boolean quiet = now - c.lastCandidate >= QUIET_MS - 50;
        boolean enough = c.haveRelay || c.gatheringDone && now - c.gatherStart >= MIN_WAIT_MS || now - c.gatherStart >= MIN_WAIT_MS * 2;
        if (quiet && enough) {
            sendDescription(c);
        }
    }

    /** Our offer or answer with every address found so far (once). */
    private void sendDescription(Calls.Call c) {
        if (c.ended() || c.answerSent || c.media == null) {
            return;
        }
        String sdp = c.media.localSdp();
        if (sdp == null || sdp.length() == 0) {
            return;
        }
        c.answerSent = true;
        int n = 0;
        for (String line : sdp.split("\r?\n")) {
            if (line.startsWith("a=candidate:")) {
                n++;
            }
        }
        Log.i(TAG, "ICQ call " + c.sid + ": " + (c.outgoing ? "offer" : "answer") + " sent with " + n + " addresses");
        signal(c, c.outgoing ? "offer" : "answer", sdp);
    }

    /** The session went offline: its calls end (nothing can be sent). */
    public void onOffline() {
        post(() -> {
            for (Calls.Call c : new ArrayList<>(calls.values())) {
                end(c, "Disconnected");
            }
        });
    }

    // ------------------------------------------------------------------ a little JSON (flat objects of strings and numbers)

    static String toJson(Map<String, String> m) {
        StringBuilder b = new StringBuilder("{");
        for (Map.Entry<String, String> e : m.entrySet()) {
            if (b.length() > 1) {
                b.append(',');
            }
            quote(b, e.getKey());
            b.append(':');
            quote(b, e.getValue());
        }
        return b.append('}').toString();
    }

    private static void quote(StringBuilder b, String s) {
        b.append('"');
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (ch < 0x20) {
                        b.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) ch));
                    } else {
                        b.append(ch);
                    }
            }
        }
        b.append('"');
    }

    /** A flat JSON object: strings, numbers, true/false/null as text; nested objects and arrays are skipped. Null when broken. */
    static Map<String, String> parseJson(String s) {
        Map<String, String> m = new HashMap<>();
        int[] p = {0};
        try {
            ws(s, p);
            if (s.charAt(p[0]++) != '{') {
                return null;
            }
            ws(s, p);
            if (s.charAt(p[0]) == '}') {
                return m;
            }
            for (;;) {
                ws(s, p);
                String k = string(s, p);
                ws(s, p);
                if (s.charAt(p[0]++) != ':') {
                    return null;
                }
                ws(s, p);
                String v = value(s, p);
                if (v != null) {
                    m.put(k, v);
                }
                ws(s, p);
                char ch = s.charAt(p[0]++);
                if (ch == '}') {
                    return m;
                }
                if (ch != ',') {
                    return null;
                }
            }
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void ws(String s, int[] p) {
        while (p[0] < s.length() && Character.isWhitespace(s.charAt(p[0]))) {
            p[0]++;
        }
    }

    private static String value(String s, int[] p) {
        char ch = s.charAt(p[0]);
        if (ch == '"') {
            return string(s, p);
        }
        if (ch == '{' || ch == '[') { // skipped whole, strings inside included
            int depth = 0;
            do {
                char k = s.charAt(p[0]);
                if (k == '"') {
                    string(s, p);
                    continue;
                }
                if (k == '{' || k == '[') {
                    depth++;
                } else if (k == '}' || k == ']') {
                    depth--;
                }
                p[0]++;
            } while (depth > 0);
            return null;
        }
        int a = p[0];
        while (p[0] < s.length() && ",}] \t\r\n".indexOf(s.charAt(p[0])) < 0) {
            p[0]++;
        }
        return s.substring(a, p[0]);
    }

    private static String string(String s, int[] p) {
        if (s.charAt(p[0]++) != '"') {
            throw new IllegalArgumentException("string expected");
        }
        StringBuilder b = new StringBuilder();
        for (;;) {
            char ch = s.charAt(p[0]++);
            if (ch == '"') {
                return b.toString();
            }
            if (ch != '\\') {
                b.append(ch);
                continue;
            }
            char e = s.charAt(p[0]++);
            switch (e) {
                case 'n': b.append('\n'); break;
                case 'r': b.append('\r'); break;
                case 't': b.append('\t'); break;
                case 'b': b.append('\b'); break;
                case 'f': b.append('\f'); break;
                case 'u':
                    b.append((char) Integer.parseInt(s.substring(p[0], p[0] + 4), 16));
                    p[0] += 4;
                    break;
                default: b.append(e); // " \ /
            }
        }
    }

    private static String hex(byte[] d) {
        StringBuilder b = new StringBuilder();
        for (byte x : d) {
            b.append(String.format(java.util.Locale.ROOT, "%02x", x & 0xff));
        }
        return b.toString();
    }

    private static String str(Map<String, String> m, String k) {
        String v = m.get(k);
        return v == null ? "" : v;
    }

    private static int num(Map<String, String> m, String k, int dflt) {
        try {
            return m.containsKey(k) ? Integer.parseInt(m.get(k).trim()) : dflt;
        } catch (NumberFormatException e) {
            return dflt;
        }
    }
}
