/*
 * QipIM - voice calls
 * Copyright (C) 2026 Symnok
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * This file is part of QipIM: https://github.com/Symnok/QipIM-Android
 * Based on QipIM by Symnok - https://github.com/Symnok/QipIM-Android (changed for JasmineNG, 2026)
 *
 * This program is free software: you can redistribute it and/or modify it under the terms of the
 * GNU General Public License version 3 as published by the Free Software Foundation, with the
 * additional terms in the LICENSE file (GPLv3 section 7): any copy or modified version must keep
 * the attribution "Based on QipIM by Symnok - https://github.com/Symnok/QipIM-Android" in its
 * About screen and README, and must use its own name and application ID.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details: COPYING, or
 * https://www.gnu.org/licenses/gpl-3.0.html
 */
package ru.ivansuper.jasmin.jabber.calls;

import ru.ivansuper.jasmin.R;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.media.ToneGenerator;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Vibrator;
import android.util.Log;

import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;


/**
 * Build 155: the phone side of a call: the ringtone and vibration, the ringing tone while we call, the incoming-call
 * and ongoing-call notifications, the call screen, the audio route (earpiece, speaker, Bluetooth) and the screen
 * going dark at the ear, and the lines about calls in the chats.
 */
public final class CallCenter implements Calls.Ui {
    private static final String TAG = "jasmin/call";
    private static final int NOTIFY_ID = 0x51C0;
    public static final String ACTION_DECLINE = "org.jasmineng.call.DECLINE";
    public static final String ACTION_HANGUP = "org.jasmineng.call.HANGUP";

    /** The call screen listens here (main thread). */
    public interface Listener {
        void onCallChanged(Calls.Call c);
    }

    private static CallCenter instance;
    private static final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioManager am;
    private Ringtone ringtone;
    private Vibrator vibrator;
    private ToneGenerator ringback;
    private boolean audioOn, speaker, bluetooth;
    private int oldMode;
    private PowerManager.WakeLock cpuLock, proximityLock;
    private final Runnable ringAgain = new Runnable() { // Ringtone loops by itself only on Android 9+
        @Override
        public void run() {
            if (ringtone != null && !ringtone.isPlaying()) {
                ringtone.play();
            }
            if (ringtone != null) {
                main.postDelayed(this, 1000);
            }
        }
    };

    private CallCenter(Context c) {
        app = c.getApplicationContext();
        am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
    }

    /** From the application's start: calls get WebRTC media and these screens. */
    public static void install(Context c) {
        final Context app = c.getApplicationContext();
        instance = new CallCenter(app);
        Calls.mediaFactory = new Calls.MediaFactory() {
            @Override
            public Calls.Media create() {
                return new WebRtcMedia(app);
            }
        };
        Calls.ui = instance;
        // a public STUN server when the Jabber server has none
        Calls.iceExtras = new Calls.IceExtras() {
            @Override
            public java.util.List<String[]> extras(java.util.List<String[]> fromServer) {
                java.util.List<String[]> out = new java.util.ArrayList<>();
                if (fromServer.isEmpty()) {
                    out.add(new String[]{"stun:stun.l.google.com:19302", "", ""});
                }
                return out;
            }
        };
    }

    public static CallCenter get() {
        return instance;
    }

    public static void addListener(Listener l) {
        listeners.add(l);
    }

    public static void removeListener(Listener l) {
        listeners.remove(l);
    }

    // ------------------------------------------------------------------ Calls.Ui (any thread)

    @Override
    public void onCallChanged(final Calls.Call c) {
        main.post(new Runnable() {
            @Override
            public void run() {
                update(c);
                for (Listener l : listeners) {
                    l.onCallChanged(c);
                }
            }
        });
    }

    @Override
    public void onMissedCall(final String account, final String peer, final String why, long when) {
        main.post(new Runnable() {
            @Override
            public void run() {
                String text = why.equals("busy") ? "s_call_missed_busy"
                        : why.equals("video call") ? "s_call_missed_video"
                        : why.equals("while offline") ? "s_call_missed_offline" : "s_call_missed";
                note(account, peer, str(text), true);
            }
        });
    }

    private void note(final String account, final String peer, final String text, final boolean missed) {
        new Thread(new Runnable() { // Core may wait for its lock
            @Override
            public void run() {
                try {
                    CallPeers.note(account, peer, text, missed);
                } catch (RuntimeException e) {
                    Log.w(TAG, "call note: " + e);
                }
            }
        }, "call note").start();
    }

    // ------------------------------------------------------------------ state (main thread)

    private void update(Calls.Call c) {
        Log.i(TAG, "screen: call with " + c.peer + " state " + c.state + (c.ended() ? " " + c.endReason : ""));
        switch (c.state) {
            case Calls.IN_RINGING:
                startRinging();
                notifyIncoming(c);
                if (!ru.ivansuper.jasmin.ContactListActivity.HIDDEN) {
                    app.startActivity(CallActivity.intent(app, false).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                }
                break;
            case Calls.OUT_CALLING:
                stopRinging();
                startAudio();
                notifyOngoing(c);
                break;
            case Calls.OUT_RINGING:
                startAudio();
                startRingback();
                notifyOngoing(c);
                break;
            case Calls.CONNECTING:
            case Calls.ACTIVE:
            case Calls.RECONNECTING:
                stopRinging();
                stopRingback();
                startAudio();
                notifyOngoing(c);
                break;
            case Calls.ENDED:
                stopRinging();
                stopRingback();
                stopAudio();
                ((NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE)).cancel(NOTIFY_ID);
                historyLine(c);
                break;
            default:
        }
    }

    private void historyLine(Calls.Call c) {
        String why = c.endReason;
        if (why.equals("Answered on another device") || why.equals("Declined on another device")
                || why.equals("Missed") || (!c.outgoing && why.equals("Cancelled") && c.connectedAt == 0)) {
            return; // nothing here, or already noted as missed
        }
        String text;
        if (c.connectedAt > 0) {
            text = str(c.outgoing ? "s_call_out_done" : "s_call_in_done", duration(c));
        } else if (c.outgoing) {
            text = str("s_call_out_failed", reasonText(app, why));
        } else if (why.equals("Declined")) {
            text = str("s_call_in_declined");
        } else {
            return;
        }
        note(c.account, c.peer, text, false);
    }

    /** A string of the app's language; "%s" in it is replaced by the argument. */
    static String str(String key, String... arg) {
        String s = ru.ivansuper.jasmin.locale.Locale.getString(key);
        return arg.length == 0 ? s : s.replace("%s", arg[0]);
    }

    /** "1:05" since the call connected. */
    public static String duration(Calls.Call c) {
        long s = c.connectedAt == 0 ? 0 : (System.currentTimeMillis() - c.connectedAt) / 1000;
        return s >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    /** Calls' English end reasons in the phone's language. */
    public static String reasonText(Context c, String why) {
        switch (why) {
            case "No answer":
            case "Missed":
                return str("s_call_r_no_answer");
            case "Declined":
                return str("s_call_r_declined");
            case "Busy":
                return str("s_call_r_busy");
            case "Cancelled":
                return str("s_call_r_cancelled");
            case "Ended":
                return str("s_call_r_ended");
            case "Connection failed":
            case "Could not connect":
            case "Call setup failed":
                return str("s_call_r_failed");
            case "Not reachable":
                return str("s_call_r_not_reachable");
            case "Disconnected":
                return str("s_call_r_disconnected");
            case "Answered on another device":
                return str("s_call_r_other_device");
            case "Calls are not available":
                return str("s_call_r_unavailable");
            case "No relay":
                return str("s_call_r_need_relay");
            case "No relay server":
                return str("s_call_r_no_relay");
            default:
                return why;
        }
    }

    /** What the call screen and the notification say about the state. */
    public static String stateText(Context ctx, Calls.Call c) {
        switch (c.state) {
            case Calls.OUT_CALLING:
                return str("s_call_calling");
            case Calls.OUT_RINGING:
                return str("s_call_ringing");
            case Calls.IN_RINGING:
                return str("s_call_incoming");
            case Calls.CONNECTING:
                return str("s_call_connecting");
            case Calls.RECONNECTING:
                return str("s_call_reconnecting");
            case Calls.ACTIVE:
                return duration(c);
            default:
                return reasonText(ctx, c.endReason);
        }
    }

    // ------------------------------------------------------------------ ringing

    private void startRinging() {
        if (ringtone != null || vibrator != null) {
            return;
        }
        int mode = am.getRingerMode();
        if (mode == AudioManager.RINGER_MODE_NORMAL) {
            Uri uri = RingtoneManager.getActualDefaultRingtoneUri(app, RingtoneManager.TYPE_RINGTONE);
            if (uri == null) {
                uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
            }
            ringtone = uri == null ? null : RingtoneManager.getRingtone(app, uri);
            if (ringtone != null) {
                ringtone.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
                if (Build.VERSION.SDK_INT >= 28) {
                    ringtone.setLooping(true);
                }
                ringtone.play();
                main.postDelayed(ringAgain, 1000);
            }
        }
        if (mode != AudioManager.RINGER_MODE_SILENT) {
            vibrator = (Vibrator) app.getSystemService(Context.VIBRATOR_SERVICE);
            if (vibrator != null && vibrator.hasVibrator()) {
                vibrator.vibrate(new long[]{0, 1000, 1000}, 0);
            } else {
                vibrator = null;
            }
        }
    }

    private void stopRinging() {
        main.removeCallbacks(ringAgain);
        if (ringtone != null) {
            ringtone.stop();
            ringtone = null;
        }
        if (vibrator != null) {
            vibrator.cancel();
            vibrator = null;
        }
    }

    private void startRingback() {
        if (ringback != null) {
            return;
        }
        try {
            ringback = new ToneGenerator(AudioManager.STREAM_VOICE_CALL, 60);
            ringback.startTone(ToneGenerator.TONE_SUP_RINGTONE);
        } catch (RuntimeException e) {
            ringback = null;
        }
    }

    private void stopRingback() {
        if (ringback != null) {
            ringback.stopTone();
            ringback.release();
            ringback = null;
        }
    }

    // ------------------------------------------------------------------ audio route

    @SuppressWarnings("deprecation")
    private void startAudio() {
        if (audioOn) {
            return;
        }
        audioOn = true;
        if (ru.ivansuper.jasmin.resources.service != null) {
            ru.ivansuper.jasmin.resources.service.setCallMode(true);
        } // b186: microphone kept with the screen off
        oldMode = am.getMode();
        am.requestAudioFocus(null, AudioManager.STREAM_VOICE_CALL, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
        am.setMode(AudioManager.MODE_IN_COMMUNICATION);
        speaker = false;
        bluetooth = false;
        am.setSpeakerphoneOn(false);
        if (bluetoothAvailable()) {
            setBluetooth(true);
        }
        PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
        cpuLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jasmin:call");
        cpuLock.acquire(4 * 3600 * 1000L);
        if (pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
            proximityLock = pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "jasmin:call-ear");
        }
        updateProximity();
    }

    @SuppressWarnings("deprecation")
    private void stopAudio() {
        if (!audioOn) {
            return;
        }
        audioOn = false;
        if (ru.ivansuper.jasmin.resources.service != null) {
            ru.ivansuper.jasmin.resources.service.setCallMode(false);
        }
        if (bluetooth) {
            am.stopBluetoothSco();
            am.setBluetoothScoOn(false);
            bluetooth = false;
        }
        am.setSpeakerphoneOn(false);
        speaker = false;
        am.setMode(oldMode == AudioManager.MODE_IN_COMMUNICATION ? AudioManager.MODE_NORMAL : oldMode);
        am.abandonAudioFocus(null);
        if (proximityLock != null && proximityLock.isHeld()) {
            proximityLock.release();
        }
        proximityLock = null;
        if (cpuLock != null && cpuLock.isHeld()) {
            cpuLock.release();
        }
        cpuLock = null;
    }

    private void updateProximity() {
        if (proximityLock == null) {
            return;
        }
        boolean want = audioOn && !speaker && !bluetooth;
        if (want && !proximityLock.isHeld()) {
            proximityLock.acquire(4 * 3600 * 1000L);
        } else if (!want && proximityLock.isHeld()) {
            proximityLock.release();
        }
    }

    /** A Bluetooth headset or car kit that can take the call. */
    public boolean bluetoothAvailable() {
        if (!am.isBluetoothScoAvailableOffCall()) {
            return false;
        }
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (d.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                return true;
            }
        }
        return false;
    }

    public boolean isSpeaker() {
        return speaker;
    }

    public boolean isBluetooth() {
        return bluetooth;
    }

    public void setSpeaker(boolean on) {
        if (on && bluetooth) {
            setBluetooth(false);
        }
        speaker = on;
        am.setSpeakerphoneOn(on);
        updateProximity();
    }

    @SuppressWarnings("deprecation")
    public void setBluetooth(boolean on) {
        if (on) {
            if (speaker) {
                speaker = false;
                am.setSpeakerphoneOn(false);
            }
            am.startBluetoothSco();
            am.setBluetoothScoOn(true);
        } else {
            am.setBluetoothScoOn(false);
            am.stopBluetoothSco();
        }
        bluetooth = on;
        updateProximity();
    }

    // ------------------------------------------------------------------ notifications

    private PendingIntent screen(boolean answer) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        return PendingIntent.getActivity(app, answer ? 2 : 1, CallActivity.intent(app, answer).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags);
    }

    private PendingIntent action(String action) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        Intent i = new Intent(action).setClass(app, CallActionReceiver.class);
        return PendingIntent.getBroadcast(app, action.equals(ACTION_DECLINE) ? 3 : 4, i, flags);
    }

    /** b190: incoming calls (heads-up, full screen; silent, as QipIM rings itself) and the call in progress (quiet).
     *  Since target 26 Android drops a notification without a channel: before b190 incoming calls showed nothing
     *  when QipIM was not on screen. */
    static final String CH_INCOMING = "jasmin_call_incoming", CH_ONGOING = "jasmin_call_ongoing";

    @SuppressWarnings("deprecation")
    private Notification.Builder builder(String channel) {
        if (android.os.Build.VERSION.SDK_INT < 26) {
            return new Notification.Builder(app);
        }
        NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm.getNotificationChannel(channel) == null) {
            boolean in = CH_INCOMING.equals(channel);
            android.app.NotificationChannel ch = new android.app.NotificationChannel(channel,
                    str(in ? "s_call_incoming" : "s_call_voice"),
                    in ? NotificationManager.IMPORTANCE_HIGH : NotificationManager.IMPORTANCE_LOW);
            ch.setSound(null, null);
            ch.enableVibration(false);
            ch.enableLights(false);
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(ch);
        }
        return new Notification.Builder(app, channel);
    }

    @SuppressWarnings("deprecation")
    private void notifyIncoming(Calls.Call c) {
        String name = CallPeers.name(c.account, c.peer);
        Notification.Builder b = builder(CH_INCOMING)
                .setSmallIcon(R.drawable.icq_msg_in)
                .setContentTitle(name)
                .setContentText(str("s_call_incoming"))
                .setCategory(Notification.CATEGORY_CALL)
                .setPriority(Notification.PRIORITY_MAX)
                .setOngoing(true)
                .setAutoCancel(false)
                .setSound(null)
                .setVibrate(null)
                .setContentIntent(screen(false))
                .setFullScreenIntent(screen(false), true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(0, str("s_call_decline"), action(ACTION_DECLINE))
                .addAction(0, str("s_call_answer"), screen(true));
        ((NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE)).notify(NOTIFY_ID, b.build());
    }

    @SuppressWarnings("deprecation")
    private void notifyOngoing(Calls.Call c) {
        String name = CallPeers.name(c.account, c.peer);
        Notification.Builder b = builder(CH_ONGOING)
                .setSmallIcon(R.drawable.icq_msg_in)
                .setContentTitle(str("s_call_ongoing", name))
                .setContentText(c.state == Calls.ACTIVE ? "" : stateText(app, c))
                .setCategory(Notification.CATEGORY_CALL)
                .setPriority(Notification.PRIORITY_HIGH)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSound(null)
                .setContentIntent(screen(false))
                .addAction(0, str("s_call_hangup"), action(ACTION_HANGUP));
        if (c.state == Calls.ACTIVE && c.connectedAt > 0) {
            b.setUsesChronometer(true).setWhen(c.connectedAt).setShowWhen(true);
        }
        ((NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE)).notify(NOTIFY_ID, b.build());
    }
}
