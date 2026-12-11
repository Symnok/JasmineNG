package ru.ivansuper.jasmin.icq;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Open OSCAR Upload (after QipIM): photos, sound and video the way the Jimm app sends them
 * (https://jimm.online/developers). The file is uploaded to the service's site over HTTPS and the contact gets an
 * ordinary message that is only its link, https://site/f/&lt;id&gt;. Only the two people can open it, so reading
 * needs the profile's UIN and password too. All calls block.
 */
@android.annotation.TargetApi(21)
public final class OscarUpload {
    /** A media message as Jimm recognises it, on any site: a photo (p), a voice message (v) or a video note (c). Group 1: a sender name, 2: the site, 3: the id. */
    private static final Pattern MEDIA = Pattern.compile(
            "(?i)(?:([^\\r\\n]{1,80}?): )?https://([a-z0-9.-]+(?::[0-9]{1,5})?)/f/([pvc][0-9a-f]{32})");
    private static final Pattern ID = Pattern.compile("[pvc][0-9a-f]{32}");
    public static final long MAX_SIZE = 10L * 1024 * 1024;
    private static final long BACK_OFF_MS = 60000;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    /** Passwords and photos only go over HTTPS. Changed only by the desktop test. */
    static String scheme = "https://";
    static long pollMs = 1500;
    static long readyTimeoutMs = 60000;

    /** Keeps the sign-in tokens (30 days) between runs; null = only in memory. */
    public interface TokenStore {
        String get(String uin);

        void put(String uin, String token);
    }

    public static volatile TokenStore store;

    public interface Progress {
        /** Bytes sent so far; false = stop. */
        boolean sent(long bytes);
    }

    /** The profile's UIN is not registered on the site: photos cannot go this way. */
    public static final class NoAccountException extends IOException {
        NoAccountException() {
            super("This UIN has no account on the upload site");
        }
    }

    private static final Map<String, String> tokens = new HashMap<>();
    /** A refused sign-in: uin -> when, and what it said (the site allows 10 tries a minute). */
    private static final Map<String, Long> refusedAt = new HashMap<>();
    private static final Map<String, IOException> refusedWhy = new HashMap<>();

    private OscarUpload() {
    }

    // ------------------------------------------------------------------ messages

    private static Matcher match(String text) {
        if (text == null || text.length() > 300) {
            return null;
        }
        String t = text.trim();
        Matcher m = MEDIA.matcher(t);
        return m.matches() ? m : null;
    }

    /** The id of a message that is a photo (p...), a voice message (v...) or a video note (c...) on an upload site, else null. */
    public static String mediaId(String text) {
        Matcher m = match(text);
        return m == null ? null : m.group(3).toLowerCase(java.util.Locale.US);
    }

    /** 'p' photo, 'v' voice message, 'c' video note, 0 = the text is no such message. */
    public static char mediaKind(String text) {
        String id = mediaId(text);
        return id == null ? 0 : id.charAt(0);
    }

    /** The sender name before the link of such a message; "" = none. */
    public static String mediaSender(String text) {
        Matcher m = match(text);
        return m == null || m.group(1) == null ? "" : m.group(1);
    }

    /** The site such a message's file is on; "" = not such a message. */
    public static String mediaSite(String text) {
        Matcher m = match(text);
        return m == null ? "" : site(m.group(2));
    }

    public static String link(String site, String id) {
        return "https://" + site + "/f/" + id;
    }

    /** One name for a site's addresses: lower case, no www.; jimm.fun is jimm.online. */
    private static String site(String host) {
        String h = host.toLowerCase(java.util.Locale.ROOT);
        if (h.startsWith("www.")) {
            h = h.substring(4);
        }
        return h.equals("jimm.fun") ? "jimm.online" : h;
    }

    /**
     * The upload site of a profile; null = Open OSCAR Upload is off. With no address entered it is the one that
     * belongs to the profile's own OSCAR server: the password goes to nobody the profile does not sign in to anyway.
     */
    public static String siteOf(OscarNetwork n) {
        if (n == null || !n.openUpload) {
            return null;
        }
        String h = n.uploadServer == null ? "" : n.uploadServer.trim().toLowerCase(java.util.Locale.ROOT);
        int p = h.indexOf("://");
        if (p >= 0) {
            h = h.substring(p + 3);
        }
        p = h.indexOf('/');
        if (p >= 0) {
            h = h.substring(0, p);
        }
        if (h.length() == 0) {
            h = n.getServer().trim().toLowerCase(java.util.Locale.ROOT);
            if (h.endsWith(".jimm.online")) {
                h = "jimm.online";
            }
        }
        return h.length() == 0 ? null : site(h);
    }

    /** What the site can take a file as, by its content: {kind, MIME type}; null = not at all, or over 10 MB. */
    public static String[] mediaType(File f) {
        if (f == null || f.length() == 0 || f.length() > MAX_SIZE) {
            return null;
        }
        byte[] b = new byte[12];
        try (java.io.DataInputStream in = new java.io.DataInputStream(new FileInputStream(f))) {
            in.readFully(b);
        } catch (IOException e) {
            return null;
        }
        int b0 = b[0] & 0xFF, b1 = b[1] & 0xFF;
        if (b0 == 0xFF && b1 == 0xD8 && (b[2] & 0xFF) == 0xFF) {
            return new String[]{"photo", "image/jpeg"};
        }
        if (b0 == 0x89 && tag(b, 1, "PNG")) {
            return new String[]{"photo", "image/png"};
        }
        if (tag(b, 0, "RIFF") && tag(b, 8, "WEBP")) {
            return new String[]{"photo", "image/webp"};
        }
        if (tag(b, 0, "ID3")) {
            return new String[]{"voice", "audio/mpeg"};
        }
        if (b0 == 0xFF && (b1 & 0xF6) == 0xF0) {
            return new String[]{"voice", "audio/aac"};
        }
        if (b0 == 0xFF && (b1 & 0xE0) == 0xE0 && (b1 & 0x06) != 0) {
            return new String[]{"voice", "audio/mpeg"};
        }
        if (tag(b, 4, "ftyp")) {
            String tracks = tag(b, 8, "M4A") || tag(b, 8, "M4B") ? "soun" : tracks(f);
            if (tracks.contains("vide")) {
                return new String[]{"video_note", tag(b, 8, "qt") ? "video/quicktime" : "video/mp4"};
            }
            if (tracks.contains("soun")) {
                return new String[]{"voice", "audio/mp4"};
            }
        }
        return null;
    }

    private static boolean tag(byte[] b, int at, String s) {
        for (int i = 0; i < s.length(); i++) {
            if (at + i >= b.length || b[at + i] != s.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    /** The kinds of tracks in an MP4/MOV file ("vide", "soun"...), from its index (the moov box). */
    private static String tracks(File f) {
        StringBuilder o = new StringBuilder();
        try (java.io.RandomAccessFile in = new java.io.RandomAccessFile(f, "r")) {
            long pos = 0, len = in.length();
            while (pos + 8 <= len) {
                in.seek(pos);
                long size = in.readInt() & 0xFFFFFFFFL;
                byte[] type = new byte[4];
                in.readFully(type);
                int head = 8;
                if (size == 1) {
                    size = in.readLong();
                    head = 16;
                } else if (size == 0) {
                    size = len - pos;
                }
                if (size < head || size > len - pos) {
                    break;
                }
                if (tag(type, 0, "moov")) {
                    byte[] moov = new byte[(int) (size - head)];   // the file is at most 10 MB
                    in.readFully(moov);
                    for (int i = 0; i + 16 <= moov.length; i++) {
                        if (moov[i] == 'h' && tag(moov, i, "hdlr")) {
                            o.append(new String(moov, i + 12, 4, UTF8)).append(' ');
                        }
                    }
                }
                pos += size;
            }
        } catch (IOException e) {
            return "";
        }
        return o.toString();
    }

    // ------------------------------------------------------------------ the site

    /** Uploads a photo, a voice message or a video note for one contact and waits until the site has processed it; returns its id. */
    public static String uploadMedia(String site, String uin, String password, String toUin, File file, Progress p) throws IOException {
        String[] type = mediaType(file);
        if (type == null) {
            throw new IOException("The upload site does not take this file");
        }
        Reply r = upload(site, token(site, uin, password), toUin, file, type, p);
        if (r.code == 401) { // the token has expired
            r = upload(site, renew(site, uin, password), toUin, file, type, p);
        }
        if (r.code == 403) {
            throw new NoAccountException();
        }
        r.check("Upload");
        String id = field(r.body, "id");
        if (id == null || !ID.matcher(id).matches()) {
            throw new IOException("Upload: unexpected answer");
        }
        long end = System.currentTimeMillis() + readyTimeoutMs * (type[0].equals("photo") ? 1 : 4); // sound and video take longer
        String status = field(r.body, "status");
        while (!"ready".equals(status)) {
            if ("failed".equals(status) || "expired".equals(status)) {
                throw new IOException(site + " could not process the file");
            }
            if (System.currentTimeMillis() > end) {
                throw new IOException(site + " did not finish processing the file");
            }
            if (p != null && !p.sent(file.length())) {
                throw new IOException("cancelled");
            }
            pause();
            Reply m = get(site, "/api/app/files/" + id + "/meta", token(site, uin, password));
            if (m.code / 100 == 2) {
                status = field(m.body, "status");
            } else if (m.code != 404 && m.code != 429 && m.code / 100 != 5) { // 404: not ready yet
                m.check("Status");
            }
        }
        return id;
    }

    /**
     * Downloads a file into {@code to}: {@code what} "" = itself, "?format=jpeg" = a photo as JPEG, "/preview?format=jpeg" =
     * a small picture of it; false = not for this UIN (or no such file).
     */
    public static boolean download(String site, String uin, String password, String id, String what, File to, long max) throws IOException {
        if (!ID.matcher(id).matches()) {
            return false;
        }
        String path = "/api/app/files/" + id;
        String t = token(site, uin, password);
        Reply m = get(site, path + "/meta", t);
        if (m.code == 401) {
            t = renew(site, uin, password);
            m = get(site, path + "/meta", t);
        }
        long end = System.currentTimeMillis() + readyTimeoutMs / 2;
        while (m.code / 100 == 2 && "processing".equals(field(m.body, "status")) && System.currentTimeMillis() < end) {
            pause();
            m = get(site, path + "/meta", t);
        }
        if (m.code == 403 || m.code == 404) {
            return false;
        }
        m.check("File");
        if (!"ready".equals(field(m.body, "status"))) {
            return false; // failed or expired
        }
        HttpURLConnection c = open(site, path + what, t);
        File part = new File(to.getPath() + ".part");
        try {
            int code = c.getResponseCode();
            if (code != 200) {
                return false;
            }
            File dir = to.getParentFile();
            if (dir != null) {
                dir.mkdirs();
            }
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(part)) {
                byte[] buf = new byte[32768];
                long total = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > max) {
                        return false;
                    }
                    out.write(buf, 0, n);
                }
            }
            return part.renameTo(to);
        } finally {
            part.delete();
            c.disconnect();
        }
    }

    /**
     * Deletes a file this UIN sent from the site, for both people; false = the site has no such file of it
     * (deleted before, expired, or somebody else's).
     */
    public static boolean delete(String site, String uin, String password, String id) throws IOException {
        if (!ID.matcher(id).matches()) {
            return false;
        }
        Reply r = deleteOnce(site, id, token(site, uin, password));
        if (r.code == 401) {
            r = deleteOnce(site, id, renew(site, uin, password));
        }
        if (r.code == 404) {
            return false;
        }
        r.check("Delete");
        return true;
    }

    private static Reply deleteOnce(String site, String id, String token) throws IOException {
        HttpURLConnection c = open(site, "/api/app/files/" + id, token);
        try {
            c.setRequestMethod("DELETE");
            return new Reply(c, site);
        } finally {
            c.disconnect();
        }
    }

    /** The site did not take the UIN and the password. */
    public static final class LoginException extends IOException {
        LoginException(String why) {
            super(why);
        }
    }

    /** The site has no such service for us. */
    public static final class RefusedException extends IOException {
        public final int code;

        RefusedException(String site, int code) {
            super(site + ": error " + code);
            this.code = code;
        }
    }

    /**
     * The relay (TURN server) jimm.online gives its own app for voice calls, as its JSON answer.
     * @param fresh sign in anew, whatever is remembered of earlier times
     */
    public static String callRelay(String site, String uin, String password, boolean fresh) throws IOException {
        if (fresh) {
            synchronized (OscarUpload.class) {
                refusedAt.remove(uin + "@" + site);
            }
        }
        String t = fresh ? renew(site, uin, password) : token(site, uin, password);
        Reply r = get(site, "/api/app/calls/turn", t);
        if (r.code == 401 && !fresh) {
            r = get(site, "/api/app/calls/turn", renew(site, uin, password));
        }
        if (r.code / 100 != 2) {
            throw new RefusedException(site, r.code);
        }
        return r.body;
    }

    // ------------------------------------------------------------------ sign-in

    private static synchronized String token(String site, String uin, String password) throws IOException {
        String key = uin + "@" + site;
        String t = tokens.get(key);
        if (t == null && store != null) {
            t = store.get(key);
        }
        if (t == null || t.length() == 0) {
            return renew(site, uin, password);
        }
        tokens.put(key, t);
        return t;
    }

    private static synchronized String renew(String site, String uin, String password) throws IOException {
        String key = uin + "@" + site;
        Long at = refusedAt.get(key);
        if (at != null && System.currentTimeMillis() - at < BACK_OFF_MS) {
            throw refusedWhy.get(key);
        }
        keep(key, "");
        HttpURLConnection c = open(site, "/api/auth/login", null);
        Reply r;
        try {
            byte[] body = ("{\"nick\":" + quote(uin) + ",\"pass\":" + quote(password) + "}").getBytes(UTF8);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = c.getOutputStream()) {
                out.write(body);
            }
            r = new Reply(c, site);
        } finally {
            c.disconnect();
        }
        String t = r.code / 100 == 2 ? field(r.body, "token") : null;
        if (t != null && t.length() > 0) {
            refusedAt.remove(key);
            keep(key, t);
            return t;
        }
        IOException why = r.code == 403 ? new NoAccountException()
                : r.code == 422 ? new LoginException(site + ": wrong UIN or password")
                : new IOException(r.code == 429 ? site + ": too many sign-ins, try again in a minute" : site + " sign-in: error " + r.code);
        refusedAt.put(key, System.currentTimeMillis());
        refusedWhy.put(key, why);
        throw why;
    }

    private static void keep(String uin, String t) {
        if (t.length() == 0) {
            tokens.remove(uin);
        } else {
            tokens.put(uin, t);
        }
        if (store != null) {
            store.put(uin, t);
        }
    }

    /** The desktop test starts over. */
    static synchronized void forget() {
        tokens.clear();
        refusedAt.clear();
        refusedWhy.clear();
    }

    // ------------------------------------------------------------------ HTTP

    private static final class Reply {
        final String site;
        final int code;
        final String body;

        Reply(HttpURLConnection c, String site) throws IOException {
            this.site = site;
            code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            if (in != null) {
                try {
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) > 0 && bo.size() < 65536) {
                        bo.write(buf, 0, n);
                    }
                } finally {
                    in.close();
                }
            }
            body = new String(bo.toByteArray(), UTF8);
        }

        void check(String what) throws IOException {
            if (code / 100 != 2) {
                String m = code == 413 ? "the file is over 10 MB"
                        : code == 429 ? "the storage is full, or too many files at once" : field(body, "message");
                throw new IOException(site + ": " + (m == null || m.length() == 0 ? what + " error " + code : m));
            }
        }
    }

    private static HttpURLConnection open(String site, String path, String token) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(scheme + site + path).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(60000);
        c.setInstanceFollowRedirects(false); // the token and the password stay with jimm.online
        c.setUseCaches(false);
        c.setRequestProperty("Accept", path.endsWith("=jpeg") ? "image/jpeg" : path.matches("/api/app/files/[pvc][0-9a-f]{32}") ? "*/*" : "application/json");
        c.setRequestProperty("User-Agent", "JasmineNG");
        if (token != null) {
            c.setRequestProperty("Authorization", "Bearer " + token);
        }
        return c;
    }

    private static Reply get(String site, String path, String token) throws IOException {
        HttpURLConnection c = open(site, path, token);
        try {
            return new Reply(c, site);
        } finally {
            c.disconnect();
        }
    }

    private static Reply upload(String site, String token, String toUin, File file, String[] type, Progress p) throws IOException {
        String b = "jasmine" + Long.toHexString(System.nanoTime()) + Long.toHexString(Double.doubleToLongBits(Math.random()));
        // the file's own name is not told to the site
        String ext = type[1].substring(type[1].indexOf('/') + 1);
        String name = type[0] + "." + (type[1].equals("image/jpeg") ? "jpg" : type[1].equals("audio/mp4") ? "m4a"
                : type[1].equals("audio/mpeg") ? "mp3" : ext.equals("quicktime") ? "mov" : ext);
        byte[] head = (part(b, "kind", type[0]) + part(b, "recipient_uin", toUin)
                + "--" + b + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + name + "\"\r\nContent-Type: "
                + type[1] + "\r\n\r\n").getBytes(UTF8);
        byte[] tail = ("\r\n--" + b + "--\r\n").getBytes(UTF8);
        HttpURLConnection c = open(site, "/api/app/files", token);
        try {
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + b);
            c.setFixedLengthStreamingMode(head.length + file.length() + tail.length);
            try (OutputStream out = c.getOutputStream(); InputStream in = new FileInputStream(file)) {
                out.write(head);
                byte[] buf = new byte[16384];
                long total = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    total += n;
                    if (p != null && !p.sent(total)) {
                        throw new IOException("cancelled");
                    }
                }
                out.write(tail);
            }
            return new Reply(c, site);
        } finally {
            c.disconnect();
        }
    }

    private static String part(String boundary, String name, String value) {
        return "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n";
    }

    private static void pause() throws IOException {
        try {
            Thread.sleep(pollMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("stopped");
        }
    }

    // ------------------------------------------------------------------ JSON (a few string fields only)

    /** The first string field of this name in a JSON answer; null = none. */
    static String field(String json, String name) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(name) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(json);
        if (!m.find()) {
            return null;
        }
        String s = m.group(1);
        StringBuilder o = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch != '\\' || i + 1 >= s.length()) {
                o.append(ch);
                continue;
            }
            ch = s.charAt(++i);
            if (ch == 'u' && i + 4 < s.length()) {
                try {
                    o.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                    i += 4;
                } catch (NumberFormatException e) {
                    o.append('?');
                }
            } else {
                o.append(ch == 'n' ? '\n' : ch == 't' ? '\t' : ch == 'r' ? '\r' : ch);
            }
        }
        return o.toString();
    }

    static String quote(String s) {
        StringBuilder o = new StringBuilder("\"");
        for (char ch : (s == null ? "" : s).toCharArray()) {
            if (ch == '"' || ch == '\\') {
                o.append('\\').append(ch);
            } else if (ch < 0x20) {
                o.append(String.format(java.util.Locale.US, "\\u%04x", (int) ch));
            } else {
                o.append(ch);
            }
        }
        return o.append('"').toString();
    }
}
