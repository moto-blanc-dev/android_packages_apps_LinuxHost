/*
 * Copyright (C) 2026 Mainline Linux Android Bridge Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.linuxhost;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.text.TextUtils;

/**
 * Transparent trampoline Activity invoked by pinned Home screen & dynamic shortcuts.
 * Opens LinuxWindowActivity immediately in the centered-icon loading state and finishes
 * seamlessly so the new Task owns the full launch lifecycle.
 */
public final class ShortcutLaunchActivity extends Activity {
    public static final String ACTION_LAUNCH_APP = "com.android.linuxhost.ACTION_LAUNCH_APP";
    public static final String EXTRA_APP_ID = "com.android.linuxhost.EXTRA_APP_ID";
    public static final String EXTRA_APP_NAME = "com.android.linuxhost.EXTRA_APP_NAME";
    public static final String EXTRA_APP_ICON = "com.android.linuxhost.EXTRA_APP_ICON";
    public static final String EXTRA_STARTUP_WM_CLASS = "com.android.linuxhost.EXTRA_STARTUP_WM_CLASS";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        String appId = intent != null ? intent.getStringExtra(EXTRA_APP_ID) : null;
        String appName = intent != null ? intent.getStringExtra(EXTRA_APP_NAME) : null;
        String iconName = intent != null ? intent.getStringExtra(EXTRA_APP_ICON) : null;
        String startupWmClass = intent != null
                ? intent.getStringExtra(EXTRA_STARTUP_WM_CLASS) : null;

        if (TextUtils.isEmpty(appId)) {
            finish();
            return;
        }

        AppPreferences prefs = new AppPreferences(this);
        if (TextUtils.isEmpty(appName)) {
            appName = prefs.getCachedAppName(appId);
        }
        if (TextUtils.isEmpty(iconName)) {
            iconName = prefs.getCachedAppIcon(appId);
        }
        if (TextUtils.isEmpty(startupWmClass)) {
            startupWmClass = prefs.getCachedStartupWmClass(appId);
        }
        prefs.recordRecentLaunch(appId, appName, iconName, startupWmClass);

        String cacheKey = !TextUtils.isEmpty(iconName)
                ? ("icon:" + iconName + ":128")
                : ("app:" + appId + ":128");
        Bitmap cachedBmp = SysBridgeClient.getCachedIcon(cacheKey);

        LinuxWindowActivity.launchPendingApp(
                this, appId, appName, iconName, startupWmClass, "", cachedBmp);

        overridePendingTransition(0, 0);
        finish();
    }
}
