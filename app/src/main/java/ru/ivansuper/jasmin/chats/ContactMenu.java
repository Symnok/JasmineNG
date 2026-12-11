package ru.ivansuper.jasmin.chats;

import android.app.Activity;
import android.view.View;
import android.widget.AdapterView;
import android.widget.EditText;

import java.util.ArrayList;
import java.util.List;

import ru.ivansuper.jasmin.ContactlistItem;
import ru.ivansuper.jasmin.UAdapter;
import ru.ivansuper.jasmin.dialogs.DialogBuilder;
import ru.ivansuper.jasmin.icq.ICQContact;
import ru.ivansuper.jasmin.icq.ICQGroup;
import ru.ivansuper.jasmin.jabber.JContact;
import ru.ivansuper.jasmin.jabber.JProtocol;
import ru.ivansuper.jasmin.jabber.calls.CallPeers;
import ru.ivansuper.jasmin.jabber.calls.CallsEdition;
import ru.ivansuper.jasmin.locale.Locale;
import ru.ivansuper.jasmin.resources;
import ru.ivansuper.jasmin.utilities;

/**
 * A contact's menu in the contact list: QipIM's items in QipIM's order; what only Jasmine has is under "More".
 * Ids below 100 are the contact list's own ones.
 */
public final class ContactMenu {
    public static final int REQUEST_AUTH = 101, MOVE_ICQ = 102, BLOCK = 103, MUTE = 104, BOT = 105, MORE = 106, CALL = 107,
            REQUEST_PRESENCE = 110, GRANT_AUTH = 111, REVOKE_AUTH = 112, GRANT_PRESENCE = 113, REVOKE_PRESENCE = 114,
            ACCEPT = 115, REJECT = 116;

    private ContactMenu() {
    }

    private static void put(UAdapter a, String key, int id) {
        a.put(resources.getString(key), id);
    }

    private static UAdapter adapter() {
        UAdapter a = new UAdapter();
        a.setMode(2);
        a.setPadding(15);
        a.setTextSize(18);
        return a;
    }

    public static UAdapter icq(ICQContact c, boolean more, int chats) {
        UAdapter a = adapter();
        boolean uin = utilities.isUIN(c.ID);
        if (!more) {
            if (c.hasUnreadedAuthRequest) {
                put(a, "s_auth_accept", ACCEPT);
                put(a, "s_auth_reject", REJECT);
            }
            if (uin) {
                put(a, "s_contact_info", 3);
            }
            if (!c.added) {
                put(a, "s_add_contact", 8);
            }
            if (uin) {
                put(a, "s_do_req_auth", REQUEST_AUTH);
            }
            put(a, "s_do_delete", 2);
            if (c.added) {
                put(a, "s_do_rename", 10);
                put(a, "s_move", MOVE_ICQ);
            }
            if (c.profile.connected && c.profile.voice.canCall(c)) {
                put(a, "s_call_voice", CALL);
            }
            marks(a, c);
            return a;
        }
        if (c.isChating) {
            put(a, "s_close_chat", 0);
        }
        if (chats > 1) {
            put(a, "s_close_all_chats", 14);
        }
        if (c.xstatus != null) {
            put(a, "s_req_status", 13);
        }
        if (c.authorized && c.profile.connected) {
            put(a, "s_client_info", 4);
        }
        if (c.profile.connected) {
            put(a, "s_delete_self_from_user_cl", 5);
        }
        put(a, "s_copy_nick", 7);
        put(a, uin ? "s_copy_uin" : "s_copy_email", 6);
        put(a, "s_do_update_avatar", 15);
        if (uin) {
            put(a, "s_do_update_nick", 9);
        }
        if (c.profile.connected && c.added) {
            put(a, "s_visibility", 11);
        }
        put(a, "s_delete_history", 12);
        return a;
    }

    public static UAdapter jabber(JContact c, boolean more, int chats) {
        UAdapter a = adapter();
        boolean online = c.profile.connected;
        if (!more) {
            put(a, "s_contact_info", 18);
            put(a, "s_do_req_auth", REQUEST_AUTH);
            put(a, "s_ja_request_presence", REQUEST_PRESENCE);
            put(a, "s_ja_grant_auth", GRANT_AUTH);
            put(a, "s_ja_revoke_auth", REVOKE_AUTH);
            put(a, "s_ja_grant_presence", GRANT_PRESENCE);
            put(a, "s_ja_revoke_presence", REVOKE_PRESENCE);
            put(a, "s_do_delete", 2);
            put(a, "s_do_rename", 28);
            put(a, "s_move", 27);
            if (online && c.profile.extras.calls() != null) {
                put(a, "s_call_voice", CALL);
            }
            marks(a, c);
            return a;
        }
        if (c.isChating) {
            put(a, "s_close_chat", 0);
        }
        if (chats > 1) {
            put(a, "s_close_all_chats", 14);
        }
        if (online) {
            put(a, "s_do_update_avatar", 19);
            put(a, "s_do_update_nick", 30);
        }
        if (c.isOnline()) {
            put(a, "s_commands", 29);
        }
        put(a, "s_copy_jid", 20);
        put(a, "s_copy_nick", 21);
        if (c.isOnline()) {
            put(a, "s_jabber_resources", 16);
        }
        if (online && JProtocol.itIsServer(c.ID)) {
            put(a, "s_jabber_server_login", 31);
            put(a, "s_jabber_server_logout", 32);
        }
        put(a, "s_delete_history", 25);
        return a;
    }

    private static void marks(UAdapter a, ContactlistItem c) {
        put(a, ContactMarks.has(ContactMarks.BLOCKED, c) ? "s_menu_unblock" : "s_menu_block", BLOCK);
        put(a, ContactMarks.has(ContactMarks.MUTED, c) ? "s_menu_unmute" : "s_menu_mute", MUTE);
        put(a, ContactMarks.has(ContactMarks.BOT, c) ? "s_menu_unmark_bot" : "s_menu_mark_bot", BOT);
        put(a, "s_menu_more", MORE);
    }

    private static void toast(String key) {
        resources.service.showToast(resources.getString(key), 0);
    }

    private static boolean needsConnection(int id) {
        switch (id) {
            case 2:
            case 3:
            case 10:
            case 18:
            case 27:
            case 28:
            case REQUEST_AUTH:
            case MOVE_ICQ:
                return true;
            default:
                return id >= REQUEST_PRESENCE;
        }
    }

    /** @return true when the item is done (or cannot be done offline) */
    public static boolean run(Activity ctx, int id, final ICQContact icq, final JContact jabber) {
        if (icq == null && (jabber == null || jabber.conf_pm)) {
            return false;
        }
        final ContactlistItem c = icq != null ? icq : jabber;
        if (needsConnection(id) && !(icq != null ? icq.profile.connected : jabber.profile.connected)) {
            toast("s_omemo_go_online");
            return true;
        }
        switch (id) {
            case REQUEST_AUTH:
                requestAuth(ctx, icq, jabber);
                return true;
            case MOVE_ICQ:
                move(ctx, icq);
                return true;
            case ACCEPT:
            case REJECT:
                if (icq != null) {
                    AuthRequests.answer(icq, id == ACCEPT);
                } else {
                    AuthRequests.answer(jabber, id == ACCEPT);
                }
                return true;
            case BLOCK:
                if (ContactMarks.has(ContactMarks.BLOCKED, c)) {
                    mark(ContactMarks.BLOCKED, c, false, "s_unblocked");
                } else {
                    confirm(ctx, "s_menu_block", "s_block_confirm", c, "s_menu_block", new Runnable() {
                        @Override
                        public void run() {
                            mark(ContactMarks.BLOCKED, c, true, "s_blocked");
                        }
                    });
                }
                return true;
            case MUTE:
                boolean muted = ContactMarks.has(ContactMarks.MUTED, c);
                mark(ContactMarks.MUTED, c, !muted, muted ? "s_chat_unmuted" : "s_chat_muted");
                return true;
            case BOT:
                mark(ContactMarks.BOT, c, !ContactMarks.has(ContactMarks.BOT, c), null);
                return true;
            case CALL:
                if (icq != null) {
                    CallsEdition.start(ctx, CallPeers.icqAccount(icq.profile), icq.ID);
                } else {
                    CallsEdition.start(ctx, jabber.profile.getFullJID(), jabber.ID);
                }
                return true;
            case REQUEST_PRESENCE:
                jabber.profile.doRequestPresence(jabber);
                toast("s_ja_request_presence_done");
                return true;
            case GRANT_AUTH:
                AuthRequests.answer(jabber, true);
                toast("s_ja_grant_auth_done");
                return true;
            case REVOKE_AUTH:
                confirm(ctx, "s_ja_revoke_auth", "s_ja_revoke_auth_confirm", c, "s_ja_revoke", new Runnable() {
                    @Override
                    public void run() {
                        AuthRequests.answer(jabber, false);
                        toast("s_ja_revoke_auth_done");
                    }
                });
                return true;
            case GRANT_PRESENCE:
                jabber.profile.doGrantPresence(jabber);
                toast("s_ja_grant_presence_done");
                return true;
            case REVOKE_PRESENCE:
                jabber.profile.doRevokePresence(jabber);
                toast("s_ja_revoke_presence_done");
                return true;
            default:
                return false;
        }
    }

    private static void mark(String mark, ContactlistItem c, boolean on, String toast) {
        ContactMarks.set(mark, c, on);
        if (toast != null) {
            toast(toast);
        }
        resources.service.handleContactlistNeedRemake();
    }

    private static void confirm(Activity ctx, String title, String text, ContactlistItem c, String yes, final Runnable action) {
        final android.app.Dialog[] d = new android.app.Dialog[1];
        d[0] = DialogBuilder.createYesNo(ctx, 48, resources.getString(title), utilities.match(resources.getString(text), new String[]{c.ID}),
                resources.getString(yes), resources.getString("s_cancel"), new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        d[0].dismiss();
                        action.run();
                    }
                }, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        d[0].dismiss();
                    }
                });
        d[0].show();
    }

    /** Asks for the reason, then requests authorization. */
    public static void requestAuth(Activity ctx, final ICQContact icq, final JContact jabber) {
        final EditText reason = new EditText(ctx);
        resources.attachEditText(reason);
        reason.setHint(resources.getString("s_icq_authorize_text"));
        DialogBuilder.createYesNo(ctx, reason, 48, resources.getString("s_do_req_auth"), resources.getString("s_ok"), resources.getString("s_cancel"),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String text = reason.getText().toString().trim();
                        if (text.length() == 0) {
                            text = resources.getString("s_icq_authorize_text");
                        }
                        if (icq != null) {
                            icq.profile.sendAuthorizationRequest(icq.ID, text);
                        } else {
                            jabber.profile.doRequestAuth(jabber, text);
                        }
                        toast("s_auth_request_sent");
                    }
                }, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                    }
                }, true).show();
    }

    private static void move(Activity ctx, final ICQContact c) {
        final List<ICQGroup> groups = new ArrayList<>();
        UAdapter a = adapter();
        for (ICQGroup g : c.profile.contactlist.getGroups(false)) {
            if (g.id != c.group && g.id > 0) {
                groups.add(g);
                a.put(g.name, 0);
            }
        }
        DialogBuilder.create(ctx, resources.getString("s_moving"), a, new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> p, View v, int i, long l) {
                c.profile.doMoveContact(c, groups.get(i).id);
            }
        }, true).show();
    }
}
