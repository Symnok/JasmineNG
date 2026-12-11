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

import ru.ivansuper.jasmin.jabber.omemo.XmlStream;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

/**
 * Build 155: WebRTC's session descriptions (SDP) to Jingle XML and back, for voice calls with Conversations, Dino,
 * Monal and Gajim: Jingle RTP (XEP-0167) with ICE-UDP (XEP-0176), DTLS-SRTP fingerprints (XEP-0320), RTP header
 * extensions (XEP-0294), RTCP feedback (XEP-0293), sources (XEP-0339) and BUNDLE grouping (XEP-0338). Audio only:
 * other media sections are dropped. Pure Java (the desktop test runs it).
 */
public final class Jingle {
    public static final String NS = "urn:xmpp:jingle:1";
    public static final String NS_RTP = "urn:xmpp:jingle:apps:rtp:1";
    public static final String NS_RTP_AUDIO = "urn:xmpp:jingle:apps:rtp:audio";
    public static final String NS_ICE = "urn:xmpp:jingle:transports:ice-udp:1";
    public static final String NS_DTLS = "urn:xmpp:jingle:apps:dtls:0";
    public static final String NS_GROUP = "urn:xmpp:jingle:apps:grouping:0";
    public static final String NS_FB = "urn:xmpp:jingle:apps:rtp:rtcp-fb:0";
    public static final String NS_HDREXT = "urn:xmpp:jingle:apps:rtp:rtp-hdrext:0";
    public static final String NS_SSMA = "urn:xmpp:jingle:apps:rtp:ssma:0";
    public static final String NS_JMI = "urn:xmpp:jingle-message:0";
    public static final String NS_ERRORS = "urn:xmpp:jingle:errors:1";

    private static final SecureRandom RANDOM = new SecureRandom();

    private Jingle() {
    }

    // ------------------------------------------------------------------ the parsed form

    static final class PayloadType {
        String id = "", name = "", clockrate = "", channels = "";
        final List<String[]> params = new ArrayList<>();   // {name, value}; name "" = a bare fmtp value
        final List<String[]> feedback = new ArrayList<>(); // {type, subtype}
    }

    static final class Source {
        String ssrc = "";
        final List<String[]> params = new ArrayList<>();   // {name, value}
    }

    /** One audio media section / Jingle content. */
    static final class Content {
        String name = "0", media = "audio", senders = "both";
        String ufrag = "", pwd = "", fpHash = "", fingerprint = "", setup = "";
        boolean rtcpMux;
        final List<PayloadType> payloads = new ArrayList<>();
        final List<String[]> feedbackAll = new ArrayList<>(); // rtcp-fb for every payload ("*")
        final List<String[]> extensions = new ArrayList<>();  // {id, uri}
        final List<Source> sources = new ArrayList<>();
        final List<String> candidates = new ArrayList<>();   // SDP form, "candidate:..."
    }

    static final class Description {
        final List<Content> contents = new ArrayList<>();
        final List<String> bundle = new ArrayList<>();       // content names; empty = no BUNDLE group
    }

    // ------------------------------------------------------------------ SDP -> parsed

    /** Parses WebRTC's SDP; only audio sections are kept (null when there is none). */
    static Description fromSdp(String sdp) {
        Description d = new Description();
        String sUfrag = "", sPwd = "", sFpHash = "", sFp = "", sSetup = "";
        Content c = null;
        boolean skip = false;
        for (String raw : sdp.split("\r?\n")) {
            String line = raw.trim();
            if (line.length() < 2 || line.charAt(1) != '=') {
                continue;
            }
            char k = line.charAt(0);
            String v = line.substring(2);
            if (k == 'm') {
                String[] f = v.split(" ");
                skip = !f[0].equals("audio");
                c = null;
                if (!skip) {
                    c = new Content();
                    c.media = "audio";
                    c.ufrag = sUfrag;
                    c.pwd = sPwd;
                    c.fpHash = sFpHash;
                    c.fingerprint = sFp;
                    c.setup = sSetup;
                    if (f.length > 1 && f[1].equals("0")) {
                        c.senders = "none"; // rejected section
                    }
                    for (int i = 3; i < f.length; i++) {
                        PayloadType p = new PayloadType();
                        p.id = f[i];
                        c.payloads.add(p);
                    }
                    d.contents.add(c);
                }
                continue;
            }
            if (k != 'a') {
                continue;
            }
            int colon = v.indexOf(':');
            String name = colon < 0 ? v : v.substring(0, colon);
            String val = colon < 0 ? "" : v.substring(colon + 1);
            if (c == null) { // session level
                if (skip) {
                    continue;
                }
                if (name.equals("group") && val.startsWith("BUNDLE")) {
                    for (String n : val.substring(6).trim().split(" ")) {
                        if (n.length() > 0) {
                            d.bundle.add(n);
                        }
                    }
                } else if (name.equals("ice-ufrag")) {
                    sUfrag = val;
                } else if (name.equals("ice-pwd")) {
                    sPwd = val;
                } else if (name.equals("fingerprint")) {
                    int sp = val.indexOf(' ');
                    if (sp > 0) {
                        sFpHash = val.substring(0, sp);
                        sFp = val.substring(sp + 1).trim();
                    }
                } else if (name.equals("setup")) {
                    sSetup = val;
                }
                continue;
            }
            switch (name) {
                case "mid":
                    c.name = val;
                    break;
                case "ice-ufrag":
                    c.ufrag = val;
                    break;
                case "ice-pwd":
                    c.pwd = val;
                    break;
                case "fingerprint": {
                    int sp = val.indexOf(' ');
                    if (sp > 0) {
                        c.fpHash = val.substring(0, sp);
                        c.fingerprint = val.substring(sp + 1).trim();
                    }
                    break;
                }
                case "setup":
                    c.setup = val;
                    break;
                case "rtcp-mux":
                    c.rtcpMux = true;
                    break;
                case "sendrecv":
                    if (!c.senders.equals("none")) {
                        c.senders = "both";
                    }
                    break;
                case "inactive":
                    c.senders = "none";
                    break;
                case "rtpmap": {
                    int sp = val.indexOf(' ');
                    PayloadType p = sp < 0 ? null : payload(c, val.substring(0, sp));
                    if (p != null) {
                        String[] f = val.substring(sp + 1).split("/");
                        p.name = f[0];
                        p.clockrate = f.length > 1 ? f[1] : "";
                        p.channels = f.length > 2 ? f[2] : "";
                    }
                    break;
                }
                case "fmtp": {
                    int sp = val.indexOf(' ');
                    PayloadType p = sp < 0 ? null : payload(c, val.substring(0, sp));
                    if (p != null) {
                        for (String kv : val.substring(sp + 1).split(";")) {
                            kv = kv.trim();
                            if (kv.length() == 0) {
                                continue;
                            }
                            int eq = kv.indexOf('=');
                            p.params.add(eq < 0 ? new String[]{"", kv} : new String[]{kv.substring(0, eq).trim(), kv.substring(eq + 1).trim()});
                        }
                    }
                    break;
                }
                case "rtcp-fb": {
                    String[] f = val.split(" ");
                    if (f.length < 2) {
                        break;
                    }
                    String[] fb = {f[1], f.length > 2 ? f[2] : ""};
                    if (f[0].equals("*")) {
                        c.feedbackAll.add(fb);
                    } else {
                        PayloadType p = payload(c, f[0]);
                        if (p != null) {
                            p.feedback.add(fb);
                        }
                    }
                    break;
                }
                case "extmap": {
                    String[] f = val.split(" ");
                    if (f.length >= 2) {
                        String id = f[0];
                        int slash = id.indexOf('/');
                        c.extensions.add(new String[]{slash < 0 ? id : id.substring(0, slash), f[1]});
                    }
                    break;
                }
                case "ssrc": {
                    int sp = val.indexOf(' ');
                    if (sp < 0) {
                        break;
                    }
                    String ssrc = val.substring(0, sp);
                    String attr = val.substring(sp + 1);
                    Source s = null;
                    for (Source x : c.sources) {
                        if (x.ssrc.equals(ssrc)) {
                            s = x;
                        }
                    }
                    if (s == null) {
                        s = new Source();
                        s.ssrc = ssrc;
                        c.sources.add(s);
                    }
                    int ac = attr.indexOf(':');
                    s.params.add(ac < 0 ? new String[]{attr, ""} : new String[]{attr.substring(0, ac), attr.substring(ac + 1)});
                    break;
                }
                case "candidate":
                    c.candidates.add("candidate:" + val);
                    break;
                default:
                    break;
            }
        }
        return d.contents.isEmpty() ? null : d;
    }

    private static PayloadType payload(Content c, String id) {
        for (PayloadType p : c.payloads) {
            if (p.id.equals(id)) {
                return p;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ parsed -> Jingle XML

    /** The {@code <content/>} elements and the BUNDLE group, to put inside {@code <jingle/>}. */
    static String toJingle(Description d, String creator) {
        StringBuilder b = new StringBuilder();
        for (Content c : d.contents) {
            b.append(contentXml(c, creator, true, true));
        }
        if (!d.bundle.isEmpty()) {
            b.append("<group xmlns='").append(NS_GROUP).append("' semantics='BUNDLE'>");
            for (String n : d.bundle) {
                b.append("<content name='").append(esc(n)).append("'/>");
            }
            b.append("</group>");
        }
        return b.toString();
    }

    static String contentXml(Content c, String creator, boolean description, boolean withCandidates) {
        StringBuilder b = new StringBuilder();
        b.append("<content creator='").append(esc(creator)).append("' name='").append(esc(c.name))
                .append("' senders='").append(esc(c.senders)).append("'>");
        if (description) {
            b.append("<description xmlns='").append(NS_RTP).append("' media='audio'>");
            for (PayloadType p : c.payloads) {
                if (p.name.length() == 0 || p.name.equalsIgnoreCase("red")) {
                    continue; // no rtpmap (a static type we do not describe); RED (its fmtp has no Jingle form)
                }
                b.append("<payload-type id='").append(esc(p.id)).append("' name='").append(esc(p.name)).append("'");
                if (p.clockrate.length() > 0) {
                    b.append(" clockrate='").append(esc(p.clockrate)).append("'");
                }
                if (p.channels.length() > 0) {
                    b.append(" channels='").append(esc(p.channels)).append("'");
                }
                b.append(">");
                for (String[] kv : p.params) {
                    if (kv[0].length() == 0) {
                        continue; // "0-16" (telephone-event): Jingle has no unnamed parameters
                    }
                    b.append("<parameter name='").append(esc(kv[0])).append("' value='").append(esc(kv[1])).append("'/>");
                }
                for (String[] fb : p.feedback) {
                    b.append(fbXml(fb));
                }
                b.append("</payload-type>");
            }
            for (String[] fb : c.feedbackAll) {
                b.append(fbXml(fb));
            }
            for (String[] e : c.extensions) {
                b.append("<rtp-hdrext xmlns='").append(NS_HDREXT).append("' id='").append(esc(e[0])).append("' uri='").append(esc(e[1])).append("'/>");
            }
            if (c.rtcpMux) {
                b.append("<rtcp-mux/>");
            }
            for (Source s : c.sources) {
                b.append("<source xmlns='").append(NS_SSMA).append("' ssrc='").append(esc(s.ssrc)).append("'>");
                for (String[] kv : s.params) {
                    b.append("<parameter name='").append(esc(kv[0])).append("'");
                    if (kv[1].length() > 0) {
                        b.append(" value='").append(esc(kv[1])).append("'");
                    }
                    b.append("/>");
                }
                b.append("</source>");
            }
            b.append("</description>");
        }
        b.append("<transport xmlns='").append(NS_ICE).append("' ufrag='").append(esc(c.ufrag)).append("' pwd='").append(esc(c.pwd)).append("'>");
        if (description && c.fingerprint.length() > 0) {
            b.append("<fingerprint xmlns='").append(NS_DTLS).append("' hash='").append(esc(c.fpHash)).append("' setup='")
                    .append(esc(c.setup)).append("'>").append(esc(c.fingerprint)).append("</fingerprint>");
        }
        if (withCandidates) {
            for (String cand : c.candidates) {
                String x = candidateXml(cand);
                if (x != null) {
                    b.append(x);
                }
            }
        }
        b.append("</transport></content>");
        return b.toString();
    }

    private static String fbXml(String[] fb) {
        return "<rtcp-fb xmlns='" + NS_FB + "' type='" + esc(fb[0]) + "'" + (fb[1].length() > 0 ? " subtype='" + esc(fb[1]) + "'" : "") + "/>";
    }

    /**
     * One ICE candidate in SDP form ("candidate:1 1 udp 2122260223 192.168.1.5 50000 typ host generation 0 ...") as a
     * Jingle {@code <candidate/>}; null for TCP candidates (ICE-UDP has none) and lines that do not parse.
     */
    static String candidateXml(String sdp) {
        String s = sdp.startsWith("a=") ? sdp.substring(2) : sdp;
        if (!s.startsWith("candidate:")) {
            return null;
        }
        String[] f = s.substring(10).trim().split(" ");
        if (f.length < 8 || !f[6].equals("typ")) {
            return null;
        }
        if (!f[2].equalsIgnoreCase("udp")) {
            return null;
        }
        String type = f[7], raddr = "", rport = "", generation = "0";
        for (int i = 8; i + 1 < f.length; i += 2) {
            if (f[i].equals("raddr")) {
                raddr = f[i + 1];
            } else if (f[i].equals("rport")) {
                rport = f[i + 1];
            } else if (f[i].equals("generation")) {
                generation = f[i + 1];
            }
        }
        StringBuilder b = new StringBuilder("<candidate component='").append(esc(f[1])).append("' foundation='").append(esc(f[0]))
                .append("' generation='").append(esc(generation)).append("' id='").append(randomId(10)).append("' ip='").append(esc(f[4]))
                .append("' network='0' port='").append(esc(f[5])).append("' priority='").append(esc(f[3]))
                .append("' protocol='udp' type='").append(esc(type)).append("'");
        if (raddr.length() > 0) {
            b.append(" rel-addr='").append(esc(raddr)).append("'");
        }
        if (rport.length() > 0) {
            b.append(" rel-port='").append(esc(rport)).append("'");
        }
        return b.append("/>").toString();
    }

    // ------------------------------------------------------------------ Jingle XML -> parsed / SDP

    /** The audio contents of a {@code <jingle/>} element (session-initiate, session-accept); null when none. */
    static Description fromJingle(XmlStream.Node jingle) {
        Description d = new Description();
        for (XmlStream.Node k : jingle.kids) {
            if (k.local().equals("group") && k.xmlns.equals(NS_GROUP) && k.attr("semantics").equals("BUNDLE")) {
                for (XmlStream.Node n : k.kids) {
                    if (n.local().equals("content")) {
                        d.bundle.add(n.attr("name"));
                    }
                }
            }
        }
        for (XmlStream.Node k : jingle.kids) {
            if (!k.local().equals("content")) {
                continue;
            }
            XmlStream.Node desc = k.child("description", NS_RTP);
            if (desc == null || !desc.attr("media").equals("audio")) {
                continue;
            }
            Content c = new Content();
            c.name = k.attr("name");
            c.senders = k.hasAttr("senders") ? k.attr("senders") : "both";
            for (XmlStream.Node e : desc.kids) {
                String n = e.local();
                if (n.equals("payload-type")) {
                    PayloadType p = new PayloadType();
                    p.id = e.attr("id");
                    p.name = e.attr("name");
                    p.clockrate = e.attr("clockrate");
                    p.channels = e.attr("channels");
                    for (XmlStream.Node pp : e.kids) {
                        if (pp.local().equals("parameter")) {
                            p.params.add(new String[]{pp.attr("name"), pp.attr("value")});
                        } else if (pp.local().equals("rtcp-fb")) {
                            p.feedback.add(new String[]{pp.attr("type"), pp.attr("subtype")});
                        }
                    }
                    c.payloads.add(p);
                } else if (n.equals("rtcp-fb")) {
                    c.feedbackAll.add(new String[]{e.attr("type"), e.attr("subtype")});
                } else if (n.equals("rtp-hdrext")) {
                    c.extensions.add(new String[]{e.attr("id"), e.attr("uri")});
                } else if (n.equals("rtcp-mux")) {
                    c.rtcpMux = true;
                } else if (n.equals("source")) {
                    Source s = new Source();
                    s.ssrc = e.attr("ssrc");
                    for (XmlStream.Node pp : e.kids) {
                        if (pp.local().equals("parameter")) {
                            s.params.add(new String[]{pp.attr("name"), pp.attr("value")});
                        }
                    }
                    c.sources.add(s);
                }
            }
            XmlStream.Node t = k.child("transport", NS_ICE);
            if (t != null) {
                c.ufrag = t.attr("ufrag");
                c.pwd = t.attr("pwd");
                XmlStream.Node fp = t.child("fingerprint", NS_DTLS);
                if (fp != null) {
                    c.fpHash = fp.attr("hash");
                    c.setup = fp.attr("setup");
                    c.fingerprint = fp.text().trim();
                }
                for (XmlStream.Node cand : t.kids) {
                    if (cand.local().equals("candidate")) {
                        String line = candidateSdp(cand);
                        if (line != null) {
                            c.candidates.add(line);
                        }
                    }
                }
            }
            d.contents.add(c);
        }
        return d.contents.isEmpty() ? null : d;
    }

    /** A Jingle {@code <candidate/>} as an SDP candidate line (without "a="); null when it is not usable. */
    static String candidateSdp(XmlStream.Node c) {
        String ip = c.attr("ip"), port = c.attr("port"), type = c.attr("type");
        if (ip.length() == 0 || port.length() == 0) {
            return null;
        }
        String proto = c.hasAttr("protocol") ? c.attr("protocol") : "udp";
        if (!proto.equalsIgnoreCase("udp")) {
            return null;
        }
        StringBuilder b = new StringBuilder("candidate:").append(c.hasAttr("foundation") ? c.attr("foundation") : "1").append(' ')
                .append(c.hasAttr("component") ? c.attr("component") : "1").append(" udp ")
                .append(c.hasAttr("priority") ? c.attr("priority") : "1").append(' ').append(ip).append(' ').append(port)
                .append(" typ ").append(type.length() == 0 ? "host" : type);
        if (c.hasAttr("rel-addr")) {
            b.append(" raddr ").append(c.attr("rel-addr"));
        }
        if (c.hasAttr("rel-port")) {
            b.append(" rport ").append(c.attr("rel-port"));
        }
        b.append(" generation ").append(c.hasAttr("generation") ? c.attr("generation") : "0");
        return b.toString();
    }

    /** The SDP WebRTC is given for the other side's offer or answer. */
    static String toSdp(Description d) {
        StringBuilder b = new StringBuilder();
        b.append("v=0\r\n");
        b.append("o=- ").append(Math.abs(RANDOM.nextLong() % 1000000000000L)).append(" 2 IN IP4 127.0.0.1\r\n");
        b.append("s=-\r\nt=0 0\r\n");
        if (!d.bundle.isEmpty()) {
            b.append("a=group:BUNDLE");
            for (String n : d.bundle) {
                b.append(' ').append(n);
            }
            b.append("\r\n");
        }
        b.append("a=msid-semantic: WMS *\r\n");
        for (Content c : d.contents) {
            b.append("m=audio ").append(c.senders.equals("none") ? "0" : "9").append(" UDP/TLS/RTP/SAVPF");
            for (PayloadType p : c.payloads) {
                b.append(' ').append(p.id);
            }
            b.append("\r\n");
            b.append("c=IN IP4 0.0.0.0\r\n");
            b.append("a=rtcp:9 IN IP4 0.0.0.0\r\n");
            if (c.ufrag.length() > 0) {
                b.append("a=ice-ufrag:").append(c.ufrag).append("\r\n");
                b.append("a=ice-pwd:").append(c.pwd).append("\r\n");
            }
            b.append("a=ice-options:trickle\r\n");
            if (c.fingerprint.length() > 0) {
                b.append("a=fingerprint:").append(c.fpHash.length() == 0 ? "sha-256" : c.fpHash).append(' ').append(c.fingerprint).append("\r\n");
                b.append("a=setup:").append(c.setup.length() == 0 ? "actpass" : c.setup).append("\r\n");
            }
            b.append("a=mid:").append(c.name).append("\r\n");
            for (String[] e : c.extensions) {
                b.append("a=extmap:").append(e[0]).append(' ').append(e[1]).append("\r\n");
            }
            b.append(c.senders.equals("none") ? "a=inactive\r\n" : "a=sendrecv\r\n");
            if (c.rtcpMux) {
                b.append("a=rtcp-mux\r\n");
            }
            for (PayloadType p : c.payloads) {
                b.append("a=rtpmap:").append(p.id).append(' ').append(p.name).append('/').append(p.clockrate.length() == 0 ? "8000" : p.clockrate);
                if (p.channels.length() > 0 && !p.channels.equals("1")) {
                    b.append('/').append(p.channels);
                }
                b.append("\r\n");
                for (String[] fb : p.feedback) {
                    b.append("a=rtcp-fb:").append(p.id).append(' ').append(fb[0]).append(fb[1].length() > 0 ? " " + fb[1] : "").append("\r\n");
                }
                if (!p.params.isEmpty()) {
                    b.append("a=fmtp:").append(p.id).append(' ');
                    for (int i = 0; i < p.params.size(); i++) {
                        String[] kv = p.params.get(i);
                        b.append(i == 0 ? "" : ";").append(kv[0].length() == 0 ? kv[1] : kv[0] + "=" + kv[1]);
                    }
                    b.append("\r\n");
                }
            }
            for (String[] fb : c.feedbackAll) {
                b.append("a=rtcp-fb:* ").append(fb[0]).append(fb[1].length() > 0 ? " " + fb[1] : "").append("\r\n");
            }
            for (Source s : c.sources) {
                for (String[] kv : s.params) {
                    b.append("a=ssrc:").append(s.ssrc).append(' ').append(kv[0]).append(kv[1].length() > 0 ? ":" + kv[1] : "").append("\r\n");
                }
            }
            for (String cand : c.candidates) {
                b.append("a=").append(cand).append("\r\n");
            }
        }
        return b.toString();
    }

    // ------------------------------------------------------------------ helpers

    public static String randomId(int len) {
        final String abc = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
        StringBuilder b = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            b.append(abc.charAt(RANDOM.nextInt(abc.length())));
        }
        return b.toString();
    }

    private static String esc(String s) {
        return XmlStream.escape(s);
    }
}
