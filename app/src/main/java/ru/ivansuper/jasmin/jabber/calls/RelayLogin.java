package ru.ivansuper.jasmin.jabber.calls;

import android.util.Log;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import ru.ivansuper.jasmin.Preferences.PreferenceTable;
import ru.ivansuper.jasmin.jabber.XmppSrvResolver;
import ru.ivansuper.jasmin.jabber.omemo.XmlStream;
import ru.ivansuper.jasmin.security.TlsSupport;

/**
 * A short Jabber login whose only purpose is to ask the server for its STUN/TURN servers (XEP-0215), for an account
 * that is not connected in the program. It sends no presence, so nobody sees it and no messages come to it, and it has
 * a resource of its own, so it does not push out another login of the account. TLS only. Blocking.
 */
final class RelayLogin implements Calls.Link {
    private static final String TAG = "jasmin/call";
    private static final String SASL = "urn:ietf:params:xml:ns:xmpp-sasl", TLS = "urn:ietf:params:xml:ns:xmpp-tls",
            BIND = "urn:ietf:params:xml:ns:xmpp-bind", SESSION = "urn:ietf:params:xml:ns:xmpp-session";
    private static final int TIMEOUT_MS = 8000;

    private final String user, domain;
    private Socket socket;
    private XmlPullParser xml;
    private int ids;
    private boolean online;

    private RelayLogin(String user, String domain) {
        this.user = user;
        this.domain = domain;
    }

    /** {@code server}: where to connect, "" = find it in the DNS. */
    static List<String[]> fetch(String jid, String password, String server, int port) throws IcqRelay.Failure {
        String bare = XmlStream.bareJid(jid.trim());
        int at = bare.indexOf('@');
        if (at <= 0 || at == bare.length() - 1) {
            throw new IcqRelay.Failure("s_icqcall_err_login");
        }
        RelayLogin l = new RelayLogin(bare.substring(0, at), bare.substring(at + 1));
        try {
            l.login(password, server, port);
            return Calls.serversOf(l);
        } catch (IcqRelay.Failure e) {
            throw e;
        } catch (TlsSupport.CertificateRejectedException e) {
            Log.w(TAG, "relay login: certificate: " + e.getMessage());
            throw new IcqRelay.Failure("s_icqcall_err_tls");
        } catch (Exception e) {
            Log.w(TAG, "relay login: " + e);
            throw new IcqRelay.Failure("s_icqcall_err_connect");
        } finally {
            l.close();
        }
    }

    private void login(String password, String server, int port) throws Exception {
        String host = server;
        if (host.length() == 0) {
            XmppSrvResolver.Target t = XmppSrvResolver.resolve(domain, port);
            host = t.host;
            port = t.port;
        }
        socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), TIMEOUT_MS);
        socket.setSoTimeout(TIMEOUT_MS);
        if (port == 5223) {
            startTls(server, port);
        }
        XmlStream.Node features = open();
        if (port != 5223) {
            if (features.child("starttls", TLS) == null) {
                throw new IOException("no TLS"); // the password does not go out in the clear
            }
            write("<starttls xmlns='" + TLS + "'/>");
            if (!read().local().equals("proceed")) {
                throw new IOException("TLS refused");
            }
            startTls(server, port);
            features = open();
        }
        authenticate(features, password);
        features = open();
        online = true;
        XmlStream.Node r = iqWait("set", "", "<bind xmlns='" + BIND + "'><resource>calls-" + Jingle.randomId(8) + "</resource></bind>", TIMEOUT_MS);
        if (r == null || !r.attr("type").equals("result")) {
            throw new IOException("no resource");
        }
        XmlStream.Node session = features.child("session", SESSION);
        if (session != null && session.child("optional") == null) {
            iqWait("set", "", "<session xmlns='" + SESSION + "'/>", TIMEOUT_MS);
        }
    }

    private void startTls(String server, int port) throws IOException {
        // the domain's certificate, or that of the host the user entered (not of one the DNS named), as in XMLStream
        List<String> names = new ArrayList<>(Collections.singletonList(domain));
        if (server.length() > 0 && !server.equalsIgnoreCase(domain)) {
            names.add(server);
        }
        socket = TlsSupport.upgrade(socket, domain, port, names, PreferenceTable.ms_check_tls_certificate);
        socket.setSoTimeout(TIMEOUT_MS);
    }

    private void authenticate(XmlStream.Node features, String password) throws Exception {
        XmlStream.Node m = features.child("mechanisms", SASL);
        List<String> have = new ArrayList<>();
        if (m != null) {
            for (XmlStream.Node k : m.kids) {
                have.add(k.text().trim().toUpperCase(Locale.US));
            }
        }
        boolean sha256 = have.contains("SCRAM-SHA-256");
        Scram scram = sha256 || have.contains("SCRAM-SHA-1") ? new Scram(sha256, user, password) : null;
        if (scram != null) {
            write("<auth xmlns='" + SASL + "' mechanism='" + (sha256 ? "SCRAM-SHA-256" : "SCRAM-SHA-1") + "'>"
                    + base64(scram.clientFirst()) + "</auth>");
        } else if (have.contains("PLAIN")) {
            write("<auth xmlns='" + SASL + "' mechanism='PLAIN'>" + base64("\0" + user + "\0" + password) + "</auth>");
        } else {
            throw new IcqRelay.Failure("s_icqcall_err_login");
        }
        boolean first = true, checked = scram == null;
        for (; ; ) {
            XmlStream.Node n = read();
            if (n.local().equals("challenge") && scram != null) {
                if (first) {
                    first = false;
                    write("<response xmlns='" + SASL + "'>" + base64(scram.clientFinal(text(n))) + "</response>");
                } else {
                    checked = scram.serverFinalOk(text(n));
                    write("<response xmlns='" + SASL + "'/>");
                }
            } else if (n.local().equals("success")) {
                if (!checked && !scram.serverFinalOk(text(n))) {
                    throw new IOException("the server's signature is wrong");
                }
                return;
            } else {
                throw new IcqRelay.Failure("s_icqcall_err_login");
            }
        }
    }

    private static String text(XmlStream.Node n) throws IOException {
        byte[] d = XmlStream.unbase64(n.text().trim());
        return d == null ? "" : new String(d, "UTF-8");
    }

    // ------------------------------------------------------------------ the stream

    /** Opens a stream (a new one after TLS and after the login); its features. */
    private XmlStream.Node open() throws Exception {
        write("<?xml version='1.0'?><stream:stream to='" + XmlStream.escape(domain) + "' xmlns='jabber:client' "
                + "xmlns:stream='http://etherx.jabber.org/streams' version='1.0'>");
        InputStream in = socket.getInputStream();
        xml = Xml.newPullParser();
        xml.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
        // only now: it waits for the first byte from the server, which answers after our greeting
        xml.setInput(in, "UTF-8");
        int e;
        while ((e = xml.next()) != XmlPullParser.START_TAG) {
            if (e == XmlPullParser.END_DOCUMENT) {
                throw new IOException("closed");
            }
        }
        XmlStream.Node f = read();
        if (!f.local().equals("features")) {
            throw new IOException("no features");
        }
        return f;
    }

    /** The next whole element of the stream. */
    private XmlStream.Node read() throws IOException {
        try {
            for (; ; ) {
                int e = xml.next();
                if (e == XmlPullParser.START_TAG) {
                    return element();
                }
                if (e == XmlPullParser.END_DOCUMENT || e == XmlPullParser.END_TAG) {
                    throw new IOException("closed");
                }
            }
        } catch (XmlPullParserException e) {
            throw new IOException("bad XML: " + e.getMessage());
        }
    }

    private XmlStream.Node element() throws XmlPullParserException, IOException {
        XmlStream.Node n = new XmlStream.Node();
        n.name = xml.getName();
        n.xmlns = xml.getNamespace();
        for (int i = 0; i < xml.getAttributeCount(); i++) {
            n.attrs.add(new String[]{xml.getAttributeName(i), xml.getAttributeValue(i)});
        }
        for (; ; ) {
            switch (xml.next()) {
                case XmlPullParser.START_TAG:
                    n.kids.add(element());
                    break;
                case XmlPullParser.TEXT:
                    n.textBuf.append(xml.getText());
                    break;
                case XmlPullParser.END_TAG:
                    return n;
                case XmlPullParser.END_DOCUMENT:
                    throw new IOException("closed");
                default:
            }
        }
    }

    private void write(String s) throws IOException {
        socket.getOutputStream().write(s.getBytes("UTF-8"));
        socket.getOutputStream().flush();
    }

    private static String base64(String s) throws IOException {
        return XmlStream.base64(s.getBytes("UTF-8"));
    }

    private void close() {
        try {
            if (online) {
                write("</stream:stream>");
            }
        } catch (IOException ignored) {
        }
        online = false;
        try {
            if (socket != null) {
                socket.close();
            }
        } catch (IOException ignored) {
        }
    }

    // ------------------------------------------------------------------ Calls.Link

    @Override
    public String bare() {
        return user + "@" + domain;
    }

    @Override
    public String fullJid() {
        return bare();
    }

    @Override
    public boolean inRoster(String bareJid) {
        return false;
    }

    @Override
    public XmlStream.Node iqWait(String type, String to, String body, long timeoutMs) {
        String id = "r" + ++ids;
        long end = System.currentTimeMillis() + timeoutMs;
        try {
            write("<iq type='" + type + "' id='" + id + "'" + (to.length() == 0 ? "" : " to='" + XmlStream.escape(to) + "'") + ">" + body + "</iq>");
            while (System.currentTimeMillis() < end) {
                XmlStream.Node n = read();
                if (n.local().equals("iq") && n.attr("id").equals(id)) {
                    return n;
                }
            }
        } catch (IOException e) {
            Log.w(TAG, "relay login: " + e);
        }
        return null;
    }

    @Override
    public void send(String stanza) {
        try {
            write(stanza);
        } catch (IOException ignored) {
        }
    }

    @Override
    public boolean isOnline() {
        return online;
    }
}
