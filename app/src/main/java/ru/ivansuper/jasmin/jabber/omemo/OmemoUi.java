package ru.ivansuper.jasmin.jabber.omemo;

import android.annotation.TargetApi;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.graphics.Typeface;
import android.view.ContextThemeWrapper;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Collections;
import java.util.List;

import ru.ivansuper.jasmin.jabber.JContact;
import ru.ivansuper.jasmin.locale.Locale;

/** The chat's OMEMO choices (after QipIM's OmemoUi): whether messages go encrypted, and the fingerprints. */
@TargetApi(21)
public final class OmemoUi {
    private OmemoUi() {
    }

    private static String s(String key) {
        return Locale.getString("s_omemo_" + key).replace("[NL]", "\n");
    }

    private static AlertDialog.Builder builder(Activity act) {
        return new AlertDialog.Builder(new ContextThemeWrapper(act, android.R.style.Theme_Material_Dialog_Alert));
    }

    /** The chat menu's line. */
    public static String menuTitle(JContact c) {
        Omemo o = c.profile.extras.omemo();
        if (o == null || !c.profile.connected) {
            return s("menu") + " (" + s("go_online") + ")";
        }
        String state = c.profile.extras.wants(c) ? s("on") + " 🔒" : s("off");
        boolean auto = o.store.modeOf(XmlStream.bareJid(c.ID)) == OmemoStore.MODE_AUTO;
        return s("menu") + ": " + (auto ? s("auto_short") + " (" + state + ")" : state);
    }

    private static Omemo omemo(Activity act, JContact c) {
        Omemo o = c.profile.extras.omemo();
        if (o == null || !c.profile.connected) {
            Toast.makeText(act, s("go_online"), Toast.LENGTH_LONG).show();
            return null;
        }
        return o;
    }

    public static void showMode(final Activity act, final JContact c) {
        final Omemo o = omemo(act, c);
        if (o == null) {
            return;
        }
        final String jid = XmlStream.bareJid(c.ID);
        builder(act).setTitle("OMEMO")
                .setSingleChoiceItems(new String[]{s("auto"), s("always"), s("never")}, o.store.modeOf(jid), (d, which) -> {
                    o.store.setMode(jid, which);
                    d.dismiss();
                    if (which == OmemoStore.MODE_AUTO && !o.wants(jid)) {
                        Toast.makeText(act, s("no_keys"), Toast.LENGTH_LONG).show();
                    }
                })
                .setNeutralButton(s("fingerprints"), (d, which) -> showFingerprints(act, c))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static void showFingerprints(final Activity act, final JContact c) {
        final Omemo o = omemo(act, c);
        if (o == null) {
            return;
        }
        final ProgressDialog pd = ProgressDialog.show(act, "OMEMO", s("wait"), true, true);
        new Thread(() -> {
            List<Omemo.DeviceInfo> l;
            try {
                l = o.devicesForTrust(XmlStream.bareJid(c.ID));
            } catch (RuntimeException e) {
                l = Collections.emptyList();
            }
            final List<Omemo.DeviceInfo> devices = l;
            act.runOnUiThread(() -> {
                dismiss(pd);
                if (!act.isFinishing()) {
                    showList(act, c, o, devices);
                }
            });
        }, "omemo-devices").start();
    }

    private static void dismiss(ProgressDialog pd) {
        try {
            pd.dismiss();
        } catch (RuntimeException ignored) {
        }
    }

    private static void showList(final Activity act, final JContact c, final Omemo o, List<Omemo.DeviceInfo> devices) {
        AlertDialog.Builder b = builder(act).setTitle(s("fingerprints"));
        LinearLayout box = new LinearLayout(b.getContext());
        int pad = (int) (16 * act.getResources().getDisplayMetrics().density);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);
        final AlertDialog[] dlg = new AlertDialog[1];
        label(box, s("this_device"), true);
        mono(box, o.ownFingerprint());
        button(box, s("reset"), () -> {
            dlg[0].dismiss();
            confirm(act, s("reset_ask"), () -> run(act, c, () -> c.profile.extras.resetOmemo()));
        });
        if (devices.isEmpty()) {
            label(box, "\n" + s("no_keys"), false);
        }
        String last = null;
        for (final Omemo.DeviceInfo d : devices) {
            if (!d.jid.equals(last)) {
                last = d.jid;
                label(box, "\n" + (d.own ? s("own_devices") : d.jid), true);
            }
            if (d.fingerprint.length() == 0) {
                label(box, (d.device & 0xFFFFFFFFL) + ": " + s("no_key"), false);
            } else {
                mono(box, d.fingerprint);
                final CheckBox cb = new CheckBox(box.getContext());
                cb.setText(trust(d.trust));
                cb.setChecked(d.trust != OmemoStore.TRUST_UNTRUSTED);
                cb.setOnCheckedChangeListener((v, on) -> {
                    int t = on ? OmemoStore.TRUST_VERIFIED : OmemoStore.TRUST_UNTRUSTED;
                    o.store.setTrust(d.jid, d.device, t);
                    cb.setText(trust(t));
                });
                box.addView(cb);
            }
            if (d.own) {
                button(box, s("remove"), () -> {
                    dlg[0].dismiss();
                    confirm(act, s("remove_ask"), () -> run(act, c, () -> o.removeOwnDevices(Collections.singleton(d.device))));
                });
            }
        }
        label(box, "\n" + s("compare"), false);
        ScrollView sv = new ScrollView(box.getContext());
        sv.addView(box);
        dlg[0] = b.setView(sv).setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(s("forget"), (d, which) -> confirm(act, s("forget_ask"), () -> {
                    o.forget(XmlStream.bareJid(c.ID));
                    showFingerprints(act, c);
                }))
                .show();
    }

    private static String trust(int t) {
        return s(t == OmemoStore.TRUST_VERIFIED ? "verified" : t == OmemoStore.TRUST_BLIND ? "trusted" : "untrusted");
    }

    private static void confirm(Activity act, String text, Runnable yes) {
        builder(act).setMessage(text).setPositiveButton(android.R.string.ok, (d, w) -> yes.run())
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private interface Task {
        boolean run();
    }

    private static void run(final Activity act, final JContact c, final Task task) {
        final ProgressDialog pd = ProgressDialog.show(act, "OMEMO", s("wait"), true, false);
        new Thread(() -> {
            boolean ok;
            try {
                ok = task.run();
            } catch (RuntimeException e) {
                ok = false;
            }
            final boolean done = ok;
            act.runOnUiThread(() -> {
                dismiss(pd);
                if (act.isFinishing()) {
                    return;
                }
                if (done) {
                    showFingerprints(act, c);
                } else {
                    Toast.makeText(act, s("failed"), Toast.LENGTH_LONG).show();
                }
            });
        }, "omemo-task").start();
    }

    private static void button(LinearLayout box, String text, final Runnable click) {
        Button b = new Button(box.getContext());
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(v -> click.run());
        box.addView(b, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private static void label(LinearLayout box, String text, boolean bold) {
        TextView t = new TextView(box.getContext());
        t.setText(text);
        if (bold) {
            t.setTypeface(Typeface.DEFAULT_BOLD);
        }
        box.addView(t);
    }

    private static void mono(LinearLayout box, String text) {
        TextView t = new TextView(box.getContext());
        t.setText(text);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextIsSelectable(true);
        box.addView(t);
    }
}
