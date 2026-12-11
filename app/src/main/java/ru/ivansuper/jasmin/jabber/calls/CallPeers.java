package ru.ivansuper.jasmin.jabber.calls;

import ru.ivansuper.jasmin.Service.jasminSvc;
import ru.ivansuper.jasmin.icq.ICQContact;
import ru.ivansuper.jasmin.icq.ICQProfile;
import ru.ivansuper.jasmin.jabber.JContact;
import ru.ivansuper.jasmin.jabber.JProfile;
import ru.ivansuper.jasmin.protocols.IMProfile;
import ru.ivansuper.jasmin.resources;

/** The profiles and contacts behind a call's account and peer: a JID and a JID, or "icq:" + number and a number. */
public final class CallPeers {
    private static final String ICQ = "icq:";

    private CallPeers() {
    }

    /** How the calls name an ICQ profile (never mistaken for a JID, also when its ID is an e-mail address). */
    public static String icqAccount(ICQProfile p) {
        return ICQ + p.ID;
    }

    /** The ICQ profile with this call account, or null. */
    private static ICQProfile icqProfile(String account) {
        jasminSvc svc = resources.service;
        if (account == null || !account.startsWith(ICQ) || svc == null || svc.profiles == null) {
            return null;
        }
        for (IMProfile p : svc.profiles.getProfiles()) {
            if (p instanceof ICQProfile && p.ID.equals(account.substring(ICQ.length()))) {
                return (ICQProfile) p;
            }
        }
        return null;
    }

    /** Calls a contact; false when it cannot be called now. */
    public static boolean call(String account, String peer) {
        ICQProfile i = icqProfile(account);
        if (i != null) {
            return i.voice.call(peer);
        }
        JProfile p = profile(account);
        Calls calls = p == null ? null : p.extras.calls();
        return calls != null && calls.call(peer) != null;
    }

    /** The Jabber profile with this JID, or null. */
    public static JProfile profile(String account) {
        jasminSvc svc = resources.service;
        if (svc == null || svc.profiles == null) {
            return null;
        }
        for (IMProfile p : svc.profiles.getProfiles()) {
            if (p instanceof JProfile && ((JProfile) p).getFullJID().equalsIgnoreCase(account)) {
                return (JProfile) p;
            }
        }
        return null;
    }

    public static String name(String account, String peer) {
        ICQProfile i = icqProfile(account);
        if (i != null) {
            ICQContact c = i.contactlist.getContactByUIN(peer);
            return c == null || c.name == null || c.name.length() == 0 ? peer : c.name;
        }
        JProfile p = profile(account);
        JContact c = p == null ? null : p.getContactByJID(peer);
        return c == null || c.name == null || c.name.length() == 0 ? peer : c.name;
    }

    /** A line about a call in the contact's chat. */
    public static void note(String account, String peer, String text, boolean missed) {
        ICQProfile i = icqProfile(account);
        if (i != null) {
            i.callNote(peer, text, missed);
            return;
        }
        JProfile p = profile(account);
        if (p != null) {
            p.callNote(peer, text, missed);
        }
    }
}
