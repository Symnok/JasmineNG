/*
 * QipIM - voice calls
 * Copyright (C) 2026 Symnok
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * This file is part of QipIM: https://github.com/Symnok/QipIM-Android
 * Based on QipIM by Symnok - https://github.com/Symnok/QipIM-Android (changed for JasmineNeo, 2026)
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

import android.content.Context;
import android.util.Log;

import org.webrtc.AudioSource;
import org.webrtc.AudioTrack;
import org.webrtc.DataChannel;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;


/** Build 155: a call's audio over WebRTC (one PeerConnection, the microphone as its only track). */
public final class WebRtcMedia implements Calls.Media {
    private static final String TAG = "jasmin/call";
    private final Context app;
    // No locks: PeerConnection calls hop to WebRTC's signalling thread and wait, and our callbacks run there;
    // the public methods are called from the call thread only, the callbacks check {@link #closed}.
    private volatile PeerConnection pc;
    private AudioSource source;
    private AudioTrack track;
    private Events ev;
    private volatile boolean closed, muted;
    private boolean trickle = true; // b160: ICQ calls gather once and send the whole description
    private boolean relayOnly;      // b171: Hide my IP address (ICQ calls)

    public WebRtcMedia(Context c) {
        app = c.getApplicationContext();
    }

    @Override
    public void start(List<String[]> iceServers, Events events) {
        ev = events;
        PeerConnectionFactory f = WebRtc.factory(app);
        if (f == null) {
            events.onFailed("WebRTC did not start: " + WebRtc.error());
            return;
        }
        // b161: WebRTC refuses the whole configuration (no connection at all) for a TURN server without a login, so
        // such entries are left out; the same server twice is given once
        List<PeerConnection.IceServer> servers = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String[] s : iceServers) {
            boolean turn = !s[0].startsWith("stun:");
            boolean login = s[1] != null && s[1].length() > 0;
            if (turn && !login) {
                Log.i(TAG, "left out (no login): " + s[0]);
                continue;
            }
            if (!seen.add(s[0] + "\n" + (login ? s[1] : ""))) {
                continue;
            }
            PeerConnection.IceServer.Builder b = PeerConnection.IceServer.builder(s[0]);
            if (login) {
                b.setUsername(s[1]).setPassword(s[2] == null ? "" : s[2]);
            }
            servers.add(b.createIceServer());
        }
        pc = f.createPeerConnection(config(servers), observer);
        if (pc == null && !servers.isEmpty()) {
            Log.w(TAG, "WebRTC refused the STUN/TURN servers; trying without them");
            servers.clear();
            pc = f.createPeerConnection(config(servers), observer);
        }
        if (pc == null) {
            events.onFailed("could not create the connection");
            return;
        }
        source = f.createAudioSource(new MediaConstraints());
        // b168: fresh random stream and track ids per call, as browsers and Jimm.Online (flutter_webrtc) make them; the
        // fixed "qipim"/"qipim-audio" of 155-167 was the one difference left in our description (Jimm heard nothing)
        String streamId = java.util.UUID.randomUUID().toString();
        track = f.createAudioTrack(java.util.UUID.randomUUID().toString(), source);
        track.setEnabled(!muted);
        pc.addTrack(track, Collections.singletonList(streamId));
        Log.i(TAG, "media started, " + servers.size() + " ICE servers");
    }

    private PeerConnection.RTCConfiguration config(List<PeerConnection.IceServer> servers) {
        PeerConnection.RTCConfiguration cfg = new PeerConnection.RTCConfiguration(servers);
        cfg.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        cfg.bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE;
        cfg.rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE;
        cfg.tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.DISABLED; // Jingle ICE-UDP carries no TCP candidates
        cfg.continualGatheringPolicy = trickle ? PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
                : PeerConnection.ContinualGatheringPolicy.GATHER_ONCE;
        if (relayOnly) {
            cfg.iceTransportsType = PeerConnection.IceTransportsType.RELAY;
        }
        return cfg;
    }

    private MediaConstraints offerOptions() {
        MediaConstraints m = new MediaConstraints();
        m.mandatory.add(new MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"));
        return m;
    }

    @Override
    public void createOffer() {
        if (pc == null || closed) {
            return;
        }
        pc.createOffer(new Sdp("offer") {
            @Override
            public void onCreateSuccess(final SessionDescription d) {
                setLocal(d);
            }
        }, offerOptions());
    }

    private void setLocal(final SessionDescription d) {
        PeerConnection p = pc;
        if (p == null || closed) {
            return;
        }
        p.setLocalDescription(new Sdp("local description") {
            @Override
            public void onSetSuccess() {
                Log.i(TAG, "our " + d.type.canonicalForm() + ": " + summary(d.description));
                if (!closed) {
                    ev.onLocalSdp(d.description);
                }
            }
        }, d);
    }

    /** b167: a whole description in the log, line by line, addresses hidden (to compare with Jimm.Online's). */
    static void dump(String who, String sdp) {
        int n = 0;
        for (String raw : sdp.split("\r?\n")) {
            String l = raw.trim();
            if (l.length() == 0) {
                continue;
            }
            if (l.startsWith("a=candidate:")) {
                l = "a=candidate: " + Calls.kind(l.substring(2));
            } else if (l.startsWith("c=") || l.startsWith("a=rtcp:")) {
                l = l.replaceAll("IP4 [0-9.]+", "IP4 x").replaceAll("IP6 [0-9a-fA-F:]+", "IP6 x");
            } else if (l.startsWith("a=ice-pwd:") || l.startsWith("a=fingerprint:")) {
                l = l.substring(0, l.indexOf(':') + 1) + " (hidden)";
            }
            Log.i(TAG, "sdp " + who + " " + (++n) + ": " + l);
        }
    }

    /** b164: what a description says about the sound, for the log: direction, codecs, streams, address kinds. */
    static String summary(String sdp) {
        StringBuilder b = new StringBuilder();
        int cands = 0;
        for (String raw : sdp.split("\r?\n")) {
            String l = raw.trim();
            if (l.startsWith("m=")) {
                b.append('[').append(l).append("] ");
            } else if (l.equals("a=sendrecv") || l.equals("a=sendonly") || l.equals("a=recvonly") || l.equals("a=inactive")) {
                b.append(l.substring(2)).append(' ');
            } else if (l.startsWith("a=rtpmap:")) {
                b.append(l.substring(l.indexOf(' ') + 1)).append(' ');
            } else if (l.startsWith("a=msid:") || l.startsWith("a=setup:") || l.startsWith("a=mid:")) {
                b.append(l.substring(2)).append(' ');
            } else if (l.startsWith("a=ssrc:") && l.contains(" cname:")) {
                b.append("ssrc ");
            } else if (l.startsWith("a=candidate:")) {
                cands++;
            }
        }
        return b.append(cands).append(" addresses").toString();
    }

    /** b164: every 5 s of a call, how much sound went each way (one-way sound shows here). */
    private java.util.Timer statsTimer;

    private void startStats() {
        if (statsTimer != null) {
            return;
        }
        statsTimer = new java.util.Timer("call stats", true);
        statsTimer.schedule(new java.util.TimerTask() {
            @Override
            public void run() {
                PeerConnection p = pc;
                if (p == null || closed) {
                    cancel();
                    return;
                }
                p.getStats(new org.webrtc.RTCStatsCollectorCallback() {
                    @Override
                    public void onStatsDelivered(org.webrtc.RTCStatsReport r) {
                        StringBuilder b = new StringBuilder("sound:");
                        for (org.webrtc.RTCStats s : r.getStatsMap().values()) {
                            java.util.Map<String, Object> m = s.getMembers();
                            if (s.getType().equals("outbound-rtp")) {
                                b.append(" sent ").append(m.get("packetsSent")).append(" packets ").append(m.get("bytesSent")).append(" bytes");
                            } else if (s.getType().equals("inbound-rtp")) {
                                b.append(", got ").append(m.get("packetsReceived")).append(" packets ").append(m.get("bytesReceived"))
                                        .append(" bytes (lost ").append(m.get("packetsLost")).append(", energy ")
                                        .append(m.get("totalAudioEnergy")).append(')');
                            } else if (s.getType().equals("media-source")) {
                                // b165: energy adds up (the level is only this instant): it grows while we speak
                                b.append(", mic energy ").append(m.get("totalAudioEnergy"));
                            }
                        }
                        Log.i(TAG, b.toString());
                    }
                });
            }
        }, 3000, 5000);
    }

    @Override
    public void setRemoteOffer(String sdp) {
        if (pc == null || closed) {
            return;
        }
        pc.setRemoteDescription(new Sdp("their offer") {
            @Override
            public void onSetSuccess() {
                answer();
            }
        }, new SessionDescription(SessionDescription.Type.OFFER, sdp));
        Log.i(TAG, "their offer: " + summary(sdp));
        dump("theirs", sdp);
    }

    private void answer() {
        PeerConnection p = pc;
        if (p == null || closed) {
            return;
        }
        p.createAnswer(new Sdp("answer") {
            @Override
            public void onCreateSuccess(SessionDescription d) {
                setLocal(d);
            }
        }, offerOptions());
    }

    @Override
    public void setRemoteAnswer(String sdp) {
        if (pc == null || closed) {
            return;
        }
        pc.setRemoteDescription(new Sdp("their answer"), new SessionDescription(SessionDescription.Type.ANSWER, sdp));
        Log.i(TAG, "their answer: " + summary(sdp));
        dump("theirs", sdp);
    }

    @Override
    public void addRemoteCandidate(String mid, int index, String candidate) {
        if (pc == null || closed) {
            return;
        }
        pc.addIceCandidate(new IceCandidate(mid, index, candidate));
    }

    @Override
    public void setMuted(boolean m) {
        muted = m;
        if (track != null) {
            track.setEnabled(!m);
        }
    }

    @Override
    public void setTrickle(boolean t) {
        trickle = t;
    }

    @Override
    public void setRelayOnly(boolean r) {
        relayOnly = r;
    }

    @Override
    public String localSdp() {
        PeerConnection p = pc;
        if (p == null || closed) {
            return null;
        }
        SessionDescription d = p.getLocalDescription();
        return d == null ? null : d.description;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (statsTimer != null) {
            statsTimer.cancel();
        }
        if (pc != null) {
            pc.dispose(); // also drops the track it was sending
            pc = null;
        }
        track = null;
        if (source != null) {
            source.dispose();
            source = null;
        }
        Log.i(TAG, "media closed");
    }

    /** b156: whether the connected call goes straight between the phones or through a TURN relay (WebRTC's stats). */
    private void reportRoute() {
        PeerConnection p = pc;
        if (p == null || closed) {
            return;
        }
        p.getStats(new org.webrtc.RTCStatsCollectorCallback() {
            @Override
            public void onStatsDelivered(org.webrtc.RTCStatsReport report) {
                java.util.Map<String, org.webrtc.RTCStats> m = report.getStatsMap();
                org.webrtc.RTCStats pair = null;
                for (org.webrtc.RTCStats s : m.values()) {
                    Object id = s.getType().equals("transport") ? s.getMembers().get("selectedCandidatePairId") : null;
                    if (id != null && m.get(id.toString()) != null) {
                        pair = m.get(id.toString());
                    }
                }
                if (pair == null) {
                    for (org.webrtc.RTCStats s : m.values()) {
                        if (s.getType().equals("candidate-pair") && Boolean.TRUE.equals(s.getMembers().get("nominated"))
                                && "succeeded".equals(String.valueOf(s.getMembers().get("state")))) {
                            pair = s;
                        }
                    }
                }
                if (pair == null || closed || ev == null) {
                    return;
                }
                org.webrtc.RTCStats l = m.get(String.valueOf(pair.getMembers().get("localCandidateId")));
                org.webrtc.RTCStats r = m.get(String.valueOf(pair.getMembers().get("remoteCandidateId")));
                String lt = l == null ? "?" : String.valueOf(l.getMembers().get("candidateType"));
                String rt = r == null ? "?" : String.valueOf(r.getMembers().get("candidateType"));
                Log.i(TAG, "route: ours " + lt + (l == null ? "" : " " + l.getMembers().get("protocol")) + ", theirs " + rt);
                ev.onRoute(lt.equals("relay") || rt.equals("relay") ? "relay" : "direct");
            }
        });
    }

    private class Sdp implements SdpObserver {
        private final String what;

        Sdp(String what) {
            this.what = what;
        }

        @Override
        public void onCreateSuccess(SessionDescription d) {
        }

        @Override
        public void onSetSuccess() {
        }

        @Override
        public void onCreateFailure(String error) {
            fail(error);
        }

        @Override
        public void onSetFailure(String error) {
            fail(error);
        }

        private void fail(String error) {
            Log.w(TAG, what + " failed: " + error);
            if (!closed && ev != null) {
                ev.onFailed(what + ": " + error);
            }
        }
    }

    private final PeerConnection.Observer observer = new PeerConnection.Observer() {
        @Override
        public void onIceCandidate(IceCandidate c) {
            Log.i(TAG, "our address: " + Calls.kind(c.sdp));
            if (!closed && ev != null) {
                ev.onLocalCandidate(c.sdpMid, c.sdpMLineIndex, c.sdp);
            }
        }

        @Override
        public void onConnectionChange(PeerConnection.PeerConnectionState s) {
            Log.i(TAG, "connection " + s);
            if (closed || ev == null) {
                return;
            }
            if (s == PeerConnection.PeerConnectionState.CONNECTED) {
                ev.onConnected();
                reportRoute();
                startStats();
            } else if (s == PeerConnection.PeerConnectionState.DISCONNECTED) {
                ev.onDisconnected();
            } else if (s == PeerConnection.PeerConnectionState.FAILED) {
                ev.onFailed("ICE failed");
            }
        }

        @Override // b158: a STUN/TURN server that did not answer or refused the login
        public void onIceCandidateError(org.webrtc.IceCandidateErrorEvent e) {
            Log.w(TAG, "ICE server error " + e.errorCode + " " + e.errorText + " from " + e.url);
        }

        @Override
        public void onIceConnectionChange(PeerConnection.IceConnectionState s) {
            Log.i(TAG, "ICE " + s);
        }

        @Override
        public void onSignalingChange(PeerConnection.SignalingState s) {
        }

        @Override
        public void onIceConnectionReceivingChange(boolean receiving) {
        }

        @Override
        public void onIceGatheringChange(PeerConnection.IceGatheringState s) {
            Log.i(TAG, "gathering " + s);
            if (s == PeerConnection.IceGatheringState.COMPLETE && !closed && ev != null) {
                ev.onGatheringDone();
            }
        }

        @Override
        public void onIceCandidatesRemoved(IceCandidate[] cs) {
        }

        @Override
        public void onAddStream(MediaStream stream) {
        }

        @Override
        public void onRemoveStream(MediaStream stream) {
        }

        @Override
        public void onDataChannel(DataChannel dc) {
        }

        @Override
        public void onRenegotiationNeeded() {
        }
    };
}
