/*
 * QipIM - voice calls
 * Copyright (C) 2026 Symnok
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * This file is part of QipIM: https://github.com/Symnok/QipIM-Android
 * Based on QipIM by Symnok - https://github.com/Symnok/QipIM-Android (changed for JasmineNeo, 2026)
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

import android.content.Context;
import android.util.Log;

import org.webrtc.PeerConnectionFactory;
import org.webrtc.audio.AudioDeviceModule;
import org.webrtc.audio.JavaAudioDeviceModule;

/**
 * Build 154: the one WebRTC engine of the app (Jabber voice calls, audio only). Made on first use and kept for the
 * life of the process: WebRTC's factory and its audio device are not meant to be made and dropped per call.
 */
public final class WebRtc {
    private static final String TAG = "jasmin/call";
    private static PeerConnectionFactory factory;
    private static AudioDeviceModule audio;
    private static String error;

    private WebRtc() {
    }

    /** The factory, or null when WebRTC could not start on this phone (why: {@link #error()}). */
    public static synchronized PeerConnectionFactory factory(Context c) {
        if (factory != null || error != null) {
            return factory;
        }
        try {
            Context app = c.getApplicationContext();
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(app)
                    .createInitializationOptions());
            audio = JavaAudioDeviceModule.builder(app)
                    .setUseHardwareAcousticEchoCanceler(true)
                    .setUseHardwareNoiseSuppressor(true)
                    .createAudioDeviceModule();
            factory = PeerConnectionFactory.builder()
                    .setAudioDeviceModule(audio)
                    .createPeerConnectionFactory();
            Log.i(TAG, "WebRTC ready");
        } catch (Throwable t) {
            error = t.toString();
            Log.e(TAG, "WebRTC failed to start", t);
        }
        return factory;
    }

    /** Why {@link #factory} returned null. */
    public static synchronized String error() {
        return error;
    }

    /** Mutes or unmutes the microphone for every call. */
    public static synchronized void setMicMuted(boolean muted) {
        if (audio != null) {
            audio.setMicrophoneMute(muted);
        }
    }
}
