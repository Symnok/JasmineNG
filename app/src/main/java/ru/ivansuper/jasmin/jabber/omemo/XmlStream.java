package ru.ivansuper.jasmin.jabber.omemo;

import java.util.ArrayList;
import java.util.List;

import ru.ivansuper.jasmin.jabber.XML_ENGINE.Parameter;

/** The XML tree and text helpers QipIM's Jabber code (OMEMO, calls) works with, made from Jasmine's own nodes. */
public final class XmlStream {
    private XmlStream() {
    }

    /** A copy of one of Jasmine's nodes, with the namespace each element inherits. */
    public static Node from(ru.ivansuper.jasmin.jabber.XML_ENGINE.Node n) {
        return n == null ? null : from(n, "jabber:client");
    }

    private static Node from(ru.ivansuper.jasmin.jabber.XML_ENGINE.Node n, String parentNs) {
        Node out = new Node();
        out.name = n.getName();
        out.xmlns = parentNs;
        for (Parameter p : n.params) {
            String v = plain(p.VALUE);
            if (p.NAME.equals("xmlns")) {
                out.xmlns = v;
            }
            out.attrs.add(new String[]{p.NAME, v});
        }
        if (n.VALUE != null) {
            out.textBuf.append(plain(n.VALUE));
        }
        for (ru.ivansuper.jasmin.jabber.XML_ENGINE.Node k : n.childs) {
            out.kids.add(from(k, out.xmlns));
        }
        return out;
    }

    public static String bareJid(String jid) {
        if (jid == null) {
            return "";
        }
        int s = jid.indexOf('/');
        return (s < 0 ? jid : jid.substring(0, s)).toLowerCase(java.util.Locale.US);
    }

    /** One element: its name as written, the namespace in effect, attributes, text, children. */
    public static final class Node {
        public String name = "";
        public String xmlns = "";
        public final List<String[]> attrs = new ArrayList<>();
        public final StringBuilder textBuf = new StringBuilder();
        public final List<Node> kids = new ArrayList<>();

        public String local() {
            int c = name.indexOf(':');
            return c < 0 ? name : name.substring(c + 1);
        }

        public String text() {
            return textBuf.toString();
        }

        public String attr(String key) {
            for (String[] a : attrs) {
                if (a[0].equals(key)) {
                    return a[1];
                }
            }
            return "";
        }

        public boolean hasAttr(String key) {
            for (String[] a : attrs) {
                if (a[0].equals(key)) {
                    return true;
                }
            }
            return false;
        }

        /** First child with this local name (and namespace, when given); null when none. */
        public Node child(String localName, String ns) {
            for (Node k : kids) {
                if (k.local().equals(localName) && (ns == null || ns.length() == 0 || k.xmlns.equals(ns))) {
                    return k;
                }
            }
            return null;
        }

        public Node child(String localName) {
            return child(localName, null);
        }

        public String childText(String localName) {
            Node k = child(localName);
            return k == null ? "" : k.text();
        }
    }

    public static String escape(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder o = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': o.append("&amp;"); break;
                case '<': o.append("&lt;"); break;
                case '>': o.append("&gt;"); break;
                case '"': o.append("&quot;"); break;
                case '\'': o.append("&apos;"); break;
                default:
                    // control characters other than tab and newlines are not allowed in XML 1.0
                    if (c < 0x20 && c != '\t' && c != '\n' && c != '\r') {
                        break;
                    }
                    o.append(c);
            }
        }
        return o.toString();
    }

    public static String unescape(String s) {
        if (s.indexOf('&') < 0) {
            return s;
        }
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '&') {
                out.append(c);
                continue;
            }
            int semi = s.indexOf(';', i);
            if (semi < 0 || semi - i > 12) {
                return null;
            }
            String e = s.substring(i + 1, semi);
            if (e.equals("lt")) {
                out.append('<');
            } else if (e.equals("gt")) {
                out.append('>');
            } else if (e.equals("amp")) {
                out.append('&');
            } else if (e.equals("quot")) {
                out.append('"');
            } else if (e.equals("apos")) {
                out.append('\'');
            } else if (e.length() > 1 && e.charAt(0) == '#') {
                try {
                    int cp = e.charAt(1) == 'x' || e.charAt(1) == 'X' ? Integer.parseInt(e.substring(2), 16) : Integer.parseInt(e.substring(1));
                    if (cp <= 0 || cp > 0x10FFFF) {
                        return null;
                    }
                    out.appendCodePoint(cp);
                } catch (NumberFormatException ex) {
                    return null;
                }
            } else {
                return null;
            }
            i = semi;
        }
        return out.toString();
    }

    private static final char[] B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    public static String base64(byte[] d) {
        StringBuilder o = new StringBuilder((d.length + 2) / 3 * 4);
        int i = 0;
        for (; i + 2 < d.length; i += 3) {
            int v = (d[i] & 0xFF) << 16 | (d[i + 1] & 0xFF) << 8 | (d[i + 2] & 0xFF);
            o.append(B64[v >> 18]).append(B64[(v >> 12) & 63]).append(B64[(v >> 6) & 63]).append(B64[v & 63]);
        }
        if (i < d.length) {
            int v = (d[i] & 0xFF) << 16;
            if (i + 1 < d.length) {
                v |= (d[i + 1] & 0xFF) << 8;
            }
            o.append(B64[v >> 18]).append(B64[(v >> 12) & 63]).append(i + 1 < d.length ? B64[(v >> 6) & 63] : '=').append('=');
        }
        return o.toString();
    }

    public static byte[] unbase64(String text) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(text.length() * 3 / 4 + 3);
        int acc = 0, bits = 0, pad = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isSpace(c)) {
                continue;
            }
            int v;
            if (c >= 'A' && c <= 'Z') {
                v = c - 'A';
            } else if (c >= 'a' && c <= 'z') {
                v = c - 'a' + 26;
            } else if (c >= '0' && c <= '9') {
                v = c - '0' + 52;
            } else if (c == '+' || c == '-') {
                v = 62;
            } else if (c == '/' || c == '_') {
                v = 63;
            } else if (c == '=') {
                pad++;
                continue;
            } else {
                return null;
            }
            if (pad != 0) {
                return null; // data after padding
            }
            acc = acc << 6 | v;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out.write((acc >> bits) & 0xFF);
            }
        }
        return pad <= 2 ? out.toByteArray() : null;
    }

    public static String serialize(Node n, String parentNs) {
        StringBuilder b = new StringBuilder("<").append(n.local());
        if (!n.xmlns.equals(parentNs)) {
            b.append(" xmlns='").append(escape(n.xmlns)).append("'");
        }
        for (String[] a : n.attrs) {
            if (a[0].equals("xmlns") || a[0].startsWith("xmlns:")) {
                continue;
            }
            b.append(' ').append(a[0]).append("='").append(escape(a[1])).append("'");
        }
        String text = n.text();
        if (text.length() == 0 && n.kids.isEmpty()) {
            return b.append("/>").toString();
        }
        b.append('>').append(escape(text));
        for (Node k : n.kids) {
            b.append(serialize(k, n.xmlns));
        }
        return b.append("</").append(n.local()).append('>').toString();
    }

    public static String jidDomain(String jid) {
        String b = bareJid(jid);
        int at = b.indexOf('@');
        return at < 0 ? b : b.substring(at + 1);
    }

    public static long parseStamp(String s) {
        if (s == null) {
            return 0;
        }
        java.util.regex.Matcher mt = java.util.regex.Pattern
                .compile("(\\d{4})-?(\\d{2})-?(\\d{2})T(\\d{2}):(\\d{2}):(\\d{2})(?:\\.\\d+)?(Z|[+-]\\d{2}(?::?\\d{2})?)?").matcher(s.trim());
        if (!mt.find()) {
            return 0;
        }
        java.util.Calendar c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
        c.clear();
        c.set(Integer.parseInt(mt.group(1)), Integer.parseInt(mt.group(2)) - 1, Integer.parseInt(mt.group(3)),
                Integer.parseInt(mt.group(4)), Integer.parseInt(mt.group(5)), Integer.parseInt(mt.group(6)));
        long v = c.getTimeInMillis() / 1000;
        String z = mt.group(7);
        if (z != null && !z.equals("Z")) {
            String d = z.substring(1).replace(":", "");
            int oh = Integer.parseInt(d.substring(0, 2));
            int om = d.length() >= 4 ? Integer.parseInt(d.substring(2, 4)) : 0;
            v -= (z.charAt(0) == '+' ? 1 : -1) * (oh * 3600L + om * 60L);
        }
        return v;
    }

    private static String plain(String s) {
        String r = s == null ? "" : unescape(s);
        return r == null ? s : r; // not well-formed: as it is
    }

    private static boolean isSpace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }
}
