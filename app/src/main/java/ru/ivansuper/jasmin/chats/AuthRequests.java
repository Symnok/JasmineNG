package ru.ivansuper.jasmin.chats;

import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;
import android.view.View;
import android.widget.Button;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import ru.ivansuper.jasmin.HistoryItem;
import ru.ivansuper.jasmin.R;
import ru.ivansuper.jasmin.icq.ICQContact;
import ru.ivansuper.jasmin.jabber.JContact;
import ru.ivansuper.jasmin.locale.Locale;
import ru.ivansuper.jasmin.resources;

/** Authorization requests in ICQ and Jabber chats: the Accept / Reject buttons, the answers and the settings. */
public final class AuthRequests {
    /** The values of HistoryItem.authType. */
    public static final int REJECTED = 0, ACCEPTED = 1, ASKED = 2;
    private static final String STORE = "auth_requests";

    private AuthRequests() {
    }

    // ------------------------------------------------------------------ settings ("Other settings")

    private static boolean pref(String key, boolean def) {
        return PreferenceManager.getDefaultSharedPreferences(resources.ctx).getBoolean(key, def);
    }

    public static boolean autoAcceptIcq() {
        return pref("ms_auth_accept_icq", true);
    }

    public static boolean autoAcceptJabber() {
        return pref("ms_auth_accept_jabber", false);
    }

    /** Jabber: send our status right after authorizing a contact. */
    public static boolean grantPresence() {
        return pref("ms_auth_grant_presence", true);
    }

    /** Ask a contact we have authorized for its authorization. */
    public static boolean requestBack() {
        return pref("ms_auth_request_back", true);
    }

    /** Jabber: ask for the contact's status after sending ours. */
    public static boolean requestPresence() {
        return pref("ms_auth_request_presence", true);
    }

    // ------------------------------------------------------------------ the chat

    /** The unanswered request in a chat; null = none. */
    public static HistoryItem pending(List<HistoryItem> history) {
        for (HistoryItem h : new ArrayList<>(history)) {
            if (h.isAuthMessage && h.authType == ASKED) {
                return h;
            }
        }
        return null;
    }

    /** The contact waits for our answer: shown in the list even while offline contacts are hidden. */
    public static boolean waits(ru.ivansuper.jasmin.ContactlistItem c) {
        return c instanceof JContact ? ((JContact) c).authAsked : c instanceof ICQContact && ((ICQContact) c).hasUnreadedAuthRequest;
    }

    /** Shows the buttons under an unanswered request. */
    public static void bind(View msg, final HistoryItem hst) {
        View panel = msg.findViewById(R.id.auth_layout);
        if (!hst.isAuthMessage || hst.authType != ASKED || hst.contact == null && hst.jcontact == null) {
            panel.setVisibility(View.GONE);
            return;
        }
        panel.setVisibility(View.VISIBLE);
        button(panel, R.id.auth_accept, "s_auth_accept", hst, true);
        button(panel, R.id.auth_reject, "s_auth_reject", hst, false);
    }

    private static void button(View panel, int id, String label, final HistoryItem hst, final boolean grant) {
        Button b = panel.findViewById(id);
        b.setText(Locale.getString(label));
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (hst.contact != null) {
                    answer(hst.contact, grant);
                } else {
                    answer(hst.jcontact, grant);
                }
            }
        });
    }

    public static void answer(ICQContact c, boolean grant) {
        if (!c.profile.connected) {
            resources.service.showToast(Locale.getString("s_omemo_go_online"), 0);
            return;
        }
        c.profile.answerAuthorization(c, grant);
        answered(c.history, grant);
        resources.service.handleChatNeedRefresh(c);
    }

    public static void answer(JContact c, boolean grant) {
        if (!c.profile.connected) {
            resources.service.showToast(Locale.getString("s_omemo_go_online"), 0);
            return;
        }
        if (grant) {
            c.profile.doGrantAuth(c);
        } else {
            c.profile.doRevokeAuth(c);
        }
        answered(c.history, grant);
        resources.service.handleChatNeedRefresh(c);
    }

    private static void answered(List<HistoryItem> history, boolean grant) {
        HistoryItem h;
        while ((h = pending(history)) != null) {
            h.authType = grant ? ACCEPTED : REJECTED;
            h.message = Locale.getString(grant ? "s_auth_you_accepted" : "s_auth_you_rejected");
        }
    }

    // ------------------------------------------------------------------ ICQ: requests wait over a restart
    // (a Jabber server sends an unanswered one again at every login)

    private static SharedPreferences store() {
        return resources.ctx.getSharedPreferences(STORE, Context.MODE_PRIVATE);
    }

    public static void remember(String profile, String uin, String reason) {
        store().edit().putString(profile + " " + uin, reason == null ? "" : reason).commit();
    }

    public static void forget(String profile, String uin) {
        store().edit().remove(profile + " " + uin).commit();
    }

    /** The unanswered requests to a profile: uin, reason. */
    public static Map<String, String> remembered(String profile) {
        Map<String, String> out = new HashMap<>();
        for (Map.Entry<String, ?> e : store().getAll().entrySet()) {
            if (e.getKey().startsWith(profile + " ")) {
                out.put(e.getKey().substring(profile.length() + 1), String.valueOf(e.getValue()));
            }
        }
        return out;
    }
}
