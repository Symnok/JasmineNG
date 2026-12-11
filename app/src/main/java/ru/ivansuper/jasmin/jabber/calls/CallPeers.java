package ru.ivansuper.jasmin.jabber.calls;

import ru.ivansuper.jasmin.Service.jasminSvc;
import ru.ivansuper.jasmin.jabber.JContact;
import ru.ivansuper.jasmin.jabber.JProfile;
import ru.ivansuper.jasmin.protocols.IMProfile;
import ru.ivansuper.jasmin.resources;

/** The profiles and contacts behind a call's JIDs. */
public final class CallPeers {
    private CallPeers() {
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
        JProfile p = profile(account);
        JContact c = p == null ? null : p.getContactByJID(peer);
        return c == null || c.name == null || c.name.length() == 0 ? peer : c.name;
    }

    /** A line about a call in the contact's chat. */
    public static void note(String account, String peer, String text, boolean missed) {
        JProfile p = profile(account);
        if (p != null) {
            p.callNote(peer, text, missed);
        }
    }
}
