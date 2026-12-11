package ru.ivansuper.jasmin.chats;

import android.content.Context;
import android.content.SharedPreferences;

import ru.ivansuper.jasmin.ContactlistItem;
import ru.ivansuper.jasmin.HistoryItem;
import ru.ivansuper.jasmin.icq.ICQContact;
import ru.ivansuper.jasmin.icq.ICQProfile;
import ru.ivansuper.jasmin.jabber.JContact;
import ru.ivansuper.jasmin.jabber.JProfile;
import ru.ivansuper.jasmin.resources;

/** Blocked, muted and bot contacts, kept on this phone only. */
public final class ContactMarks {
    public static final String BLOCKED = "blocked ", MUTED = "muted ", BOT = "bot ";

    private ContactMarks() {
    }

    private static SharedPreferences store() {
        return resources.ctx.getSharedPreferences("contact_marks", Context.MODE_PRIVATE);
    }

    private static String key(ICQProfile p, String uin) {
        return "icq " + p.ID + " " + uin;
    }

    private static String key(JProfile p, String jid) {
        return "xmpp " + p.ID + "@" + p.host + " " + jid.toLowerCase();
    }

    private static String key(ContactlistItem c) {
        if (c instanceof ICQContact) {
            return key(((ICQContact) c).profile, c.ID);
        }
        return c instanceof JContact ? key(((JContact) c).profile, c.ID) : null;
    }

    public static boolean has(String mark, ContactlistItem c) {
        String k = c == null ? null : key(c);
        return k != null && store().contains(mark + k);
    }

    public static void set(String mark, ContactlistItem c, boolean on) {
        SharedPreferences.Editor e = store().edit();
        if (on) {
            e.putBoolean(mark + key(c), true);
        } else {
            e.remove(mark + key(c));
        }
        e.commit();
    }

    public static boolean blocked(ICQProfile p, String uin) {
        return store().contains(BLOCKED + key(p, uin));
    }

    /** jid: without the resource. */
    public static boolean blocked(JProfile p, String jid) {
        return jid != null && store().contains(BLOCKED + key(p, jid));
    }

    public static boolean muted(HistoryItem h) {
        return has(MUTED, h.contact != null ? h.contact : h.jcontact);
    }

    /** The name with the marks, for the contact list. */
    public static String name(ContactlistItem c, String name) {
        if (has(BLOCKED, c)) {
            name = "\uD83D\uDEAB " + name;
        }
        if (has(BOT, c)) {
            name = "\uD83E\uDD16 " + name;
        }
        return has(MUTED, c) ? "\uD83D\uDD07 " + name : name;
    }
}
