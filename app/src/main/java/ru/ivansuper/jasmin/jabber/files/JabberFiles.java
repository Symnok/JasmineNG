package ru.ivansuper.jasmin.jabber.files;

import android.annotation.TargetApi;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.SoftReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.crypto.Cipher;
import javax.crypto.CipherOutputStream;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import ru.ivansuper.jasmin.HistoryItem;
import ru.ivansuper.jasmin.R;
import ru.ivansuper.jasmin.icq.FileTransfer.IntentSpan;
import ru.ivansuper.jasmin.icq.FileTransfer.JasmineFileProvider;
import ru.ivansuper.jasmin.icq.ICQContact;
import ru.ivansuper.jasmin.icq.ICQProfile;
import ru.ivansuper.jasmin.icq.OscarUpload;
import ru.ivansuper.jasmin.jabber.JContact;
import ru.ivansuper.jasmin.jabber.JExtras;
import ru.ivansuper.jasmin.jabber.omemo.XmlStream;
import ru.ivansuper.jasmin.locale.Locale;
import ru.ivansuper.jasmin.protocols.IMProfile;
import ru.ivansuper.jasmin.resources;
import ru.ivansuper.jasmin.utilities;

/**
 * Attachments in Jabber chats (after QipIM's JabberFiles): a file goes to the server's HTTP upload service
 * (XEP-0363) and its link to the contact; in an OMEMO chat the file is AES-256-GCM encrypted first and the
 * aesgcm:// link, which holds the key, goes in an OMEMO message (XEP-0454). A message that is a file link gets a
 * line with the file's name under it: a tap downloads the file, the next one opens it; pictures are shown.
 */
@TargetApi(21)
public final class JabberFiles {
    private static final String TAG = "jasmin/jabberfiles";
    private static final long MAX_FILE = 100L << 20;
    /** Encrypted files are decrypted in memory. */
    private static final long MAX_AESGCM = 25L << 20;
    private static final ExecutorService worker = Executors.newFixedThreadPool(2);
    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static final Set<String> busy = new HashSet<>();
    private static final Set<String> failed = new HashSet<>();
    /** Being downloaded, but the message was deleted meanwhile. */
    private static final Set<String> dropped = new HashSet<>();
    private static final Set<String> decoding = new HashSet<>();
    private static final Map<String, SoftReference<Bitmap>> pictures = new HashMap<>();
    /** The message views on the screen and the link each one shows (main thread). */
    private static final Map<View, String> bound = new WeakHashMap<>();

    private JabberFiles() {
    }

    // ------------------------------------------------------------------ links

    /** The file link of a message: its last line, when that is a link to a name with an extension; else null. */
    public static String fileLink(String text) {
        if (text == null) {
            return null;
        }
        String t = text.trim();
        String last = t.substring(t.lastIndexOf('\n') + 1).trim();
        String l = last.toLowerCase();
        if (!(l.startsWith("https://") || l.startsWith("http://") || l.startsWith("aesgcm://")) || l.indexOf(' ') >= 0) {
            return null;
        }
        if (l.startsWith("aesgcm://")) {
            return last;
        }
        if (last.indexOf('/', last.indexOf("://") + 3) < 0) {
            return null; // only a host name
        }
        String name = nameOf(last);
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot == name.length() - 1 || name.length() - dot > 6) {
            return null;
        }
        String ext = name.substring(dot + 1).toLowerCase();
        return ext.matches("html?|php|aspx?|jsp") ? null : last;
    }

    /** The link of an ICQ message that is a file on an upload site we have a profile on, else null. */
    private static String icqLink(HistoryItem hst) {
        String id = hst.contact == null || hst.isFileMessage || hst.isXtrazMessage || hst.isAuthMessage ? null : OscarUpload.mediaId(hst.message);
        if (id == null) {
            return null;
        }
        String site = OscarUpload.mediaSite(hst.message);
        return uploadProfiles(site).isEmpty() ? null : OscarUpload.link(site, id);
    }

    /** The ICQ profiles that use this upload site: only their logins may go there. */
    private static List<ICQProfile> uploadProfiles(String site) {
        List<ICQProfile> out = new ArrayList<>();
        if (resources.service != null && resources.service.profiles != null) {
            for (IMProfile p : new ArrayList<>(resources.service.profiles.getProfiles())) {
                if (p instanceof ICQProfile && site.equals(OscarUpload.siteOf(((ICQProfile) p).network))) {
                    out.add((ICQProfile) p);
                }
            }
        }
        return out;
    }

    private static String nameOf(String url) {
        char kind = OscarUpload.mediaKind(url);
        if (kind != 0) {
            return kind == 'p' ? "photo.jpg" : kind == 'v' ? "voice.m4a" : "video.mp4";
        }
        String path = url.split("[#?]", 2)[0];
        String last = path.substring(path.lastIndexOf('/') + 1);
        try {
            last = URLDecoder.decode(last, "UTF-8");
        } catch (Exception ignored) {
        }
        return safe(last);
    }

    private static String safe(String name) {
        String s = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        if (s.length() > 80) {
            s = s.substring(s.length() - 80);
        }
        return s.length() == 0 || s.matches("\\.+") ? "file" : s;
    }

    private static boolean isPicture(String url) {
        return nameOf(url).toLowerCase().matches(".*\\.(jpe?g|png|gif|webp|bmp)");
    }

    /** Where the file of a link is kept once downloaded. */
    private static File fileOf(String url) {
        if (OscarUpload.mediaKind(url) != 0) {
            return new File(resources.JASMINE_INCOMING_FILES_PATH + "ICQ/" + OscarUpload.mediaId(url) + "_" + nameOf(url));
        }
        return new File(resources.JASMINE_INCOMING_FILES_PATH + "Jabber/" + Integer.toHexString(url.hashCode())
                + Integer.toHexString(url.length()) + "_" + nameOf(url));
    }

    // ------------------------------------------------------------------ deleting

    /** The link of the file an ICQ message brought, also when no profile uses its site any more. */
    private static String icqFileLink(HistoryItem hst) {
        String id = hst.contact == null || hst.isXtrazMessage || hst.isAuthMessage ? null : OscarUpload.mediaId(hst.message);
        return id == null ? null : OscarUpload.link(OscarUpload.mediaSite(hst.message), id);
    }

    /** The files an ICQ message put on this phone that are still there. Not the originals of what was sent. */
    public static List<File> icqFiles(HistoryItem hst) {
        java.util.LinkedHashSet<File> all = new java.util.LinkedHashSet<>();
        String url = icqFileLink(hst);
        if (url != null) {
            all.add(fileOf(url));
        }
        if (hst.files != null) {
            all.addAll(hst.files);
        } else if (hst.contact != null && hst.message != null && hst.direction == 1) {
            // a received file's message of an earlier run is only text: the names, then the folder
            String folder = resources.JASMINE_INCOMING_FILES_PATH + hst.contact.profile.ID + "/from_" + hst.contact.ID + "/";
            if (hst.message.trim().endsWith(" " + folder)) {
                for (String line : hst.message.split("\n")) {
                    if (line.length() > 0 && line.equals(safe(line))) {
                        all.add(new File(folder + line));
                    }
                }
            }
        }
        List<File> out = new ArrayList<>();
        for (File f : all) {
            if (f != null && f.isFile()) {
                out.add(f);
            }
        }
        return out;
    }

    /** Deletes those files; false when one is still there. */
    public static boolean deleteIcqFiles(HistoryItem hst) {
        boolean ok = true;
        for (File f : icqFiles(hst)) {
            ok &= f.delete();
        }
        String url = icqFileLink(hst);
        if (url != null) {
            synchronized (busy) {
                if (busy.contains(url)) {
                    dropped.add(url);
                }
            }
            synchronized (pictures) {
                pictures.remove(url);
                decoding.remove(url);
            }
            changed(url); // another message may show the same file
        }
        return ok;
    }

    /** Asks, then deletes an ICQ message and its files from this phone. */
    public static void askDelete(final Activity act, final HistoryItem hst, final Runnable done) {
        StringBuilder text = new StringBuilder(Locale.getString("s_delete_message_ask"));
        List<File> files = icqFiles(hst);
        if (!files.isEmpty()) {
            text.append("\n\n").append(Locale.getString("s_delete_message_file"));
            for (File f : files) {
                text.append("\n").append(f.getName());
            }
        }
        int pad = (int) (6 * act.getResources().getDisplayMetrics().density);
        android.widget.LinearLayout box = new android.widget.LinearLayout(act);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        TextView info = new TextView(act);
        info.setText(text);
        info.setTextColor(-1);
        info.setTextSize(16.0f);
        info.setPadding(pad, pad, pad, pad);
        box.addView(info);
        final String url = sentFile(hst);
        final android.widget.CheckBox server = url == null ? null : new ru.ivansuper.jasmin.ui.MCheckBox(act);
        if (server != null) {
            server.setText(Locale.getString("s_delete_message_server"));
            box.addView(server);
        }
        final android.app.Dialog[] d = new android.app.Dialog[1];
        d[0] = ru.ivansuper.jasmin.dialogs.DialogBuilder.createYesNo(act, box, 0, Locale.getString("s_delete_message"),
                Locale.getString("s_yes"), Locale.getString("s_no"), new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        d[0].dismiss();
                        if (server != null && server.isChecked()) {
                            deleteOnServer(act, hst, url, done);
                        } else {
                            deleteHere(hst, done);
                        }
                    }
                }, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        d[0].dismiss();
                    }
                }, false);
        d[0].show();
    }

    /** The link of a file we sent through the upload site of this very account, else null: only that one can be deleted there. */
    private static String sentFile(HistoryItem hst) {
        String url = !JExtras.OMEMO || hst.direction != 0 ? null : icqFileLink(hst);
        return url != null && OscarUpload.mediaSite(url).equals(OscarUpload.siteOf(hst.contact.profile.network)) ? url : null;
    }

    private static void deleteHere(HistoryItem hst, Runnable done) {
        boolean gone = deleteIcqFiles(hst);
        hst.contact.deleteMessage(hst);
        resources.service.handleChatNeedRebuild(hst.contact);
        done.run();
        if (!gone) {
            resources.service.showToast(Locale.getString("s_delete_message_failed"), 1);
        }
    }

    /** First from the site, then here; when the site cannot be reached or refuses, all stays, to be tried again. */
    private static void deleteOnServer(final Activity act, final HistoryItem hst, final String url, final Runnable done) {
        final android.app.Dialog progress = ru.ivansuper.jasmin.dialogs.DialogBuilder.createProgress(act, Locale.getString("s_please_wait"), false);
        progress.show();
        final ICQProfile p = hst.contact.profile;
        worker.execute(() -> {
            String said = null;
            boolean ok = true;
            try {
                if (!OscarUpload.delete(OscarUpload.mediaSite(url), p.ID, p.password, OscarUpload.mediaId(url))) {
                    said = Locale.getString("s_delete_message_not_there");
                }
            } catch (Throwable e) {
                Log.w(TAG, "deleting from the site: " + e);
                ok = false;
                said = Locale.getString("s_delete_message_not_server") + "\n" + e.getMessage();
            }
            final boolean deleted = ok;
            final String toast = said;
            ui.post(() -> {
                try {
                    progress.dismiss();
                } catch (Exception ignored) { // its screen is gone
                }
                if (deleted) {
                    deleteHere(hst, done);
                }
                if (toast != null) {
                    resources.service.showToast(toast, 1);
                }
            });
        });
    }

    // ------------------------------------------------------------------ the chat

    /** Shows (or hides) the file line and the picture of a message. Main thread. */
    public static void bind(View msg, HistoryItem hst) {
        TextView line = msg.findViewById(R.id.msg_file);
        ImageView picture = msg.findViewById(R.id.msg_file_picture);
        String url = JExtras.OMEMO && hst.jcontact != null && hst.jtransfer == null ? fileLink(hst.message) : null;
        if (url == null && JExtras.OMEMO) {
            url = icqLink(hst);
        }
        if (url == null) {
            bound.remove(msg);
            line.setVisibility(View.GONE);
            picture.setVisibility(View.GONE);
            picture.setImageBitmap(null);
            return;
        }
        bound.put(msg, url);
        ru.ivansuper.jasmin.ui.MyTextView text = msg.findViewById(R.id.msg_text);
        line.setTextSize(ru.ivansuper.jasmin.Preferences.PreferenceTable.chatTextSize);
        line.setTextColor(text.getTextColor());
        if (OscarUpload.mediaKind(url) != 0 && OscarUpload.mediaSender(hst.message).length() == 0
                || url.startsWith("aesgcm://") && hst.message.trim().equals(url)) {
            text.setVisibility(View.GONE); // the link is only a key and noise
        }
        refresh(msg, url);
    }

    private static void refresh(final View msg, final String url) {
        TextView line = msg.findViewById(R.id.msg_file);
        ImageView picture = msg.findViewById(R.id.msg_file_picture);
        boolean working, broken;
        synchronized (busy) {
            working = busy.contains(url);
            broken = failed.contains(url);
        }
        File f = fileOf(url);
        boolean here = f.isFile();
        String state = working ? "s_jf_downloading" : here ? "s_jf_open" : broken ? "s_jf_failed" : "s_jf_tap";
        line.setText("📎 " + nameOf(url) + (here ? " (" + size(f.length()) + ")" : "") + "\n" + Locale.getString(state));
        line.setVisibility(View.VISIBLE);
        View.OnClickListener tap = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tap(v, url);
            }
        };
        line.setOnClickListener(tap);
        Bitmap b = here && isPicture(url) ? picture(url, f) : null;
        picture.setImageBitmap(b);
        picture.setVisibility(b == null ? View.GONE : View.VISIBLE);
        picture.setOnClickListener(tap);
        // a long press is one on the message, as beside the file: its menu
        View.OnLongClickListener menu = new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                android.view.ViewParent list = msg.getParent();
                if (!(list instanceof android.widget.ListView)) {
                    return false;
                }
                android.widget.ListView l = (android.widget.ListView) list;
                int at = l.getPositionForView(msg);
                if (at < 0 || l.getOnItemLongClickListener() == null) {
                    return false;
                }
                l.getOnItemLongClickListener().onItemLongClick(l, msg, at, l.getItemIdAtPosition(at));
                return true;
            }
        };
        line.setOnLongClickListener(menu);
        picture.setOnLongClickListener(menu);
    }

    private static String size(long n) {
        return n < 1024 ? n + " B" : n < 1 << 20 ? (n + 512) / 1024 + " KB" : n * 10 / (1 << 20) / 10.0 + " MB";
    }

    private static void tap(View v, final String url) {
        final File f = fileOf(url);
        if (f.isFile()) {
            new IntentSpan(f.getAbsolutePath()).onClick(v);
            return;
        }
        synchronized (busy) {
            if (!busy.add(url)) {
                return;
            }
            failed.remove(url);
            dropped.remove(url);
        }
        changed(url);
        worker.execute(() -> {
            boolean ok = false;
            try {
                fetch(url, f);
                ok = true;
            } catch (Throwable e) { // a big encrypted file may also run out of memory
                Log.w(TAG, "download failed: " + e);
            }
            synchronized (busy) {
                busy.remove(url);
                if (dropped.remove(url)) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
                if (!ok) {
                    failed.add(url);
                }
            }
            changed(url);
        });
    }

    private static void changed(final String url) {
        ui.post(() -> {
            for (Map.Entry<View, String> e : new HashMap<>(bound).entrySet()) {
                if (url.equals(e.getValue())) {
                    refresh(e.getKey(), url);
                }
            }
        });
    }

    /** The decoded picture, or null until it is ready (the message is drawn again then). */
    private static Bitmap picture(final String url, final File f) {
        synchronized (pictures) {
            SoftReference<Bitmap> r = pictures.get(url);
            Bitmap b = r == null ? null : r.get();
            if (b != null) {
                return b;
            }
            if (!decoding.add(url)) {
                return null;
            }
        }
        worker.execute(() -> {
            Bitmap b = null;
            try {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(f.getPath(), o);
                int sample = 1;
                while (o.outWidth / sample > 1200 || o.outHeight / sample > 1200) {
                    sample *= 2;
                }
                o.inJustDecodeBounds = false;
                o.inSampleSize = sample;
                b = BitmapFactory.decodeFile(f.getPath(), o);
            } catch (Throwable e) {
                Log.w(TAG, "picture: " + e);
            }
            if (b == null) {
                return; // stays in "decoding": not tried again
            }
            synchronized (pictures) {
                pictures.put(url, new SoftReference<>(b));
                decoding.remove(url);
            }
            changed(url);
        });
        return null;
    }

    // ------------------------------------------------------------------ download

    private static void fetch(String url, File to) throws Exception {
        File part = new File(to.getPath() + ".part");
        //noinspection ResultOfMethodCallIgnored
        to.getParentFile().mkdirs();
        try {
            if (OscarUpload.mediaKind(url) != 0) {
                fetchIcq(url, part);
            } else if (!url.toLowerCase().startsWith("aesgcm://")) {
                get(url, new FileOutputStream(part), MAX_FILE);
            } else {
                int hash = url.indexOf('#');
                byte[] frag = hash < 0 ? null : hex(url.substring(hash + 1));
                if (frag == null || frag.length < 44) {
                    throw new IOException("aesgcm link without a key");
                }
                ByteArrayOutputStream data = new ByteArrayOutputStream();
                get("https://" + url.substring(9, hash), data, MAX_AESGCM);
                int iv = frag.length - 32;
                Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(frag, iv, 32, "AES"), new GCMParameterSpec(128, frag, 0, iv));
                byte[] plain = c.doFinal(data.toByteArray());
                OutputStream out = new FileOutputStream(part);
                try {
                    out.write(plain);
                } finally {
                    out.close();
                }
            }
            if (!part.renameTo(to)) {
                throw new IOException("cannot write " + to);
            }
        } finally {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
        }
    }

    private static void fetchIcq(String url, File to) throws IOException {
        IOException why = null;
        String site = OscarUpload.mediaSite(url), what = OscarUpload.mediaKind(url) == 'p' ? "?format=jpeg" : "";
        for (ICQProfile p : uploadProfiles(site)) {
            try {
                if (OscarUpload.download(site, p.ID, p.password, OscarUpload.mediaId(url), what, to, 2 * OscarUpload.MAX_SIZE)) {
                    return;
                }
            } catch (IOException e) {
                why = e;
            }
        }
        throw why != null ? why : new IOException("not available");
    }

    private static void get(String url, OutputStream out, long max) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(20000);
            c.setReadTimeout(30000);
            if (c.getResponseCode() != 200) {
                throw new IOException("HTTP " + c.getResponseCode());
            }
            pump(c.getInputStream(), out, max);
        } finally {
            out.close();
            c.disconnect();
        }
    }

    private static byte[] hex(String h) {
        if (!h.matches("([0-9a-fA-F]{2})+")) {
            return null;
        }
        byte[] out = new byte[h.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        }
        return out;
    }

    // ------------------------------------------------------------------ sending

    /** Opens the system's file picker. */
    public static void pick(Activity a, int requestCode) {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("*/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            a.startActivityForResult(Intent.createChooser(i, null), requestCode);
        } catch (Exception e) {
            resources.service.showToast(e.getMessage(), 1);
        }
    }

    /** The site the files of this contact's chat go through; null = none. */
    public static String icqSite(ICQContact c) {
        return JExtras.OMEMO && utilities.isUIN(c.ID) ? OscarUpload.siteOf(c.profile.network) : null;
    }

    /** Uploads the picked file to the ICQ network's site and sends its link to the contact. */
    public static void send(Context context, final ICQContact to, final Uri uri) {
        final Context app = context.getApplicationContext();
        final String site = icqSite(to);
        if (site == null) {
            return;
        }
        resources.service.showToast(Locale.getString("s_jf_sending"), 0);
        worker.execute(() -> {
            final File file = new File(app.getCacheDir(), "upload" + System.nanoTime());
            try {
                copy(app, uri, file, OscarUpload.MAX_SIZE);
                if (OscarUpload.mediaType(file) == null) {
                    throw new IOException(Locale.getString("s_icq_upload_types"));
                }
                final String url = OscarUpload.link(site, OscarUpload.uploadMedia(site, to.profile.ID, to.profile.password, to.ID, file, null));
                // our own copy, so the chat shows what was sent
                File kept = fileOf(url);
                //noinspection ResultOfMethodCallIgnored
                kept.getParentFile().mkdirs();
                pipe(new FileInputStream(file), new FileOutputStream(kept));
                ui.post(() -> {
                    if (!to.profile.sendFileLink(to, url)) {
                        resources.service.showToast(Locale.getString("s_jf_not_sent"), 1);
                    }
                });
            } catch (Throwable e) {
                Log.w(TAG, "ICQ upload failed", e);
                resources.service.showToast(Locale.getString("s_jf_not_sent") + "\n" + e.getMessage(), 1);
            } finally {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
        });
    }

    /** Uploads the picked file and sends its link to the contact. */
    public static void send(Context context, final JContact to, final Uri uri) {
        final Context app = context.getApplicationContext();
        final boolean secret = to.profile.extras.wants(to);
        resources.service.showToast(Locale.getString("s_jf_sending"), 0);
        worker.execute(() -> {
            File dir = new File(app.getCacheDir(), "upload" + System.nanoTime());
            File plain = new File(dir, "plain"), enc = new File(dir, "enc");
            try {
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
                long max = to.profile.extras.uploadLimit();
                copy(app, uri, plain, max > 0 ? max : MAX_FILE);
                upload(to, displayName(app, uri), plain, enc, secret);
            } catch (Throwable e) {
                Log.w(TAG, "upload failed", e);
                resources.service.showToast(Locale.getString("s_jf_not_sent") + "\n" + e.getMessage(), 1);
            } finally {
                //noinspection ResultOfMethodCallIgnored
                plain.delete();
                //noinspection ResultOfMethodCallIgnored
                enc.delete();
                //noinspection ResultOfMethodCallIgnored
                dir.delete();
            }
        });
    }

    private static void upload(final JContact to, String name, File plain, File enc, final boolean secret) throws Exception {
        byte[] key = null;
        File body = plain;
        String type = "application/octet-stream";
        if (secret) {
            key = encrypt(plain, enc);
            body = enc;
        } else if (!"*/*".equals(JasmineFileProvider.mimeOf(name))) {
            type = JasmineFileProvider.mimeOf(name);
        }
        String[] why = new String[1];
        XmlStream.Node slot = to.profile.extras.requestSlot(name, body.length(), type, why);
        if (slot == null) {
            throw new IOException(why[0]);
        }
        XmlStream.Node put = slot.child("put"), get = slot.child("get");
        if (put == null || get == null || put.attr("url").length() == 0 || get.attr("url").length() == 0) {
            throw new IOException("bad upload slot");
        }
        String link = get.attr("url");
        if (secret && !(link.toLowerCase().startsWith("https://") && put.attr("url").toLowerCase().startsWith("https://"))) {
            throw new IOException("the upload service has no https");
        }
        HttpURLConnection c = (HttpURLConnection) new URL(put.attr("url")).openConnection();
        try {
            c.setRequestMethod("PUT");
            c.setDoOutput(true);
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            c.setFixedLengthStreamingMode(body.length());
            c.setRequestProperty("Content-Type", type);
            for (XmlStream.Node h : put.kids) {
                String n = h.attr("name");
                // only these may be passed on (XEP-0363 section 5)
                if (h.local().equals("header") && (n.equalsIgnoreCase("Authorization") || n.equalsIgnoreCase("Cookie") || n.equalsIgnoreCase("Expires"))) {
                    c.setRequestProperty(n, h.text().replaceAll("[\\r\\n]", ""));
                }
            }
            pipe(new FileInputStream(body), c.getOutputStream());
            int code = c.getResponseCode();
            if (code < 200 || code > 299) {
                throw new IOException("HTTP " + code);
            }
        } finally {
            c.disconnect();
        }
        if (secret) {
            StringBuilder s = new StringBuilder("aesgcm://").append(link.substring(8)).append('#');
            for (byte b : key) {
                s.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
            }
            link = s.toString();
        }
        // our own copy, so the chat shows what was sent
        File kept = fileOf(link);
        //noinspection ResultOfMethodCallIgnored
        kept.getParentFile().mkdirs();
        pipe(new FileInputStream(plain), new FileOutputStream(kept));
        final String url = link;
        ui.post(() -> to.profile.sendFileLink(to, url, secret));
    }

    /** AES-256-GCM of the file (the tag at the end); returns the 12-byte IV followed by the key. */
    private static byte[] encrypt(File from, File to) throws Exception {
        byte[] secret = new byte[12 + 32];
        new SecureRandom().nextBytes(secret);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(secret, 12, 32, "AES"), new GCMParameterSpec(128, secret, 0, 12));
        pipe(new FileInputStream(from), new CipherOutputStream(new FileOutputStream(to), c)); // closing writes the tag
        return secret;
    }

    private static void copy(Context app, Uri uri, File to, long max) throws IOException {
        InputStream in = app.getContentResolver().openInputStream(uri);
        if (in == null) {
            throw new IOException("cannot read the file");
        }
        OutputStream out = new FileOutputStream(to);
        try {
            pump(in, out, max);
        } finally {
            in.close();
            out.close();
        }
    }

    private static void pipe(InputStream in, OutputStream out) throws IOException {
        try {
            pump(in, out, Long.MAX_VALUE);
        } finally {
            in.close();
            out.close();
        }
    }

    private static void pump(InputStream in, OutputStream out, long max) throws IOException {
        byte[] buf = new byte[32768];
        long total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > max) {
                throw new IOException(Locale.getString("s_jf_too_large") + " " + size(max));
            }
            out.write(buf, 0, n);
        }
    }

    private static String displayName(Context app, Uri uri) {
        String name = null;
        try {
            Cursor c = app.getContentResolver().query(uri, new String[]{"_display_name"}, null, null, null);
            if (c != null) {
                if (c.moveToFirst()) {
                    name = c.getString(0);
                }
                c.close();
            }
        } catch (Exception ignored) {
        }
        if (name == null || name.length() == 0) {
            name = uri.getLastPathSegment();
        }
        return safe(name == null ? "file" : name);
    }
}
