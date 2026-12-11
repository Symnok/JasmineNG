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

import ru.ivansuper.jasmin.jabber.omemo.XmlStream;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Build 155: one-to-one Jabber voice calls of one XMPP session, the way Conversations, Dino and Monal make them:
 * the call is proposed, rung and answered with Jingle Message Initiation (XEP-0353), then set up with Jingle
 * (XEP-0166/0167, ICE-UDP, DTLS-SRTP) and its network addresses trickled with transport-info. STUN/TURN servers come
 * from the user's own server (XEP-0215). Audio only; one call at a time in the whole app.
 *
 * <p>All state changes run on the session's call thread; the media (WebRTC on the phone, a fake one in the desktop
 * test) and the screens plug in through {@link #mediaFactory} and {@link #ui}.
 */
public final class Calls implements CallEngine {
    private static final String TAG = "jasmin/call";

    public static final int OUT_CALLING = 1, OUT_RINGING = 2, IN_RINGING = 3, CONNECTING = 4, ACTIVE = 5, RECONNECTING = 6, ENDED = 7;
    private static final int RING_SECONDS = 60, SETUP_SECONDS = 30, OLD_PROPOSE_SECONDS = 60;

    // ------------------------------------------------------------------ plug-ins

    /** One call's media: WebRTC. Results come back through {@link Events} (any thread). */
    public interface Media {
        /** iceServers: {url, username, password}. */
        void start(List<String[]> iceServers, Events events);

        /** Makes our offer: {@link Events#onLocalSdp}. */
        void createOffer();

        /** The other side's offer: our answer follows through {@link Events#onLocalSdp}. */
        void setRemoteOffer(String sdp);

        void setRemoteAnswer(String sdp);

        void addRemoteCandidate(String mid, int index, String candidate);

        void setMuted(boolean muted);

        void close();

        /** b160: false = gather all addresses once (ICQ calls send one complete description); before start. */
        void setTrickle(boolean trickle);

        /** b160: our description as it is now, with the addresses found so far (null before there is one). */
        String localSdp();

        /** b171: only relay (TURN) addresses: the other side never sees ours (Hide my IP address). Before start. */
        default void setRelayOnly(boolean relayOnly) {
        }

        interface Events {
            void onLocalSdp(String sdp);

            void onLocalCandidate(String mid, int index, String candidate);

            void onConnected();

            void onDisconnected();

            void onFailed(String why);

            /** b156: how the connected call runs: "direct" or "relay" (a TURN server carries it). */
            void onRoute(String route);

            /** b160: all our addresses are found ({@link Media#localSdp} now has them all). */
            void onGatheringDone();
        }
    }

    public interface MediaFactory {
        Media create();
    }

    /** The call screen, ringing and notifications (main app); any thread. */
    public interface Ui {
        void onCallChanged(Call c);

        /** A call we did not answer (or could not: busy, video). */
        void onMissedCall(String account, String peer, String why, long when);
    }

    public static volatile MediaFactory mediaFactory;
    public static volatile Ui ui;

    /** b156: STUN/TURN servers added to the Jabber server's own (the user's settings); {url, username, password}. */
    public interface IceExtras {
        List<String[]> extras(List<String[]> fromServer);
    }

    public static volatile IceExtras iceExtras;

    /** What the call code needs from its XMPP session. */
    public interface Link {
        String bare();

        String fullJid();

        boolean inRoster(String bareJid);

        XmlStream.Node iqWait(String type, String to, String body, long timeoutMs);

        void send(String stanza);

        boolean isOnline();
    }

    // ------------------------------------------------------------------ a call

    public static final class Call {
        public final String sid, account, peer;
        public final boolean outgoing;
        public volatile String peerFull = "";
        public volatile int state;
        public volatile String endReason = "";
        public volatile long connectedAt;
        public volatile boolean muted;
        /** b156: "direct", "relay" or "" (not connected yet). */
        public volatile String route = "";
        final CallEngine owner;
        /** b160: "jabber" or "icq". */
        public final String network;
        Media media;
        boolean viaJmi = true;          // proposed with XEP-0353 (else a bare Jingle session-initiate)
        XmlStream.Node pendingOffer;     // a session-initiate that came before we answered
        boolean sessionSent;             // our session-initiate / session-accept went out
        boolean sessionStarted;          // a Jingle session exists (initiate sent or received)
        boolean remoteSet;
        Jingle.Description local, remote;
        final List<String[]> outCandidates = new ArrayList<>(); // ours, before the session message went out
        final List<String[]> inCandidates = new ArrayList<>();  // theirs, before their description was set
        int timer;
        String remoteSdp = "";      // b160 ICQ: the offer that came with the call
        boolean answerSent;         // b160 ICQ: our complete description went out
        long gatherStart, lastCandidate; // b162 ICQ: when the addresses started and last came
        int candidates;                  // b162 ICQ: how many were found
        boolean haveRelay, gatheringDone;
        boolean noRelay;                 // ICQ: no TURN server was found for it

        Call(CallEngine owner, String network, String account, String sid, String peer, boolean outgoing) {
            this.owner = owner;
            this.network = network;
            this.sid = sid;
            this.account = account;
            this.peer = peer;
            this.outgoing = outgoing;
        }

        public boolean ended() {
            return state == ENDED;
        }

        /** Answers a ringing call (the microphone permission must be granted first). */
        public void accept() {
            owner.post(() -> owner.doAccept(this));
        }

        /** Declines a ringing call. */
        public void decline() {
            owner.post(() -> owner.doDecline(this, "decline"));
        }

        /** Ends the call in any state. */
        public void hangup() {
            owner.post(() -> owner.doHangup(this));
        }

        public void setMuted(boolean m) {
            owner.post(() -> owner.doMute(this, m));
        }
    }

    /** One call in the whole app; the desktop test (two accounts in one process calling each other) turns it off. */
    static volatile boolean oneCallPerApp = true;
    private static final Map<String, Call> running = new HashMap<>(); // "" (or the account) -> its call

    /** The call now ringing or running (null = none). */
    public static synchronized Call current() {
        for (Call c : running.values()) {
            return c;
        }
        return null;
    }

    private static String slot(Call c) {
        return oneCallPerApp ? "" : c.account;
    }

    static synchronized boolean claim(Call c) {
        Call now = running.get(slot(c));
        if (now != null && !now.ended()) {
            return false;
        }
        running.put(slot(c), c);
        return true;
    }

    static synchronized void release(Call c) {
        if (running.get(slot(c)) == c) {
            running.remove(slot(c));
        }
    }

    // ------------------------------------------------------------------ the session's calls

    final Link link;
    private final Map<String, Call> calls = new HashMap<>(); // sid -> call (call thread only)
    private ScheduledExecutorService thread;

    /** b157: every session's calls, so a call can borrow the TURN server of another Jabber profile. */
    private static final java.util.Set<Calls> all = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<Calls, Boolean>());

    public Calls(Link link) {
        this.link = link;
        synchronized (all) {
            all.add(this);
        }
    }

    private synchronized ScheduledExecutorService thread() {
        if (thread == null) {
            thread = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "Calls " + link.bare());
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
                Log.w(TAG, "call step failed: " + e, e);
            }
        });
    }

    private void later(Call c, int seconds, Runnable r) {
        final int t = ++c.timer;
        thread().schedule(() -> post(() -> {
            if (c.timer == t && !c.ended()) {
                r.run();
            }
        }), seconds, TimeUnit.SECONDS);
    }

    private void changed(Call c) {
        uiChanged(c);
    }

    private void missed(String peer, String why) {
        uiMissed(link.bare(), peer, why);
    }

    /** b160: shared with the ICQ calls. */
    static void uiChanged(Call c) {
        Ui u = ui;
        if (u != null) {
            u.onCallChanged(c);
        }
    }

    static void uiMissed(String account, String peer, String why) {
        Ui u = ui;
        Log.i(TAG, "missed call from " + peer + " (" + why + ")");
        if (u != null) {
            u.onMissedCall(account, peer, why, System.currentTimeMillis());
        }
    }

    @Override
    public void doMute(Call c, boolean m) {
        c.muted = m;
        if (c.media != null) {
            c.media.setMuted(m);
        }
        changed(c);
    }

    private void end(Call c, String why) {
        if (c.ended()) {
            return;
        }
        Log.i(TAG, "call " + c.sid + " with " + c.peer + " ended: " + why);
        c.timer++;
        c.state = ENDED;
        c.endReason = why;
        if (c.media != null) {
            c.media.close();
            c.media = null;
        }
        calls.remove(c.sid);
        release(c);
        changed(c);
    }

    private void set(Call c, int state) {
        if (c.ended() || c.state == state) {
            return;
        }
        c.state = state;
        changed(c);
    }

    // ------------------------------------------------------------------ starting a call (any thread)

    /**
     * Calls a contact (all its devices ring).
     *
     * @return the call, or null when another call is running, the media is missing or we are offline
     */
    public Call call(String peerBare) {
        if (!link.isOnline() || mediaFactory == null) {
            return null;
        }
        final Call c = new Call(this, "jabber", link.bare(), Jingle.randomId(16), XmlStream.bareJid(peerBare), true);
        if (!claim(c)) {
            return null;
        }
        c.state = OUT_CALLING;
        post(() -> {
            calls.put(c.sid, c);
            Log.i(TAG, "calling " + c.peer + " (" + c.sid + ")");
            link.send(jmi(c.peer, "propose", c.sid, "<description xmlns='" + Jingle.NS_RTP + "' media='audio'/>"));
            changed(c);
            later(c, RING_SECONDS, () -> {
                if (c.state == OUT_CALLING || c.state == OUT_RINGING) {
                    link.send(jmi(c.peer, "retract", c.sid, ""));
                    end(c, "No answer");
                }
            });
        });
        return c;
    }

    // ------------------------------------------------------------------ JMI messages (reading thread)

    private static String jmi(String to, String what, String sid, String inner) {
        return "<message to='" + XmlStream.escape(to) + "' type='chat' id='jm-" + Jingle.randomId(8) + "'><" + what + " xmlns='" + Jingle.NS_JMI
                + "' id='" + XmlStream.escape(sid) + "'" + (inner.length() == 0 ? "/>" : ">" + inner + "</" + what + ">")
                + "<store xmlns='urn:xmpp:hints'/></message>";
    }

    /**
     * A message that may carry a call proposal or its answers. {@code sentByUs}: a carbon of a message our other
     * device sent. True when it was one (nothing else to do with it).
     */
    public boolean onMessage(XmlStream.Node msg, boolean sentByUs) {
        XmlStream.Node el = null;
        for (XmlStream.Node k : msg.kids) {
            if (k.xmlns.equals(Jingle.NS_JMI)) {
                el = k;
                break;
            }
        }
        if (el == null) {
            return false;
        }
        final String what = el.local(), sid = el.attr("id");
        final String from = msg.attr("from"), to = msg.attr("to");
        if (msg.attr("type").equals("error")) { // our proposal bounced: the contact cannot be reached
            post(() -> {
                Call c = calls.get(sid);
                if (c != null && c.outgoing && (c.state == OUT_CALLING || c.state == OUT_RINGING)) {
                    end(c, "Not reachable");
                }
            });
            return true;
        }
        long delayed = 0;
        XmlStream.Node d = msg.child("delay", "urn:xmpp:delay");
        if (d != null) {
            delayed = XmlStream.parseStamp(d.attr("stamp"));
        }
        final XmlStream.Node node = el;
        final long stamp = delayed;
        post(() -> handleJmi(what, sid, from, to, node, sentByUs, stamp));
        return true;
    }

    private void handleJmi(String what, String sid, String from, String to, XmlStream.Node el, boolean sentByUs, long delayed) {
        String fromBare = XmlStream.bareJid(from);
        boolean own = fromBare.equals(link.bare()) || sentByUs;
        Call c = calls.get(sid);
        Log.i(TAG, "JMI " + what + " " + sid + " from " + from + (sentByUs ? " (our other device, to " + to + ")" : ""));
        switch (what) {
            case "propose": {
                if (own || c != null) {
                    return; // our own proposal from another device, or the same one twice
                }
                boolean audio = false, video = false;
                for (XmlStream.Node k : el.kids) {
                    if (k.local().equals("description") && k.xmlns.equals(Jingle.NS_RTP)) {
                        if (k.attr("media").equals("audio")) {
                            audio = true;
                        } else if (k.attr("media").equals("video")) {
                            video = true;
                        }
                    }
                }
                if (!audio && !video) {
                    return; // not a call (another kind of Jingle session)
                }
                if (!link.inRoster(fromBare)) {
                    Log.i(TAG, "call from " + fromBare + " ignored: not in the contact list");
                    return;
                }
                if (delayed != 0 && System.currentTimeMillis() / 1000 - delayed > OLD_PROPOSE_SECONDS) {
                    missed(fromBare, "while offline");
                    return;
                }
                if (video) {
                    link.send(jmi(from, "reject", sid, "<reason xmlns='" + Jingle.NS + "'><unsupported-applications/>"
                            + "<text>JasmineNG supports voice calls only</text></reason>"));
                    missed(fromBare, "video call");
                    return;
                }
                final Call in = new Call(this, "jabber", link.bare(), sid, fromBare, false);
                in.peerFull = from;
                in.state = IN_RINGING;
                if (!claim(in)) {
                    link.send(jmi(from, "reject", sid, "<reason xmlns='" + Jingle.NS + "'><busy/></reason>"));
                    missed(fromBare, "busy");
                    return;
                }
                calls.put(sid, in);
                link.send(jmi(from, "ringing", sid, ""));
                changed(in);
                later(in, RING_SECONDS, () -> {
                    if (in.state == IN_RINGING) {
                        end(in, "Missed");
                        missed(in.peer, "no answer");
                    }
                });
                return;
            }
            case "retract":
                if (c != null && !c.outgoing && !own) {
                    boolean ringing = c.state == IN_RINGING;
                    end(c, "Cancelled");
                    if (ringing) {
                        missed(c.peer, "cancelled");
                    }
                }
                return;
            case "ringing":
                if (c != null && c.outgoing && !own && c.state == OUT_CALLING) {
                    set(c, OUT_RINGING);
                }
                return;
            case "proceed":
                if (c == null) {
                    return;
                }
                if (own) {
                    if (!c.outgoing && c.state == IN_RINGING) {
                        end(c, "Answered on another device");
                    }
                    return;
                }
                if (c.outgoing && (c.state == OUT_CALLING || c.state == OUT_RINGING)) {
                    c.peerFull = from;
                    set(c, CONNECTING);
                    startMedia(c);
                    if (c.media != null) {
                        c.media.createOffer();
                    }
                    later(c, SETUP_SECONDS, () -> {
                        if (c.state == CONNECTING) {
                            terminate(c, "connectivity-error");
                            end(c, "Could not connect");
                        }
                    });
                }
                return;
            case "accept":
                if (c != null && own && !c.outgoing && c.state == IN_RINGING) {
                    end(c, "Answered on another device");
                }
                return;
            case "reject":
                if (c == null) {
                    return;
                }
                if (own) {
                    if (!c.outgoing && c.state == IN_RINGING) {
                        end(c, "Declined on another device");
                    }
                    return;
                }
                if (c.outgoing) {
                    XmlStream.Node r = el.child("reason");
                    end(c, r != null && r.child("busy") != null ? "Busy" : "Declined");
                } else {
                    end(c, "Ended");
                }
                return;
            default: // "finish" and others: nothing to do
        }
    }

    // ------------------------------------------------------------------ Jingle iqs (reading thread)

    /** A {@code <jingle/>} iq set (we answer it). */
    public void onJingle(XmlStream.Node iq) {
        post(() -> handleJingle(iq));
    }

    private void reply(XmlStream.Node iq) {
        link.send("<iq type='result' to='" + XmlStream.escape(iq.attr("from")) + "' id='" + XmlStream.escape(iq.attr("id")) + "'/>");
    }

    private void replyError(XmlStream.Node iq, String condition, String jingleError) {
        link.send("<iq type='error' to='" + XmlStream.escape(iq.attr("from")) + "' id='" + XmlStream.escape(iq.attr("id"))
                + "'><error type='cancel'><" + condition + " xmlns='urn:ietf:params:xml:ns:xmpp-stanzas'/>"
                + (jingleError == null ? "" : "<" + jingleError + " xmlns='" + Jingle.NS_ERRORS + "'/>") + "</error></iq>");
    }

    private void handleJingle(XmlStream.Node iq) {
        XmlStream.Node j = iq.child("jingle", Jingle.NS);
        if (j == null) {
            return;
        }
        String action = j.attr("action"), sid = j.attr("sid"), from = iq.attr("from");
        Call c = calls.get(sid);
        Log.i(TAG, "Jingle " + action + " " + sid + " from " + from);
        if (c == null) {
            if (!action.equals("session-initiate")) {
                replyError(iq, "item-not-found", "unknown-session");
                return;
            }
            // a session-initiate without a proposal first (Gajim and some others call this way)
            String fromBare = XmlStream.bareJid(from);
            if (!link.inRoster(fromBare)) {
                replyError(iq, "service-unavailable", null);
                return;
            }
            Jingle.Description offer = Jingle.fromJingle(j);
            if (offer == null) {
                reply(iq);
                link.send(terminateIq(from, sid, "unsupported-applications", "JasmineNG supports voice calls only"));
                missed(fromBare, "video call");
                return;
            }
            Call in = new Call(this, "jabber", link.bare(), sid, fromBare, false);
            in.peerFull = from;
            in.viaJmi = false;
            in.pendingOffer = j;
            in.sessionStarted = true;
            in.state = IN_RINGING;
            if (!claim(in)) {
                reply(iq);
                link.send(terminateIq(from, sid, "busy", null));
                missed(fromBare, "busy");
                return;
            }
            calls.put(sid, in);
            reply(iq);
            changed(in);
            later(in, RING_SECONDS, () -> {
                if (in.state == IN_RINGING) {
                    terminate(in, "timeout");
                    end(in, "Missed");
                    missed(in.peer, "no answer");
                }
            });
            return;
        }
        if (!from.equals(c.peerFull)) {
            replyError(iq, "item-not-found", "unknown-session"); // only the device we talk to may change the call
            return;
        }
        switch (action) {
            case "session-initiate": {
                reply(iq);
                if (c.outgoing || c.state != CONNECTING || c.sessionStarted) {
                    return;
                }
                c.sessionStarted = true;
                answer(c, j);
                return;
            }
            case "session-accept": {
                reply(iq);
                if (!c.outgoing || c.remoteSet) {
                    return;
                }
                Jingle.Description d = Jingle.fromJingle(j);
                if (d == null || c.media == null) {
                    terminate(c, "failed-application");
                    end(c, "The other side sent no audio");
                    return;
                }
                c.remote = d;
                c.media.setRemoteAnswer(Jingle.toSdp(d));
                remoteIsSet(c);
                return;
            }
            case "transport-info": {
                reply(iq);
                for (XmlStream.Node content : j.kids) {
                    if (!content.local().equals("content")) {
                        continue;
                    }
                    XmlStream.Node t = content.child("transport", Jingle.NS_ICE);
                    if (t == null) {
                        continue;
                    }
                    String mid = content.attr("name");
                    for (XmlStream.Node cand : t.kids) {
                        if (!cand.local().equals("candidate")) {
                            continue;
                        }
                        String line = Jingle.candidateSdp(cand);
                        if (line == null) {
                            continue;
                        }
                        Log.i(TAG, "their address: " + kind(line));
                        if (c.remoteSet && c.media != null) {
                            c.media.addRemoteCandidate(mid, indexOf(c.remote, mid), line);
                        } else {
                            c.inCandidates.add(new String[]{mid, line});
                        }
                    }
                }
                return;
            }
            case "session-terminate": {
                reply(iq);
                boolean ringing = c.state == IN_RINGING;
                XmlStream.Node r = j.child("reason");
                end(c, reasonText(r, c));
                if (ringing) {
                    missed(c.peer, "cancelled");
                }
                return;
            }
            default: // session-info (ringing, mute), content changes: nothing to do for a voice call
                reply(iq);
        }
    }

    /** b158: "relay udp IPv4 (public)" etc. for the log: the kind of an ICE candidate, without the address itself. */
    public static String kind(String sdpCandidate) {
        String[] f = sdpCandidate.trim().split(" ");
        if (f.length < 8) {
            return "?";
        }
        String ip = f[4], type = f[7];
        String fam = ip.indexOf(':') >= 0 ? "IPv6" : "IPv4";
        boolean priv = ip.startsWith("10.") || ip.startsWith("192.168.") || ip.matches("^172\\.(1[6-9]|2\\d|3[01])\\..*")
                || ip.matches("^100\\.(6[4-9]|[7-9]\\d|1[01]\\d|12[0-7])\\..*") || ip.startsWith("fe80") || ip.startsWith("fd")
                || ip.startsWith("fc") || ip.startsWith("127.") || ip.endsWith(".local");
        return type + " " + f[2].toLowerCase(java.util.Locale.ROOT) + " " + fam + (ip.endsWith(".local") ? " (hidden name)" : priv ? " (private)" : " (public)");
    }

    private static int indexOf(Jingle.Description d, String mid) {
        if (d != null) {
            for (int i = 0; i < d.contents.size(); i++) {
                if (d.contents.get(i).name.equals(mid)) {
                    return i;
                }
            }
        }
        return 0;
    }

    private static String reasonText(XmlStream.Node r, Call c) {
        if (r == null) {
            return "Ended";
        }
        for (XmlStream.Node k : r.kids) {
            switch (k.local()) {
                case "success":
                    return "Ended";
                case "busy":
                    return "Busy";
                case "decline":
                    return "Declined";
                case "cancel":
                    return c.state == ACTIVE ? "Ended" : "Cancelled";
                case "connectivity-error":
                    return "Connection failed";
                case "media-error":
                case "failed-application":
                case "failed-transport":
                case "incompatible-parameters":
                case "unsupported-applications":
                case "unsupported-transports":
                    return "Call failed (" + k.local() + ")";
                case "timeout":
                    return "No answer";
                default:
            }
        }
        return "Ended";
    }

    // ------------------------------------------------------------------ the user's actions (call thread)

    @Override
    public void doAccept(Call c) {
        if (c.ended() || c.outgoing || c.state != IN_RINGING) {
            return;
        }
        set(c, CONNECTING);
        if (c.viaJmi) {
            link.send(jmi(link.bare(), "accept", c.sid, ""));   // our other devices stop ringing
            link.send(jmi(c.peerFull, "proceed", c.sid, ""));
            later(c, SETUP_SECONDS, () -> {
                if (c.state == CONNECTING) {
                    if (c.sessionStarted) {
                        terminate(c, "connectivity-error");
                    } else {
                        link.send(jmi(c.peerFull, "reject", c.sid, ""));
                    }
                    end(c, "Could not connect");
                }
            });
        } else {
            XmlStream.Node offer = c.pendingOffer;
            c.pendingOffer = null;
            answer(c, offer);
            later(c, SETUP_SECONDS, () -> {
                if (c.state == CONNECTING) {
                    terminate(c, "connectivity-error");
                    end(c, "Could not connect");
                }
            });
        }
    }

    @Override
    public void doDecline(Call c, String reason) {
        if (c.ended() || c.outgoing || c.state != IN_RINGING) {
            return;
        }
        if (c.viaJmi) {
            link.send(jmi(c.peerFull, "reject", c.sid, "<reason xmlns='" + Jingle.NS + "'><" + reason + "/></reason>"));
            link.send(jmi(link.bare(), "reject", c.sid, ""));  // our other devices stop ringing
        } else {
            terminate(c, reason);
        }
        end(c, "Declined");
    }

    @Override
    public void doHangup(Call c) {
        if (c.ended()) {
            return;
        }
        switch (c.state) {
            case OUT_CALLING:
            case OUT_RINGING:
                link.send(jmi(c.peer, "retract", c.sid, ""));
                end(c, "Cancelled");
                return;
            case IN_RINGING:
                doDecline(c, "decline");
                return;
            default:
                if (c.sessionStarted) {
                    terminate(c, c.state == ACTIVE || c.state == RECONNECTING ? "success" : "cancel");
                } else if (c.outgoing) {
                    link.send(jmi(c.peer, "retract", c.sid, ""));
                } else {
                    link.send(jmi(c.peerFull, "reject", c.sid, ""));
                }
                end(c, "Ended");
        }
    }

    // ------------------------------------------------------------------ media and the Jingle session

    private void terminate(Call c, String reason) {
        if (c.peerFull.length() > 0 && link.isOnline()) {
            link.send(terminateIq(c.peerFull, c.sid, reason, null));
        }
    }

    private String terminateIq(String to, String sid, String reason, String text) {
        return "<iq type='set' to='" + XmlStream.escape(to) + "' id='jt-" + Jingle.randomId(8) + "'><jingle xmlns='" + Jingle.NS
                + "' action='session-terminate' sid='" + XmlStream.escape(sid) + "'><reason><" + reason + "/>"
                + (text == null ? "" : "<text>" + XmlStream.escape(text) + "</text>") + "</reason></jingle></iq>";
    }

    /**
     * STUN/TURN servers for a call: our server's (XEP-0215); when it has no TURN, those of our other online Jabber
     * profiles' servers (b157: a phone on mobile data cannot be reached without a relay); then the settings'.
     * {url, username, password}. Blocking (call thread).
     */
    private List<String[]> iceServers() {
        return withBorrowed(serversOf(link), this);
    }

    /**
     * b160: {@code own} plus, when it has no TURN server, the TURN servers of an online Jabber profile, then the
     * settings' servers. ICQ calls (no servers from the ICQ server) use it with an empty list. Blocking.
     */
    static List<String[]> withBorrowed(List<String[]> own, Calls self) {
        List<String[]> out = new ArrayList<>(own);
        if (!hasTurn(out)) {
            List<Calls> others;
            synchronized (all) {
                others = new ArrayList<>(all);
            }
            java.util.Set<String> asked = new java.util.HashSet<>();
            if (self != null) {
                asked.add(XmlStream.jidDomain(self.link.bare()));
            }
            for (Calls o : others) {
                if (o == self || !o.link.isOnline() || !asked.add(XmlStream.jidDomain(o.link.bare()))) {
                    continue;
                }
                List<String[]> theirs = serversOf(o.link);
                if (hasTurn(theirs)) {
                    Log.i(TAG, "using the TURN servers of " + o.link.bare());
                    for (String[] s : theirs) {
                        if (!s[0].startsWith("stun:")) {
                            out.add(s);
                        }
                    }
                    break;
                }
            }
        }
        IceExtras x = iceExtras;
        if (x != null) {
            List<String[]> more = x.extras(out);
            if (more != null && !more.isEmpty()) {
                StringBuilder m = new StringBuilder();
                for (String[] s : more) {
                    m.append(' ').append(s[0]);
                }
                Log.i(TAG, "ICE servers from the settings:" + m);
                out.addAll(more);
            }
        }
        return out;
    }

    static boolean hasTurn(List<String[]> l) {
        for (String[] s : l) {
            if (!s[0].startsWith("stun:")) {
                return true;
            }
        }
        return false;
    }

    /** One session's server's STUN/TURN services (XEP-0215, logins asked for when restricted). Blocking. */
    static List<String[]> serversOf(Link link) {
        List<String[]> out = new ArrayList<>();
        String domain = XmlStream.jidDomain(link.bare());
        for (String ns : new String[]{"urn:xmpp:extdisco:2", "urn:xmpp:extdisco:1"}) {
            XmlStream.Node r = link.iqWait("get", domain, "<services xmlns='" + ns + "'/>", 5000);
            if (r == null || !r.attr("type").equals("result")) {
                continue;
            }
            XmlStream.Node s = r.child("services");
            if (s == null) {
                continue;
            }
            for (XmlStream.Node k : s.kids) {
                if (!k.local().equals("service")) {
                    continue;
                }
                String type = k.attr("type"), host = k.attr("host"), port = k.attr("port"), transport = k.attr("transport");
                if (host.length() == 0 || !(type.equals("stun") || type.equals("turn") || type.equals("turns"))) {
                    continue;
                }
                if (host.indexOf(':') >= 0 && !host.startsWith("[")) {
                    host = "[" + host + "]"; // IPv6
                }
                String url = type + ":" + host + (port.length() > 0 ? ":" + port : "");
                if (!type.equals("stun") && transport.length() > 0) {
                    url += "?transport=" + transport;
                }
                String user = k.attr("username"), pass = k.attr("password");
                boolean restricted = k.attr("restricted").equals("1") || k.attr("restricted").equals("true");
                if (!type.equals("stun") && restricted && user.length() == 0) {
                    // b156: a TURN server whose login is given on request (XEP-0215 credentials)
                    String[] cred = credentials(link, ns, k.attr("host"), type, port, domain);
                    if (cred == null) {
                        Log.i(TAG, "no login for " + url);
                        continue;
                    }
                    user = cred[0];
                    pass = cred[1];
                }
                out.add(new String[]{url, user, pass});
            }
            if (!out.isEmpty()) {
                break;
            }
        }
        StringBuilder names = new StringBuilder();
        for (String[] s : out) {
            names.append(' ').append(s[0]).append(s[1] == null || s[1].length() == 0 ? "" : " (with login)");
        }
        Log.i(TAG, "ICE servers from " + domain + ":" + (out.isEmpty() ? " none" : names));
        return out;
    }

    /** XEP-0215 credentials for one restricted service: {username, password}, null when not given. */
    private static String[] credentials(Link link, String ns, String host, String type, String port, String domain) {
        XmlStream.Node r = link.iqWait("get", domain, "<credentials xmlns='" + ns + "'><service host='" + XmlStream.escape(host)
                + "' type='" + XmlStream.escape(type) + "'" + (port.length() > 0 ? " port='" + XmlStream.escape(port) + "'" : "")
                + "/></credentials>", 5000);
        if (r == null || !r.attr("type").equals("result")) {
            return null;
        }
        XmlStream.Node cr = r.child("credentials");
        XmlStream.Node s = cr == null ? null : cr.child("service");
        if (s == null || s.attr("username").length() == 0) {
            return null;
        }
        return new String[]{s.attr("username"), s.attr("password")};
    }

    private void startMedia(Call c) {
        MediaFactory f = mediaFactory;
        if (f == null) {
            end(c, "Calls are not available");
            return;
        }
        List<String[]> ice = iceServers();
        if (c.ended()) {
            return;
        }
        c.media = f.create();
        c.media.setMuted(c.muted);
        c.media.start(ice, new Media.Events() {
            @Override
            public void onLocalSdp(String sdp) {
                post(() -> localSdp(c, sdp));
            }

            @Override
            public void onLocalCandidate(String mid, int index, String candidate) {
                post(() -> localCandidate(c, mid, candidate));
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
                    c.timer++; // the setup timeout is over
                    set(c, ACTIVE);
                });
            }

            @Override
            public void onDisconnected() {
                post(() -> {
                    if (c.state == ACTIVE) {
                        set(c, RECONNECTING);
                    }
                });
            }

            @Override
            public void onGatheringDone() {
            }

            @Override
            public void onRoute(String route) {
                post(() -> {
                    if (!c.ended() && !route.equals(c.route)) {
                        Log.i(TAG, "call " + c.sid + " runs " + route);
                        c.route = route;
                        changed(c);
                    }
                });
            }

            @Override
            public void onFailed(String why) {
                post(() -> {
                    if (!c.ended()) {
                        Log.w(TAG, "call " + c.sid + " media failed: " + why);
                        terminate(c, "connectivity-error");
                        end(c, "Connection failed");
                    }
                });
            }
        });
    }

    /** An incoming session-initiate: media, their offer, our answer. */
    private void answer(Call c, XmlStream.Node jingle) {
        Jingle.Description offer = jingle == null ? null : Jingle.fromJingle(jingle);
        if (offer == null) {
            terminate(c, "unsupported-applications");
            end(c, "No audio in the call");
            return;
        }
        startMedia(c);
        if (c.media == null) {
            terminate(c, "failed-application");
            return;
        }
        c.remote = offer;
        c.media.setRemoteOffer(Jingle.toSdp(offer));
        remoteIsSet(c);
    }

    private void remoteIsSet(Call c) {
        c.remoteSet = true;
        for (String[] k : c.inCandidates) {
            c.media.addRemoteCandidate(k[0], indexOf(c.remote, k[0]), k[1]);
        }
        c.inCandidates.clear();
    }

    private void localSdp(Call c, String sdp) {
        if (c.ended() || c.sessionSent) {
            return;
        }
        Jingle.Description d = Jingle.fromSdp(sdp);
        if (d == null) {
            terminate(c, "failed-application");
            end(c, "No audio");
            return;
        }
        c.local = d;
        String me = link.fullJid();
        String body;
        if (c.outgoing) {
            body = "<jingle xmlns='" + Jingle.NS + "' action='session-initiate' initiator='" + XmlStream.escape(me) + "' sid='"
                    + XmlStream.escape(c.sid) + "'>" + Jingle.toJingle(d, "initiator") + "</jingle>";
            c.sessionStarted = true;
        } else {
            body = "<jingle xmlns='" + Jingle.NS + "' action='session-accept' responder='" + XmlStream.escape(me) + "' sid='"
                    + XmlStream.escape(c.sid) + "'>" + Jingle.toJingle(d, "initiator") + "</jingle>";
        }
        final String to = c.peerFull;
        c.sessionSent = true;
        // the answer is waited for on its own thread: the call thread goes on with the candidates
        new Thread(() -> {
            XmlStream.Node r = link.iqWait("set", to, body, 15000);
            post(() -> {
                if (!c.ended() && (r == null || !r.attr("type").equals("result"))) {
                    Log.w(TAG, "call " + c.sid + ": " + (c.outgoing ? "session-initiate" : "session-accept") + (r == null ? " not answered" : " refused"));
                    terminate(c, "failed-application");
                    end(c, "Call setup failed");
                }
            });
        }, "Jingle " + c.sid).start();
        for (String[] k : c.outCandidates) {
            sendCandidate(c, k[0], k[1]);
        }
        c.outCandidates.clear();
    }

    private void localCandidate(Call c, String mid, String candidate) {
        if (c.ended()) {
            return;
        }
        if (!c.sessionSent) {
            c.outCandidates.add(new String[]{mid, candidate});
            return;
        }
        sendCandidate(c, mid, candidate);
    }

    private void sendCandidate(Call c, String mid, String candidate) {
        String x = Jingle.candidateXml(candidate);
        if (x == null) {
            return;
        }
        Jingle.Content ours = null;
        for (Jingle.Content k : c.local.contents) {
            if (k.name.equals(mid)) {
                ours = k;
            }
        }
        if (ours == null && !c.local.contents.isEmpty()) {
            ours = c.local.contents.get(0);
        }
        if (ours == null) {
            return;
        }
        link.send("<iq type='set' to='" + XmlStream.escape(c.peerFull) + "' id='ji-" + Jingle.randomId(8) + "'><jingle xmlns='" + Jingle.NS
                + "' action='transport-info' sid='" + XmlStream.escape(c.sid) + "'><content creator='initiator' name='" + XmlStream.escape(ours.name)
                + "'><transport xmlns='" + Jingle.NS_ICE + "' ufrag='" + XmlStream.escape(ours.ufrag) + "' pwd='" + XmlStream.escape(ours.pwd) + "'>"
                + x + "</transport></content></jingle></iq>");
    }

    /** The session went offline: its call ends without a word to the other side (we cannot send). */
    public void onOffline() {
        post(() -> {
            for (Call c : new ArrayList<>(calls.values())) {
                end(c, "Disconnected");
            }
        });
    }
}
