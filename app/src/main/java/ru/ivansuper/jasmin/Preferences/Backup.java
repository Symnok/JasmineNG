package ru.ivansuper.jasmin.Preferences;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.preference.Preference;
import android.preference.PreferenceManager;
import android.preference.PreferenceScreen;
import android.text.InputType;
import android.util.Base64;
import android.view.View;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;

import ru.ivansuper.jasmin.ProfilesAdapterItem;
import ru.ivansuper.jasmin.Service.jasminSvc;
import ru.ivansuper.jasmin.color_editor.ColorScheme;
import ru.ivansuper.jasmin.dialogs.DialogBuilder;
import ru.ivansuper.jasmin.icq.ICQProfile;
import ru.ivansuper.jasmin.icq.OscarNetwork;
import ru.ivansuper.jasmin.jabber.JProfile;
import ru.ivansuper.jasmin.protocols.IMProfile;
import ru.ivansuper.jasmin.resources;
import ru.ivansuper.jasmin.security.Argon2;
import ru.ivansuper.jasmin.security.ChaCha20Poly1305;
import ru.ivansuper.jasmin.utilities;

/**
 * Backup and restore of the accounts and of the settings, to a JSON file the user picks (as in QipIM).
 *
 * <p>Accounts: with a passphrase the file holds the passwords too and is encrypted: Argon2id (64 MiB,
 * 3 passes, random salt) makes the key, ChaCha20-Poly1305 seals the list. Without one the passwords
 * are left out. Settings: plain JSON, nothing secret in it.
 * The system file picker is used, so no storage permission is needed; it needs Android 4.4.
 */
public final class Backup {
    private static final int BACKUP_ACCOUNTS = 0x2601;
    private static final int RESTORE_ACCOUNTS = 0x2602;
    private static final int BACKUP_SETTINGS = 0x2603;
    private static final int RESTORE_SETTINGS = 0x2604;

    private static final String ACCOUNTS = "JasmineNG-accounts";
    private static final String SETTINGS = "JasmineNG-settings";
    private static final int ARGON_MEM_KIB = 65536, ARGON_ITERS = 3, KEY_LEN = 32, SALT_LEN = 16;
    private static final int MAX_FILE = 4 * 1024 * 1024;
    /** profiles.cfg keeps every string as hex behind a one-byte length. */
    private static final int MAX_STRING = 120;
    /** 53 colors of 4 bytes, see ColorScheme. */
    private static final int COLORS_SIZE = 53 * 4;

    /** The passphrase of the backup in progress, between the dialog and the file picker. */
    private static String pendingPassphrase = "";

    private Backup() {
    }

    /** Connects the items of the Backup/Restore screen. */
    public static void attach(final Activity act, PreferenceScreen prefs) {
        item(act, prefs, "ms_backup_accounts", BACKUP_ACCOUNTS);
        item(act, prefs, "ms_restore_accounts", RESTORE_ACCOUNTS);
        item(act, prefs, "ms_backup_settings", BACKUP_SETTINGS);
        item(act, prefs, "ms_restore_settings", RESTORE_SETTINGS);
    }

    private static void item(final Activity act, PreferenceScreen prefs, String key, final int what) {
        Preference p = prefs.findPreference(key);
        if (p == null) {
            return;
        }
        p.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
            @Override
            public boolean onPreferenceClick(Preference preference) {
                if (Build.VERSION.SDK_INT < 19) {
                    toast(act, s("s_backup_old_android"));
                } else if (what == BACKUP_ACCOUNTS) {
                    askBackupPassphrase(act);
                } else if (what == BACKUP_SETTINGS) {
                    create(act, SETTINGS, BACKUP_SETTINGS);
                } else {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("*/*"); // .json files often come as application/octet-stream
                    start(act, i, what);
                }
                return true;
            }
        });
    }

    /** From the activity's onActivityResult. */
    public static void onActivityResult(Activity act, int request, int result, Intent data) {
        if (request < BACKUP_ACCOUNTS || request > RESTORE_SETTINGS) {
            return;
        }
        String passphrase = pendingPassphrase;
        pendingPassphrase = "";
        if (result != Activity.RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        switch (request) {
            case BACKUP_ACCOUNTS:
                writeAccounts(act, data.getData(), passphrase);
                break;
            case BACKUP_SETTINGS:
                writeSettings(act, data.getData());
                break;
            case RESTORE_ACCOUNTS:
                readAccounts(act, data.getData());
                break;
            case RESTORE_SETTINGS:
                readSettings(act, data.getData());
                break;
        }
    }

    private static void create(Activity act, String name, int request) {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/json");
        i.putExtra(Intent.EXTRA_TITLE, name + "-" + new SimpleDateFormat("yyyyMMddHHmm", Locale.US).format(new Date()) + ".json");
        start(act, i, request);
    }

    private static void start(Activity act, Intent i, int request) {
        try {
            act.startActivityForResult(i, request);
        } catch (Exception e) {
            toast(act, s("s_backup_no_picker"));
        }
    }

    // ------------------------------------------------------------------ accounts: backup

    private static void askBackupPassphrase(final Activity act) {
        if (resources.service == null || exportable() == 0) {
            toast(act, s("s_backup_no_accounts"));
            return;
        }
        final EditText pass = passwordField(act, s("s_backup_passphrase_optional"));
        final EditText again = passwordField(act, s("s_backup_passphrase_repeat"));
        final Dialog[] d = new Dialog[1];
        d[0] = DialogBuilder.createYesNo(act, form(act, s("s_backup_passphrase_info"), pass, again), 0,
                s("s_ms_backup_accounts"), s("s_backup_choose_file"), s("s_cancel"), new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String p = pass.getText().toString();
                        if (!p.equals(again.getText().toString())) {
                            toast(act, s("s_backup_passphrase_mismatch"));
                            return;
                        }
                        d[0].dismiss();
                        pendingPassphrase = p;
                        create(act, ACCOUNTS, BACKUP_ACCOUNTS);
                    }
                }, dismiss(d));
        d[0].show();
    }

    private static int exportable() {
        int n = 0;
        for (IMProfile p : resources.service.profiles.getProfiles()) {
            if (p instanceof ICQProfile || p instanceof JProfile) {
                n++;
            }
        }
        return n;
    }

    private static JSONArray exportAccounts(boolean passwords) throws Exception {
        JSONArray out = new JSONArray();
        for (IMProfile p : resources.service.profiles.getProfiles()) {
            JSONObject o = new JSONObject();
            String password;
            if (p instanceof ICQProfile) {
                OscarNetwork n = ((ICQProfile) p).network;
                password = ((ICQProfile) p).password;
                o.put("type", "icq").put("id", p.ID);
                o.put("net", new JSONObject().put("network", n.network).put("auth", n.authMethod)
                        .put("server", n.server).put("port", n.port)
                        .put("ftServer", n.ftServer).put("ftPort", n.ftPort).put("avatar", n.avatarUrl)
                        .put("upload", n.openUpload).put("uploadServer", n.uploadServer));
            } else if (p instanceof JProfile) {
                JProfile j = (JProfile) p;
                password = j.PASS;
                o.put("type", "jabber").put("id", j.ID).put("host", j.host).put("kind", j.type)
                        .put("server", j.server).put("port", j.port).put("tls", j.use_tls)
                        .put("sasl", j.use_sasl).put("compression", j.use_compression);
            } else {
                continue;
            }
            o.put("name", p.accountName).put("autoconnect", p.autoconnect).put("enabled", p.enabled);
            if (passwords) {
                o.put("password", password);
            }
            out.put(o);
        }
        return out;
    }

    private static void writeAccounts(final Activity act, final Uri uri, final String passphrase) {
        final Dialog progress = DialogBuilder.createProgress(act, s("s_please_wait"), false);
        progress.show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                String error = null;
                int count = 0;
                try {
                    boolean encrypt = passphrase.length() > 0;
                    JSONArray accounts = exportAccounts(encrypt);
                    count = accounts.length();
                    JSONObject root = root(ACCOUNTS);
                    root.put("encrypted", encrypt);
                    if (encrypt) {
                        SecureRandom rnd = new SecureRandom();
                        byte[] salt = new byte[SALT_LEN];
                        byte[] nonce = new byte[ChaCha20Poly1305.NONCE_LEN];
                        rnd.nextBytes(salt);
                        rnd.nextBytes(nonce);
                        byte[] key = deriveKey(passphrase, salt, ARGON_MEM_KIB, ARGON_ITERS);
                        root.put("kdf", new JSONObject().put("name", "argon2id").put("memoryKib", ARGON_MEM_KIB)
                                .put("iterations", ARGON_ITERS).put("salt", b64(salt)));
                        root.put("cipher", "chacha20-poly1305");
                        root.put("nonce", b64(nonce));
                        root.put("data", b64(ChaCha20Poly1305.seal(key, nonce, aad(root), accounts.toString().getBytes("UTF-8"))));
                    } else {
                        root.put("accounts", accounts);
                    }
                    write(act, uri, root);
                } catch (Throwable e) {
                    error = text(e);
                }
                final String err = error;
                final int n = count;
                main(new Runnable() {
                    @Override
                    public void run() {
                        close(progress);
                        if (err != null) {
                            message(act, s("s_backup_failed"), err);
                        } else {
                            toast(act, utilities.match(s(passphrase.length() > 0 ? "s_backup_accounts_done_encrypted"
                                    : "s_backup_accounts_done"), new String[]{String.valueOf(n)}));
                        }
                    }
                });
            }
        }, "backup").start();
    }

    // ------------------------------------------------------------------ accounts: restore

    private static void readAccounts(final Activity act, Uri uri) {
        final JSONObject root;
        try {
            root = read(act, uri, ACCOUNTS, "s_restore_not_accounts");
        } catch (Throwable e) {
            message(act, s("s_restore_failed"), text(e));
            return;
        }
        if (!root.optBoolean("encrypted", false)) {
            confirmAccounts(act, root.optJSONArray("accounts"));
            return;
        }
        final EditText pass = passwordField(act, s("s_enc_hint_passphrase"));
        final Dialog[] d = new Dialog[1];
        d[0] = DialogBuilder.createYesNo(act, form(act, s("s_restore_passphrase_info"), pass), 0,
                s("s_ms_restore_accounts"), s("s_ok"), s("s_cancel"), new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        d[0].dismiss();
                        decrypt(act, root, pass.getText().toString());
                    }
                }, dismiss(d));
        d[0].show();
    }

    private static void decrypt(final Activity act, final JSONObject root, final String passphrase) {
        final Dialog progress = DialogBuilder.createProgress(act, s("s_please_wait"), false);
        progress.show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                JSONArray accounts = null;
                String error = null;
                try {
                    JSONObject kdf = root.getJSONObject("kdf");
                    int mem = kdf.optInt("memoryKib", ARGON_MEM_KIB);
                    int iters = kdf.optInt("iterations", ARGON_ITERS);
                    if (!"argon2id".equals(kdf.optString("name")) || !"chacha20-poly1305".equals(root.optString("cipher"))
                            || mem < 8 || mem > 256 * 1024 || iters < 1 || iters > 100) {
                        throw new Exception(s("s_restore_unsupported"));
                    }
                    byte[] key = deriveKey(passphrase, unb64(kdf.getString("salt")), mem, iters);
                    byte[] plain;
                    try {
                        plain = ChaCha20Poly1305.open(key, unb64(root.getString("nonce")), aad(root), unb64(root.getString("data")));
                    } catch (GeneralSecurityException e) {
                        throw new Exception(s("s_restore_wrong_passphrase"));
                    }
                    accounts = new JSONArray(new String(plain, "UTF-8"));
                } catch (Throwable e) {
                    error = text(e);
                }
                final String err = error;
                final JSONArray result = accounts;
                main(new Runnable() {
                    @Override
                    public void run() {
                        close(progress);
                        if (err != null) {
                            message(act, s("s_restore_failed"), err);
                        } else {
                            confirmAccounts(act, result);
                        }
                    }
                });
            }
        }, "restore").start();
    }

    private static void confirmAccounts(final Activity act, final JSONArray accounts) {
        if (act.isFinishing()) {
            return;
        }
        if (accounts == null || accounts.length() == 0) {
            message(act, s("s_ms_restore_accounts"), s("s_restore_empty"));
            return;
        }
        StringBuilder list = new StringBuilder();
        boolean passwords = false;
        for (int i = 0; i < accounts.length(); i++) {
            JSONObject o = accounts.optJSONObject(i);
            if (o == null) {
                continue;
            }
            list.append("• ").append(o.optString("id"));
            if ("jabber".equals(o.optString("type"))) {
                list.append('@').append(o.optString("host"));
            }
            if (o.optString("name").length() > 0) {
                list.append(" (").append(o.optString("name")).append(')');
            }
            JSONObject net = o.optJSONObject("net");
            if (net != null && net.optString("server").length() > 0) {
                list.append(" — ").append(net.optString("server"));
            }
            list.append('\n');
            passwords |= o.optString("password").length() > 0;
        }
        list.append('\n').append(s("s_restore_accounts_info"));
        if (!passwords) {
            list.append("\n\n").append(s("s_restore_no_passwords"));
        }
        final Dialog[] d = new Dialog[1];
        d[0] = DialogBuilder.createYesNo(act, 0, s("s_ms_restore_accounts"), list.toString(),
                s("s_restore"), s("s_cancel"), new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        d[0].dismiss();
                        int[] r = importAccounts(accounts);
                        toast(act, utilities.match(s("s_restore_accounts_done"), new String[]{String.valueOf(r[0]), String.valueOf(r[1])})
                                + (r[2] > 0 ? "\n" + utilities.match(s("s_restore_accounts_skipped"), new String[]{String.valueOf(r[2])}) : ""));
                        askMissingPassword(act, accounts, 0);
                    }
                }, dismiss(d));
        d[0].show();
    }

    /** The account of a backup entry, or null when there is none yet. */
    private static IMProfile find(JSONObject o) {
        String id = o.optString("id").trim();
        boolean jabber = "jabber".equals(o.optString("type"));
        for (IMProfile p : resources.service.profiles.getProfiles()) {
            if (!p.ID.equalsIgnoreCase(id)) {
                continue;
            }
            if (jabber ? p instanceof JProfile && ((JProfile) p).host.equalsIgnoreCase(o.optString("host").trim()) : p instanceof ICQProfile) {
                return p;
            }
        }
        return null;
    }

    /** Updates the accounts there are, adds the others. Returns {added, updated, not usable}. */
    private static int[] importAccounts(JSONArray in) {
        jasminSvc svc = resources.service;
        int[] done = new int[3];
        if (svc == null) {
            return done;
        }
        for (int i = 0; i < in.length(); i++) {
            JSONObject o = in.optJSONObject(i);
            ProfilesAdapterItem a = o == null ? null : parse(o);
            if (a == null) {
                done[2]++;
                continue;
            }
            IMProfile p = find(o);
            boolean isNew = p == null;
            if (p instanceof ICQProfile) {
                if (a.pass.length() == 0) {
                    a.pass = ((ICQProfile) p).password;
                }
                ((ICQProfile) p).reinitParams(a);
            } else if (p instanceof JProfile) {
                if (a.pass.length() == 0) {
                    a.pass = ((JProfile) p).PASS;
                }
                ((JProfile) p).reinitParams(a);
            } else if (a.profile_type == IMProfile.OSCAR) {
                p = new ICQProfile(a.id, a.pass, svc, a.autoconnect, a.enabled, a.oscar.copy());
            } else {
                p = new JProfile(svc, a.id, a.host, a.server, a.port, a.pass, null, a.compression, a.tls, a.sasl, a.autoconnect, a.enabled, a.proto_type);
            }
            p.accountName = a.accountName;
            if (isNew) {
                svc.profiles.addProfile(p);
            }
            done[isNew ? 0 : 1]++;
        }
        svc.profiles.writeProfilesToFile();
        svc.handleProfileChanged();
        svc.handleContactlistCheckConferences();
        svc.handleContactlistNeedRemake();
        return done;
    }

    /** null when the entry cannot be an account; the ID names a folder, so it is checked. */
    private static ProfilesAdapterItem parse(JSONObject o) {
        ProfilesAdapterItem a = new ProfilesAdapterItem();
        a.id = o.optString("id").trim();
        a.pass = o.optString("password");
        a.accountName = o.optString("name").trim();
        a.autoconnect = o.optBoolean("autoconnect");
        a.enabled = o.optBoolean("enabled", true);
        if (!usable(a.id) || a.pass.length() > MAX_STRING) {
            return null;
        }
        if ("icq".equals(o.optString("type"))) {
            JSONObject n = o.optJSONObject("net");
            if (n == null || (!utilities.isUIN(a.id) && !utilities.isEmail(a.id))) {
                return null;
            }
            a.profile_type = IMProfile.OSCAR;
            OscarNetwork net = new OscarNetwork();
            net.network = n.optInt("network", OscarNetwork.CUSTOM);
            if (net.network < 0 || net.network > OscarNetwork.JIMM) {
                net.network = OscarNetwork.CUSTOM;
            }
            net.authMethod = OscarNetwork.parseAuth(String.valueOf(n.optInt("auth", OscarNetwork.PRESET_AUTH)));
            net.server = n.optString("server").trim();
            net.port = OscarNetwork.parsePort(n.optString("port"), OscarNetwork.DEFAULT_PORT);
            net.ftServer = n.optString("ftServer").trim();
            net.ftPort = OscarNetwork.parsePort(n.optString("ftPort"), OscarNetwork.DEFAULT_FT_PORT);
            net.avatarUrl = n.optString("avatar").trim();
            net.openUpload = n.optBoolean("upload");
            net.uploadServer = n.optString("uploadServer").trim();
            a.oscar = net;
            return net.server.length() > 0 && net.textBytes() <= OscarNetwork.MAX_TEXT ? a : null;
        }
        if ("jabber".equals(o.optString("type"))) {
            a.profile_type = IMProfile.JABBER;
            a.host = o.optString("host").trim();
            a.server = o.optString("server").trim();
            a.port = OscarNetwork.parsePort(o.optString("port"), 5222);
            a.tls = o.optBoolean("tls", true);
            a.sasl = o.optBoolean("sasl");
            a.compression = o.optBoolean("compression");
            a.proto_type = o.optInt("kind");
            return usable(a.host) && a.server.length() <= MAX_STRING && a.proto_type >= 0 && a.proto_type <= 4 ? a : null;
        }
        return null;
    }

    private static boolean usable(String id) {
        return id.length() > 0 && id.length() <= MAX_STRING && id.indexOf('/') < 0 && id.indexOf('\\') < 0
                && id.indexOf('\0') < 0 && !id.startsWith(".");
    }

    /** Asks for the password of each restored account that has none, one at a time. */
    private static void askMissingPassword(final Activity act, final JSONArray accounts, int from) {
        for (int i = from; i < accounts.length() && !act.isFinishing(); i++) {
            JSONObject o = accounts.optJSONObject(i);
            final IMProfile p = o == null ? null : find(o);
            if (p == null || (p instanceof ICQProfile ? ((ICQProfile) p).password : ((JProfile) p).PASS).length() > 0) {
                continue;
            }
            final int next = i + 1;
            final EditText pass = passwordField(act, s("s_dialog_pass"));
            final Dialog[] d = new Dialog[1];
            String id = p instanceof JProfile ? ((JProfile) p).getFullJID() : p.ID;
            d[0] = DialogBuilder.createYesNo(act, form(act, utilities.match(s("s_restore_ask_password"), new String[]{id}), pass), 0,
                    s("s_ms_restore_accounts"), s("s_ok"), s("s_restore_skip"), new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            d[0].dismiss();
                            String t = pass.getText().toString();
                            if (t.length() > 0 && t.length() <= MAX_STRING) {
                                if (p instanceof ICQProfile) {
                                    ((ICQProfile) p).password = t;
                                } else {
                                    ((JProfile) p).PASS = t;
                                }
                                resources.service.profiles.writeProfilesToFile();
                            }
                            askMissingPassword(act, accounts, next);
                        }
                    }, new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            d[0].dismiss();
                            askMissingPassword(act, accounts, next);
                        }
                    });
            d[0].show();
            return; // the next one is asked for when this one closes
        }
    }

    // ------------------------------------------------------------------ settings

    /**
     * What counts as a setting: the settings screens' own keys and the sound manager's. Not the state kept per
     * account, and not the start-up password switch: its password is elsewhere, so restoring it could lock
     * the user out.
     */
    private static boolean isSetting(String key) {
        return (key.startsWith("ms_") && !key.equals("ms_use_pass_security"))
                || key.matches("(aa|ad|ar|ci|co|if|im|om|tr)_snd(_e)?");
    }

    private static File colors() {
        return new File(resources.dataPath + "colors.cfg");
    }

    private static void writeSettings(Activity act, Uri uri) {
        try {
            JSONObject values = new JSONObject();
            for (Map.Entry<String, ?> e : PreferenceManager.getDefaultSharedPreferences(act).getAll().entrySet()) {
                Object v = e.getValue();
                if (isSetting(e.getKey()) && (v instanceof Boolean || v instanceof String || v instanceof Integer)) {
                    values.put(e.getKey(), v);
                }
            }
            JSONObject root = root(SETTINGS);
            root.put("settings", values);
            if (colors().length() == COLORS_SIZE) {
                InputStream in = new FileInputStream(colors());
                root.put("colors", b64(readAll(in)));
            }
            write(act, uri, root);
            toast(act, s("s_backup_settings_done"));
        } catch (Throwable e) {
            message(act, s("s_backup_failed"), text(e));
        }
    }

    private static void readSettings(final Activity act, Uri uri) {
        final JSONObject root;
        try {
            root = read(act, uri, SETTINGS, "s_restore_not_settings");
        } catch (Throwable e) {
            message(act, s("s_restore_failed"), text(e));
            return;
        }
        final Dialog[] d = new Dialog[1];
        d[0] = DialogBuilder.createYesNo(act, 0, s("s_ms_restore_settings"), s("s_restore_settings_confirm"),
                s("s_restore"), s("s_cancel"), new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        d[0].dismiss();
                        try {
                            importSettings(act, root);
                        } catch (Throwable e) {
                            message(act, s("s_restore_failed"), text(e));
                            return;
                        }
                        toast(act, s("s_restore_settings_done"));
                        if (Build.VERSION.SDK_INT >= 11) {
                            act.recreate(); // the open screen shows the old values
                        }
                    }
                }, dismiss(d));
        d[0].show();
    }

    private static void importSettings(Activity act, JSONObject root) throws Exception {
        SharedPreferences sp = PreferenceManager.getDefaultSharedPreferences(act);
        JSONObject values = root.getJSONObject("settings");
        Map<String, ?> now = sp.getAll();
        SharedPreferences.Editor e = sp.edit();
        for (Iterator<String> it = values.keys(); it.hasNext(); ) {
            String key = it.next();
            Object v = values.get(key);
            Object old = now.get(key);
            // a value of another type than the program reads would crash it
            if (!isSetting(key) || (old != null && old.getClass() != v.getClass())) {
                continue;
            }
            if (v instanceof Boolean) {
                e.putBoolean(key, (Boolean) v);
            } else if (v instanceof Integer) {
                e.putInt(key, (Integer) v);
            } else if (v instanceof String) {
                boolean number = key.equals("ms_select_language") || (old != null && isNumber((String) old));
                // the three anti-spam texts may be anything, also a number now and not then
                if (!number || key.startsWith("ms_as_") || isNumber((String) v)) {
                    e.putString(key, (String) v);
                }
            }
        }
        e.commit();
        byte[] c = unb64(root.optString("colors"));
        if (c.length == COLORS_SIZE) {
            OutputStream out = new FileOutputStream(colors());
            out.write(c);
            out.close();
            ColorScheme.fillFromInternalFile();
        }
        ru.ivansuper.jasmin.MediaTable.forceUpdate();
        ru.ivansuper.jasmin.locale.Locale.prepare();
    }

    private static boolean isNumber(String t) {
        return t.matches("\\d{1,6}");
    }

    // ------------------------------------------------------------------ plumbing

    private static JSONObject root(String format) throws Exception {
        return new JSONObject().put("format", format).put("version", 1)
                .put("created", new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(new Date()));
    }

    /** What the ciphertext is bound to: the file's format tag. */
    private static byte[] aad(JSONObject root) {
        return (root.optString("format") + "-v1").getBytes();
    }

    private static void write(Activity act, Uri uri, JSONObject root) throws Exception {
        OutputStream os;
        try {
            os = act.getContentResolver().openOutputStream(uri, "wt");
        } catch (Exception e) {
            os = act.getContentResolver().openOutputStream(uri, "w"); // some providers lack "wt"
        }
        if (os == null) {
            throw new Exception(s("s_backup_cannot_open"));
        }
        try {
            os.write(root.toString(2).getBytes("UTF-8"));
        } finally {
            os.close();
        }
    }

    private static JSONObject read(Activity act, Uri uri, String format, String notOurs) throws Exception {
        InputStream in = act.getContentResolver().openInputStream(uri);
        if (in == null) {
            throw new Exception(s("s_backup_cannot_open"));
        }
        JSONObject root;
        try {
            root = new JSONObject(new String(readAll(in), "UTF-8"));
        } catch (org.json.JSONException e) {
            throw new Exception(s(notOurs));
        }
        // files of 1.0.18, when the program was called JasmineNeo, have the old name
        String f = root.optString("format");
        if (!f.equals(format) && !f.equals(format.replace("JasmineNG", "JasmineNeo"))) {
            throw new Exception(s(notOurs));
        }
        return root;
    }

    private static byte[] readAll(InputStream in) throws Exception {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0 && bos.size() < MAX_FILE) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            in.close();
        }
    }

    private static byte[] deriveKey(String passphrase, byte[] salt, int memKib, int iters) throws Exception {
        return Argon2.hash(Argon2.TYPE_ID, passphrase.getBytes("UTF-8"), salt, null, null, memKib, iters, 1, KEY_LEN);
    }

    private static String b64(byte[] b) {
        return Base64.encodeToString(b, Base64.NO_WRAP);
    }

    private static byte[] unb64(String t) {
        return Base64.decode(t, Base64.DEFAULT);
    }

    private static String s(String key) {
        return resources.getString(key);
    }

    private static String text(Throwable e) {
        return e.getMessage() == null ? e.toString() : e.getMessage();
    }

    private static void main(Runnable r) {
        new Handler(Looper.getMainLooper()).post(r);
    }

    private static void close(Dialog d) {
        try {
            d.dismiss();
        } catch (Exception ignored) {
        }
    }

    private static View.OnClickListener dismiss(final Dialog[] d) {
        return new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d[0].dismiss();
            }
        };
    }

    private static void toast(Activity act, String t) {
        Toast.makeText(act, t, Toast.LENGTH_LONG).show();
    }

    private static void message(Activity act, String title, String t) {
        if (act.isFinishing()) {
            return;
        }
        final Dialog[] d = new Dialog[1];
        d[0] = DialogBuilder.createOk(act, form(act, t), title, s("s_ok"), 0, dismiss(d));
        d[0].show();
    }

    private static EditText passwordField(Activity act, String hint) {
        EditText e = new EditText(act);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        e.setHint(hint);
        resources.attachEditText(e);
        return e;
    }

    /** A text with password fields below it, and one check box that shows what is typed. */
    private static View form(Activity act, String info, final EditText... fields) {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(act);
        t.setText(info);
        t.setTextColor(-1);
        t.setTextSize(16.0f);
        t.setPadding(5, 5, 5, 15);
        box.addView(t);
        for (EditText f : fields) {
            box.addView(f);
        }
        if (fields.length > 0) {
            CheckBox show = new CheckBox(act);
            resources.attachCheckStyle(show);
            show.setTextColor(-1);
            show.setText(s("s_dialog_show_pass"));
            show.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton b, boolean on) {
                    for (EditText f : fields) {
                        f.setInputType(InputType.TYPE_CLASS_TEXT | (on ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                                : InputType.TYPE_TEXT_VARIATION_PASSWORD));
                        f.setSelection(f.length());
                    }
                }
            });
            box.addView(show);
        }
        ScrollView scroll = new ScrollView(act);
        scroll.addView(box);
        return scroll;
    }
}
