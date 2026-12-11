package ru.ivansuper.jasmin.jabber.calls;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;


// Based on QipIM by Symnok - https://github.com/Symnok/QipIM-Android (GPL-3.0-only)
/**
 * Build 155: the call screen: an incoming call (Answer / Decline), a call we make (ringing), and the call itself
 * (timer, Mute, Speaker, Bluetooth, Hang up). Shown over the lock screen. Asks for the microphone before a call.
 */
public class CallActivity extends Activity implements CallCenter.Listener {
    private static final String EXTRA_ANSWER = "answer", EXTRA_CALL = "call_contact", EXTRA_ACCOUNT = "call_account";
    private static final int ASK_ANSWER = 1, ASK_CALL = 2;
    private static final int GREEN = 0xFF2E9E44, RED = 0xFFD83A34, GREY = 0xFF5F6B73, BLUE = 0xFF1F6FD0;

    /** The screen of the current call; {@code answer}: answer it at once (the notification's Answer button). */
    public static Intent intent(Context c, boolean answer) {
        return new Intent(c, CallActivity.class).putExtra(EXTRA_ANSWER, answer);
    }

    /** Calls a contact (asks for the microphone first). */
    public static void start(Context c, String account, String peer) {
        Intent i = new Intent(c, CallActivity.class).putExtra(EXTRA_CALL, peer).putExtra(EXTRA_ACCOUNT, account);
        if (!(c instanceof Activity)) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        c.startActivity(i);
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView name, jid, state, route;
    private LinearLayout ringButtons, callButtons;
    private Button mute, speaker, bluetooth;
    private Calls.Call call;
    private boolean finishing;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            Calls.Call c = call;
            if (c != null && c.state == Calls.ACTIVE) {
                state.setText(CallCenter.stateText(CallActivity.this, c));
                ui.postDelayed(this, 1000);
            }
        }
    };

    @Override
    @SuppressWarnings("deprecation")
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                    | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setTitle(CallCenter.str("s_call_voice"));
        build();
        CallCenter.addListener(this);
        handle(getIntent(), savedInstanceState == null);
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        handle(i, true);
    }

    private void handle(Intent i, boolean fresh) {
        String contact = i.getStringExtra(EXTRA_CALL);
        if (fresh && contact != null) {
            i.removeExtra(EXTRA_CALL);
            if (Calls.current() != null) {
                show(Calls.current());
                return;
            }
            pendingContact = contact;
            pendingAccount = i.getStringExtra(EXTRA_ACCOUNT);
            if (haveMic()) {
                placeCall();
            } else {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, ASK_CALL);
            }
            return;
        }
        Calls.Call c = Calls.current();
        if (c == null) {
            finish();
            return;
        }
        show(c);
        if (fresh && i.getBooleanExtra(EXTRA_ANSWER, false) && c.state == Calls.IN_RINGING) {
            i.removeExtra(EXTRA_ANSWER);
            answer();
        }
    }

    private String pendingContact, pendingAccount;

    private void placeCall() {
        ru.ivansuper.jasmin.jabber.JProfile p = CallPeers.profile(pendingAccount);
        Calls calls = p == null ? null : p.extras.calls();
        if (calls == null || calls.call(pendingContact) == null) {
            Toast.makeText(this, CallCenter.str("s_call_r_unavailable"), Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        Calls.Call c = Calls.current();
        if (c != null) {
            show(c);
        }
    }

    private boolean haveMic() {
        return Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void answer() {
        if (haveMic()) {
            if (call != null) {
                call.accept();
            }
        } else {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, ASK_ANSWER);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        boolean ok = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        if (!ok) {
            Toast.makeText(this, CallCenter.str("s_call_no_mic"), Toast.LENGTH_LONG).show();
            if (requestCode == ASK_CALL) {
                finish();
            }
            return;
        }
        if (requestCode == ASK_ANSWER && call != null && call.state == Calls.IN_RINGING) {
            call.accept();
        } else if (requestCode == ASK_CALL) {
            placeCall();
        }
    }

    @Override
    protected void onDestroy() {
        CallCenter.removeListener(this);
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public void onCallChanged(Calls.Call c) {
        if (call == null || c == call || c == Calls.current()) {
            show(c);
        }
    }

    // ------------------------------------------------------------------ the screen

    private void show(Calls.Call c) {
        call = c;
        name.setText(CallPeers.name(c.account, c.peer));
        jid.setText(c.peer);
        state.setText(CallCenter.stateText(this, c));
        route.setText(c.ended() || c.route.length() == 0 ? "" : CallCenter.str(c.route.equals("relay") ? "s_call_route_relay" : "s_call_route_direct"));
        boolean ringing = c.state == Calls.IN_RINGING;
        ringButtons.setVisibility(ringing ? View.VISIBLE : View.GONE);
        callButtons.setVisibility(ringing || c.ended() ? View.GONE : View.VISIBLE);
        CallCenter cc = CallCenter.get();
        if (cc != null) {
            toggle(mute, c.muted);
            toggle(speaker, cc.isSpeaker());
            toggle(bluetooth, cc.isBluetooth());
            bluetooth.setVisibility(cc.bluetoothAvailable() || cc.isBluetooth() ? View.VISIBLE : View.GONE);
        }
        ui.removeCallbacks(tick);
        if (c.state == Calls.ACTIVE) {
            ui.post(tick);
        }
        if (c.ended() && !finishing) {
            finishing = true;
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    finish();
                }
            }, 1500);
        }
    }

    private void build() {
        int pad = dp(24);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(pad, dp(64), pad, dp(48));
        name = text(28, true);
        jid = text(14, false);
        jid.setAlpha(0.7f);
        state = text(18, false);
        state.setPadding(0, dp(16), 0, 0);
        root.addView(name);
        root.addView(jid);
        root.addView(state);
        route = text(13, false); // b156: direct or through a relay
        route.setAlpha(0.7f);
        root.addView(route);
        View spacer = new View(this);
        root.addView(spacer, new LinearLayout.LayoutParams(1, 0, 1f));

        ringButtons = row();
        ringButtons.addView(circle("s_call_decline", RED, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (call != null) {
                    call.decline();
                }
            }
        }));
        ringButtons.addView(circle("s_call_answer", GREEN, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                answer();
            }
        }));
        root.addView(ringButtons);

        callButtons = new LinearLayout(this);
        callButtons.setOrientation(LinearLayout.VERTICAL);
        callButtons.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout toggles = row();
        mute = circle("s_call_mute", GREY, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (call != null) {
                    call.setMuted(!call.muted);
                    toggle(mute, !call.muted);
                }
            }
        });
        speaker = circle("s_call_speaker", GREY, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                CallCenter cc = CallCenter.get();
                if (cc != null) {
                    cc.setSpeaker(!cc.isSpeaker());
                    toggle(speaker, cc.isSpeaker());
                    toggle(bluetooth, cc.isBluetooth());
                }
            }
        });
        bluetooth = circle("s_call_bluetooth", GREY, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                CallCenter cc = CallCenter.get();
                if (cc != null) {
                    cc.setBluetooth(!cc.isBluetooth());
                    toggle(bluetooth, cc.isBluetooth());
                    toggle(speaker, cc.isSpeaker());
                }
            }
        });
        toggles.addView(mute);
        toggles.addView(speaker);
        toggles.addView(bluetooth);
        callButtons.addView(toggles);
        LinearLayout end = row();
        end.setPadding(0, dp(24), 0, 0);
        end.addView(circle("s_call_hangup", RED, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (call != null) {
                    call.hangup();
                }
            }
        }));
        callButtons.addView(end);
        root.addView(callButtons);
        ringButtons.setVisibility(View.GONE);
        callButtons.setVisibility(View.GONE);
        setContentView(root);
    }

    private TextView text(int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setGravity(Gravity.CENTER);
        if (bold) {
            t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        }
        return t;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER);
        return r;
    }

    private Button circle(String label, int color, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(CallCenter.str(label));
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        b.setPadding(0, 0, 0, 0);
        b.setTag(color);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        b.setBackground(g);
        b.setOnClickListener(l);
        int size = dp(84);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        lp.setMargins(dp(14), 0, dp(14), 0);
        b.setLayoutParams(lp);
        return b;
    }

    /** A toggle button: blue when on. */
    private void toggle(Button b, boolean on) {
        ((GradientDrawable) b.getBackground()).setColor(on ? BLUE : GREY);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
