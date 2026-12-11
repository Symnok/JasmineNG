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

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;


/** Build 155: the Decline and Hang up buttons of the call notifications. */
public class CallActionReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        Calls.Call c = Calls.current();
        if (c == null) {
            return;
        }
        if (CallCenter.ACTION_DECLINE.equals(intent.getAction())) {
            c.decline();
        } else if (CallCenter.ACTION_HANGUP.equals(intent.getAction())) {
            c.hangup();
        }
    }
}
