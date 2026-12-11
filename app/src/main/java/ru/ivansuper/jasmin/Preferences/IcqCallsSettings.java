package ru.ivansuper.jasmin.Preferences;

import android.app.Activity;
import android.app.Dialog;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.preference.Preference;
import android.preference.PreferenceManager;
import android.preference.PreferenceScreen;
import android.text.InputType;
import android.view.View;
import android.widget.AdapterView;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

import ru.ivansuper.jasmin.UAdapter;
import ru.ivansuper.jasmin.dialogs.DialogBuilder;
import ru.ivansuper.jasmin.icq.ICQProfile;
import ru.ivansuper.jasmin.jabber.JProfile;
import ru.ivansuper.jasmin.jabber.calls.CallsEdition;
import ru.ivansuper.jasmin.jabber.calls.IcqRelay;
import ru.ivansuper.jasmin.jabber.omemo.XmlStream;
import ru.ivansuper.jasmin.protocols.IMProfile;
import ru.ivansuper.jasmin.resources;
import ru.ivansuper.jasmin.utilities;

/** The "OSCAR/ICQ Voice Calls" settings: the switch, where the relay comes from, and its check. */
public final class IcqCallsSettings {
    private static final int LIST_NONE = 0, LIST_ACCOUNT = 1, LIST_TURN = 2, LIST_PROFILES = 10;

    private IcqCallsSettings() {
    }

    public static void attach(final Activity act, PreferenceScreen prefs) {
        Preference screen = prefs.findPreference("ms_icq_calls_screen");
        if (screen == null) {
            return;
        }
        if (!CallsEdition.available()) {
            prefs.removePreference(screen);
            return;
        }
        final Preference relay = prefs.findPreference("ms_icq_calls_relay");
        relay.setSummary(summary());
        relay.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
            @Override
            public boolean onPreferenceClick(Preference p) {
                choose(act, relay);
                return true;
            }
        });
        prefs.findPreference("ms_icq_calls_check").setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
            @Override
            public boolean onPreferenceClick(Preference p) {
                check(act, new Test() {
                    @Override
                    public String run() throws IcqRelay.Failure {
                        return IcqRelay.check();
                    }
                });
                return true;
            }
        });
        prefs.findPreference(IcqRelay.ENABLED).setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
            @Override
            public boolean onPreferenceChange(Preference p, final Object on) {
                new Handler(Looper.getMainLooper()).post(new Runnable() { // once it is saved
                    @Override
                    public void run() {
                        announce();
                        if (Boolean.TRUE.equals(on) && IcqRelay.mode() == IcqRelay.NONE) {
                            toast(act, s("s_icqcall_warn"));
                        }
                    }
                });
                return true;
            }
        });
    }

    /** Tells the servers whether we take calls now. */
    private static void announce() {
        if (resources.service == null) {
            return;
        }
        for (IMProfile p : resources.service.profiles.getProfiles()) {
            if (p instanceof ICQProfile) {
                ((ICQProfile) p).updateUserInfo();
            }
        }
    }

    private static SharedPreferences prefs() {
        return PreferenceManager.getDefaultSharedPreferences(resources.ctx);
    }

    private static String summary() {
        SharedPreferences sp = prefs();
        switch (IcqRelay.mode()) {
            case IcqRelay.PROFILE:
            case IcqRelay.ACCOUNT:
                return utilities.match(s("s_icqcall_sum_jabber"), new String[]{sp.getString(IcqRelay.JID, "")});
            case IcqRelay.OWN_TURN:
                return utilities.match(s("s_icqcall_sum_turn"), new String[]{sp.getString(IcqRelay.TURN, "")});
            default:
                return s("s_icqcall_sum_none");
        }
    }

    private static void choose(final Activity act, final Preference relay) {
        final List<String> jids = new ArrayList<>();
        if (resources.service != null) {
            for (IMProfile p : resources.service.profiles.getProfiles()) {
                if (p instanceof JProfile) {
                    jids.add(((JProfile) p).getFullJID());
                }
            }
        }
        final UAdapter list = new UAdapter();
        list.setMode(2);
        list.setPadding(15);
        list.setTextSize(18);
        list.put(s("s_icqcall_mode_none"), LIST_NONE);
        for (int i = 0; i < jids.size(); i++) {
            list.put(jids.get(i), LIST_PROFILES + i);
        }
        list.put(s("s_icqcall_mode_account"), LIST_ACCOUNT);
        list.put(s("s_icqcall_mode_turn"), LIST_TURN);
        final Dialog[] d = new Dialog[1];
        d[0] = DialogBuilder.create(act, s("s_ms_icq_calls_relay"), list, 0, new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                d[0].dismiss();
                int what = (int) list.getItemId(position);
                if (what == LIST_NONE) {
                    save(relay, prefs().edit().putInt(IcqRelay.MODE, IcqRelay.NONE));
                } else if (what == LIST_ACCOUNT) {
                    askAccount(act, relay);
                } else if (what == LIST_TURN) {
                    askTurn(act, relay);
                } else {
                    save(relay, prefs().edit().putInt(IcqRelay.MODE, IcqRelay.PROFILE)
                            .putString(IcqRelay.JID, jids.get(what - LIST_PROFILES)));
                }
            }
        });
        d[0].show();
    }

    private static void save(Preference relay, SharedPreferences.Editor e) {
        e.commit();
        IcqRelay.changed();
        relay.setSummary(summary());
    }

    private static void askAccount(final Activity act, final Preference relay) {
        final boolean had = IcqRelay.mode() == IcqRelay.ACCOUNT;
        final EditText jid = field(act, "s_icqcall_jid", had ? prefs().getString(IcqRelay.JID, "") : "", false);
        final EditText pass = field(act, "s_icqcall_password", had ? prefs().getString(IcqRelay.PASSWORD, "") : "", true);
        ask(act, "s_icqcall_account_title", form(act, s("s_icqcall_account_info"), pass, jid), new Yes() {
            @Override
            public boolean run() {
                String j = XmlStream.bareJid(jid.getText().toString().trim());
                int at = j.indexOf('@');
                if (at <= 0 || at == j.length() - 1) {
                    toast(act, s("s_icqcall_bad_jid"));
                    return false;
                }
                save(relay, prefs().edit().putInt(IcqRelay.MODE, IcqRelay.ACCOUNT).putString(IcqRelay.JID, j)
                        .putString(IcqRelay.PASSWORD, pass.getText().toString()));
                return true;
            }
        });
    }

    private static void askTurn(final Activity act, final Preference relay) {
        final EditText url = field(act, "s_icqcall_turn", prefs().getString(IcqRelay.TURN, ""), false);
        final EditText user = field(act, "s_icqcall_turn_user", prefs().getString(IcqRelay.TURN_USER, ""), false);
        final EditText pass = field(act, "s_icqcall_password", prefs().getString(IcqRelay.TURN_PASSWORD, ""), true);
        ask(act, "s_icqcall_turn_title", form(act, s("s_icqcall_turn_info"), pass, url, user), new Yes() {
            @Override
            public boolean run() {
                String u = url.getText().toString().trim();
                if (u.length() == 0) {
                    toast(act, s("s_icqcall_bad_turn"));
                    return false;
                }
                save(relay, prefs().edit().putInt(IcqRelay.MODE, IcqRelay.OWN_TURN).putString(IcqRelay.TURN, u)
                        .putString(IcqRelay.TURN_USER, user.getText().toString().trim())
                        .putString(IcqRelay.TURN_PASSWORD, pass.getText().toString()));
                return true;
            }
        });
    }

    /** Finds out whether a relay works; the result is its address. */
    public interface Test {
        String run() throws IcqRelay.Failure;
    }

    public static void check(final Activity act, final Test test) {
        final Dialog progress = DialogBuilder.createProgress(act, s("s_please_wait"), false);
        progress.show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                String text;
                try {
                    text = utilities.match(s("s_icqcall_ok"), new String[]{test.run()});
                } catch (IcqRelay.Failure e) {
                    text = utilities.match(s(e.getMessage()), new String[]{e.arg});
                } catch (Throwable e) {
                    text = e.toString();
                }
                final String result = text;
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            progress.dismiss();
                        } catch (Exception ignored) {
                        }
                        if (!act.isFinishing()) {
                            final Dialog[] d = new Dialog[1];
                            d[0] = DialogBuilder.createOk(act, form(act, result, null), s("s_ms_icq_calls_check"), s("s_ok"), 0, close(d));
                            d[0].show();
                        }
                    }
                });
            }
        }, "relay check").start();
    }

    // ------------------------------------------------------------------ dialogs

    private interface Yes {
        /** @return whether the dialog may close */
        boolean run();
    }

    private static void ask(Activity act, String title, View content, final Yes yes) {
        final Dialog[] d = new Dialog[1];
        d[0] = DialogBuilder.createYesNo(act, content, 0, s(title), s("s_ok"), s("s_cancel"), new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (yes.run()) {
                    d[0].dismiss();
                }
            }
        }, close(d), false);
        d[0].show();
    }

    private static View.OnClickListener close(final Dialog[] d) {
        return new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d[0].dismiss();
            }
        };
    }

    private static EditText field(Activity act, String hint, String text, boolean password) {
        EditText e = new EditText(act);
        e.setInputType(InputType.TYPE_CLASS_TEXT | (password ? InputType.TYPE_TEXT_VARIATION_PASSWORD : InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS));
        e.setHint(s(hint));
        e.setText(text);
        resources.attachEditText(e);
        return e;
    }

    /** A text, the fields, the password field and a check box that shows what is typed there. */
    private static View form(Activity act, String info, final EditText pass, EditText... fields) {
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
        if (pass != null) {
            box.addView(pass);
            CheckBox show = new CheckBox(act);
            resources.attachCheckStyle(show);
            show.setTextColor(-1);
            show.setText(s("s_dialog_show_pass"));
            show.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton b, boolean on) {
                    pass.setInputType(InputType.TYPE_CLASS_TEXT | (on ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                            : InputType.TYPE_TEXT_VARIATION_PASSWORD));
                    pass.setSelection(pass.length());
                }
            });
            box.addView(show);
        }
        return box;
    }

    private static String s(String key) {
        return resources.getString(key);
    }

    private static void toast(Activity act, String text) {
        Toast.makeText(act, text, Toast.LENGTH_LONG).show();
    }
}
