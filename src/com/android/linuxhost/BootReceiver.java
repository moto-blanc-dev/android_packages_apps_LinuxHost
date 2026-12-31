/*
 * Copyright (C) 2026 Mainline Linux Android Bridge Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.linuxhost;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Starts LinuxWindowService automatically after Android finishes booting.
 */
public final class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "LinuxHostBoot";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            Log.i(TAG, "BOOT_COMPLETED received; starting LinuxWindowService");
            LinuxWindowService.ensureStarted(context);
        }
    }
}
