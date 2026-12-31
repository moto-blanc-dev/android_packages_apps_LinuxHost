/*
 * Copyright (C) 2026 Mainline Linux Android Bridge Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.linuxhost;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.WindowConfiguration;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import android.util.SparseArray;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.SystemBarStyle;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.color.DynamicColors;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Top-level Android Activity hosting a single native Linux Wayland/XWayland window
 * as a real Android Task (Recents, Split-Screen, PiP, Fold/Unfold, Freeform).
 *
 * Also handles the seamless full-screen launch loading state displaying only the
 * centered borderless app icon until the Linux window maps and presents its first frame.
 */
public class LinuxWindowActivity extends AppCompatActivity
        implements WindowRegistry.WindowHostActivity, LinuxSurfaceView.SizeListener {
    private static final String TAG = "LinuxWindowActivity";

    public static final String EXTRA_LAUNCH_TOKEN = "com.android.linuxhost.EXTRA_LAUNCH_TOKEN";
    public static final String EXTRA_APP_ID = "com.android.linuxhost.EXTRA_APP_ID";
    public static final String EXTRA_APP_NAME = "com.android.linuxhost.EXTRA_APP_NAME";
    public static final String EXTRA_APP_ICON = "com.android.linuxhost.EXTRA_APP_ICON";
    public static final String EXTRA_STARTUP_WM_CLASS = "com.android.linuxhost.EXTRA_STARTUP_WM_CLASS";

    private static final long PENDING_LAUNCH_TIMEOUT_MS = 25000L;
    private static final long FIRST_FRAME_FALLBACK_MS = 1800L;
    private static final int LOADING_ICON_SIZE_DP = 76;

    protected int mWinId = 0;
    protected long mLaunchToken = 0L;
    protected FrameLayout mRootContainer;
    protected FrameLayout mSurfaceContainer;
    protected FrameLayout mLoadingOverlay;
    protected ImageView mLoadingIconView;
    protected LinuxSurfaceView mSurfaceView;
    protected AppPreferences mPrefs;

    protected float mScale = DisplayScaleResolver.DEFAULT_SCALE;
    protected boolean mPointerMode = false;
    protected int mBackAction = AppPreferences.BACK_ACTION_NAV_BACK;
    protected boolean mTapResummonIme = true;
    protected boolean mFreeform = false;
    protected boolean mFocused = false;
    protected boolean mSuspended = false;
    protected boolean mDestroyedByHost = false;

    protected String mAppId = "";
    protected String mAppDisplayName = "";
    protected String mAppIconName = "";
    protected String mStartupWmClass = "";
    protected Bitmap mDisplayIcon;

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mBgExecutor = Executors.newSingleThreadExecutor();
    private final SparseArray<LinuxPopupOverlay> mPopups = new SparseArray<>();
    private Runnable mPendingTimeoutRunnable;
    private Runnable mRevealFallbackRunnable;
    private String mLastTaskDescLabel;
    private Bitmap mLastTaskDescIcon;
    private int mLastTaskDescBgColor = 0;

    /**
     * Immediately opens a dedicated Android Task in the loading state (centered borderless
     * app icon) and spawns the Linux application in the background.
     */
    public static void launchPendingApp(Context context, String appId, @Nullable String appName,
            @Nullable String iconName, @Nullable String startupWmClass, @Nullable String exec,
            @Nullable Bitmap cachedIcon) {
        launchPendingApp(context, appId, appName, iconName, startupWmClass, exec, cachedIcon, false);
    }

    public static void launchPendingApp(Context context, String appId, @Nullable String appName,
            @Nullable String iconName, @Nullable String startupWmClass, @Nullable String exec,
            @Nullable Bitmap cachedIcon, boolean launchInFreeformWindow) {
        if (context == null || TextUtils.isEmpty(appId)) return;
        LinuxWindowService.ensureStarted(context);

        String resolvedName = !TextUtils.isEmpty(appName) ? appName : appId;
        WindowRegistry.PendingLaunch pending = WindowRegistry.get().createPendingLaunch(
                appId, resolvedName, iconName, startupWmClass, exec, cachedIcon);

        Intent intent = new Intent(context, LinuxWindowActivity.class);
        intent.setData(Uri.parse("linux-host://launch/" + pending.launchToken));
        intent.putExtra(EXTRA_LAUNCH_TOKEN, pending.launchToken);
        intent.putExtra(EXTRA_APP_ID, appId);
        intent.putExtra(EXTRA_APP_NAME, resolvedName);
        if (!TextUtils.isEmpty(iconName)) {
            intent.putExtra(EXTRA_APP_ICON, iconName);
        }
        if (!TextUtils.isEmpty(startupWmClass)) {
            intent.putExtra(EXTRA_STARTUP_WM_CLASS, startupWmClass);
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_NEW_DOCUMENT
                | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        try {
            if (launchInFreeformWindow) {
                ActivityOptions options = ActivityOptions.makeBasic();
                options.setLaunchWindowingMode(WindowConfiguration.WINDOWING_MODE_FREEFORM);
                context.startActivity(intent, options.toBundle());
            } else {
                context.startActivity(intent);
            }
        } catch (Exception e) {
            WindowRegistry.get().cancelPendingLaunch(pending.launchToken);
            Log.e(TAG, "Failed to launch pending LinuxWindowActivity for " + appId, e);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);

        Intent intent = getIntent();
        mWinId = extractWinId(intent);
        mLaunchToken = intent != null ? intent.getLongExtra(EXTRA_LAUNCH_TOKEN, 0L) : 0L;

        if (mWinId <= 0 && mLaunchToken <= 0L) {
            Log.w(TAG, "Missing valid win_id or launch_token; finishing");
            finish();
            return;
        }

        mPrefs = new AppPreferences(this);
        Configuration initConfig = getResources().getConfiguration();
        mScale = DisplayScaleResolver.resolveScale(this, initConfig);
        mFreeform = isFreeformConfig(initConfig);

        WindowRegistry.WindowRecord rec = mWinId > 0 ? WindowRegistry.get().getWindow(mWinId) : null;
        if (mWinId > 0) {
            if (rec != null) {
                rec.closeRequestedByRecents = false;
                rec.swipedFromRecents = false;
            }
            initMetadataFromRecord(rec);
            applyAppPreferences(rec);
        } else {
            initMetadataFromLaunchIntent(intent);
            applyAppPreferencesForKey(mAppId);
        }

        setupWindowChrome();
        setupRootContent();
        updateSystemBarsAppearance(isNightMode(getResources().getConfiguration()));
        setupBackHandler();
        updateTaskDescription(rec);

        if (mWinId > 0) {
            WindowRegistry.get().registerActivity(mWinId, this);
            replayCachedImeState(rec);
            if (mLoadingOverlay != null) {
                armRevealFallback();
            }
            drainPendingDialogsForCurrentWindow();
        } else {
            startPendingLaunchFlow();
        }
    }

    private void initMetadataFromRecord(@Nullable WindowRegistry.WindowRecord rec) {
        if (rec == null) return;
        mAppId = rec.appId != null ? rec.appId : "";
        mDisplayIcon = rec.icon;
        if (!TextUtils.isEmpty(rec.displayName)) {
            mAppDisplayName = rec.displayName;
        } else if (!TextUtils.isEmpty(rec.appId)) {
            SysBridgeClient.LinuxAppInfo match = SysBridgeClient.findAppByIdentifier(rec.appId);
            if (match != null && !TextUtils.isEmpty(match.name)) {
                mAppDisplayName = match.name;
                rec.displayName = match.name;
            }
        }
    }

    private void initMetadataFromLaunchIntent(@Nullable Intent intent) {
        WindowRegistry.PendingLaunch pending = WindowRegistry.get().getPendingLaunch(mLaunchToken);
        if (pending != null) {
            mAppId = pending.appId;
            mAppDisplayName = pending.appName;
            mAppIconName = pending.iconName;
            mStartupWmClass = pending.startupWmClass;
            mDisplayIcon = pending.icon;
        }
        if (intent != null) {
            if (TextUtils.isEmpty(mAppId)) {
                mAppId = safeStr(intent.getStringExtra(EXTRA_APP_ID));
            }
            if (TextUtils.isEmpty(mAppDisplayName)) {
                mAppDisplayName = safeStr(intent.getStringExtra(EXTRA_APP_NAME));
            }
            if (TextUtils.isEmpty(mAppIconName)) {
                mAppIconName = safeStr(intent.getStringExtra(EXTRA_APP_ICON));
            }
            if (TextUtils.isEmpty(mStartupWmClass)) {
                mStartupWmClass = safeStr(intent.getStringExtra(EXTRA_STARTUP_WM_CLASS));
            }
        }
        if (mDisplayIcon == null) {
            String key = !TextUtils.isEmpty(mAppIconName)
                    ? ("icon:" + mAppIconName + ":128")
                    : ("app:" + mAppId + ":128");
            mDisplayIcon = SysBridgeClient.getCachedIcon(key);
        }
    }

    private void startPendingLaunchFlow() {
        WindowRegistry.get().attachPendingLaunchActivity(mLaunchToken, this);

        // Fetch high-res icon asynchronously if not already in memory cache.
        if (mDisplayIcon == null && (!TextUtils.isEmpty(mAppId) || !TextUtils.isEmpty(mAppIconName))) {
            final long token = mLaunchToken;
            final String appId = mAppId;
            final String iconName = mAppIconName;
            mBgExecutor.execute(() -> {
                Bitmap bmp = SysBridgeClient.fetchAppIcon(appId, iconName, 192);
                if (bmp == null) return;
                WindowRegistry.get().setPendingLaunchIcon(token, bmp);
                mMainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (mDisplayIcon == null) {
                        mDisplayIcon = bmp;
                        updateLoadingIconView();
                        updateTaskDescription(mWinId > 0 ? WindowRegistry.get().getWindow(mWinId) : null);
                    }
                });
            });
        }

        // Launch the Linux app via sys.sock on background thread.
        final long token = mLaunchToken;
        final String appId = mAppId;
        final AppPreferences.EffectiveSettings effective =
                mPrefs.getEffectiveSettings(mAppId, mStartupWmClass);
        final float launchScale = DisplayScaleResolver.resolveScale(this);

        mBgExecutor.execute(() -> {
            SysBridgeClient.LaunchResult res = SysBridgeClient.launchApp(
                    appId,
                    effective.allowXwayland,
                    launchScale,
                    effective.extraArgs,
                    effective.extraEnv);
            if (!res.ok) {
                Log.w(TAG, "apps_launch failed for " + appId + ": " + res.error);
                WindowRegistry.get().cancelPendingLaunch(token);
                mMainHandler.post(() -> {
                    if (!isFinishing() && !isDestroyed() && mWinId <= 0) {
                        Toast.makeText(this, R.string.launch_failed, Toast.LENGTH_SHORT).show();
                        finishAndRemoveTask();
                    }
                });
            } else if (res.pid > 0) {
                WindowRegistry.get().setPendingLaunchPid(token, res.pid);
            }
        });

        mPendingTimeoutRunnable = () -> {
            if (mWinId <= 0 && !isFinishing() && !isDestroyed()) {
                Log.w(TAG, "Timed out waiting for Linux window for " + mAppId);
                WindowRegistry.get().cancelPendingLaunch(mLaunchToken);
                finishAndRemoveTask();
            }
        };
        mMainHandler.postDelayed(mPendingTimeoutRunnable, PENDING_LAUNCH_TIMEOUT_MS);
    }

    /**
     * Called by LinuxWindowService when `window_created` matches this waiting loading screen.
     */
    public void attachLaunchedWindow(WindowRegistry.WindowRecord rec) {
        mMainHandler.post(() -> {
            if (isFinishing() || isDestroyed() || rec == null || rec.winId <= 0) return;
            if (mWinId > 0) return;

            cancelPendingTimeout();
            mWinId = rec.winId;
            mLaunchToken = 0L;

            if (!TextUtils.isEmpty(rec.appId)) {
                mAppId = rec.appId;
            }
            if (!TextUtils.isEmpty(rec.displayName)) {
                mAppDisplayName = rec.displayName;
            } else if (!TextUtils.isEmpty(mAppDisplayName)) {
                rec.displayName = mAppDisplayName;
            }
            if (rec.icon != null) {
                mDisplayIcon = rec.icon;
                updateLoadingIconView();
            } else if (mDisplayIcon != null) {
                rec.icon = mDisplayIcon;
            }

            applyAppPreferences(rec);
            updateTaskDescription(rec);

            WindowRegistry.get().registerActivity(mWinId, this);
            attachSurfaceViewForWindow();
            replayCachedImeState(rec);
            if (mFocused) {
                NativeWmBridge.sendFocusWindow(mWinId, true);
            }
            sendConfigureIfReady();
            armRevealFallback();
            drainPendingDialogsForCurrentWindow();
        });
    }

    public void dismissPendingLaunch() {
        mMainHandler.post(() -> {
            cancelPendingTimeout();
            if (mWinId <= 0 && !isFinishing() && !isDestroyed()) {
                mLaunchToken = 0L;
                finishAndRemoveTask();
            }
        });
    }

    protected void setupWindowChrome() {
        boolean night = isNightMode(getResources().getConfiguration());
        SystemBarStyle barStyle = night
                ? SystemBarStyle.dark(Color.TRANSPARENT)
                : SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT);
        EdgeToEdge.enable(this, barStyle, barStyle);

        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        getWindow().setAttributes(lp);
    }

    protected void updateSystemBarsAppearance(boolean night) {
        getWindow().setStatusBarContrastEnforced(false);
        getWindow().setNavigationBarContrastEnforced(false);
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (controller != null) {
            controller.setAppearanceLightStatusBars(!night);
            controller.setAppearanceLightNavigationBars(!night);
        }
    }

    protected void setupRootContent() {
        boolean night = isNightMode(getResources().getConfiguration());
        int surfaceColor = resolveSurfaceColor(night);

        mRootContainer = new FrameLayout(this);
        mRootContainer.setBackgroundColor(surfaceColor);

        mSurfaceContainer = new FrameLayout(this);
        mRootContainer.addView(mSurfaceContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ViewCompat.setOnApplyWindowInsetsListener(mSurfaceContainer, (view, windowInsets) -> {
            Insets safe = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout()
                            | WindowInsetsCompat.Type.ime());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            boolean imeVisible = windowInsets.isVisible(WindowInsetsCompat.Type.ime());
            if (mSurfaceView != null) {
                mSurfaceView.setImeVisible(imeVisible);
            }
            return WindowInsetsCompat.CONSUMED;
        });

        if (mWinId > 0) {
            attachSurfaceViewForWindow();
        }

        // Full-screen borderless centered-icon loading overlay (removed on first presented frame).
        mLoadingOverlay = new FrameLayout(this);
        mLoadingOverlay.setBackgroundColor(surfaceColor);
        mLoadingOverlay.setClickable(true);
        mLoadingOverlay.setFocusable(false);

        int iconSizePx = Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, LOADING_ICON_SIZE_DP,
                getResources().getDisplayMetrics()));
        mLoadingIconView = new ImageView(this);
        mLoadingIconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        mLoadingIconView.setBackground(null);
        mLoadingIconView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        updateLoadingIconView();

        FrameLayout.LayoutParams iconLp = new FrameLayout.LayoutParams(iconSizePx, iconSizePx);
        iconLp.gravity = Gravity.CENTER;
        mLoadingOverlay.addView(mLoadingIconView, iconLp);

        mRootContainer.addView(mLoadingOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(mRootContainer);
    }

    private void attachSurfaceViewForWindow() {
        if (mSurfaceView != null || mSurfaceContainer == null || mWinId <= 0) return;
        mSurfaceView = new LinuxSurfaceView(this, mWinId, 0, false, this);
        mSurfaceView.setScale(mScale);
        mSurfaceView.setPointerModeForTouch(mPointerMode);
        mSurfaceView.setTapResummonImeEnabled(mTapResummonIme);
        mSurfaceView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or_, ob) -> {
            for (int i = 0; i < mPopups.size(); i++) {
                mPopups.valueAt(i).syncAnchorPosition();
            }
        });
        mSurfaceContainer.addView(mSurfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mSurfaceView.requestFocus();
    }

    private void updateLoadingIconView() {
        if (mLoadingIconView == null) return;
        if (mDisplayIcon != null) {
            mLoadingIconView.setImageBitmap(mDisplayIcon);
        } else {
            mLoadingIconView.setImageResource(R.drawable.ic_linux_app_default);
        }
    }

    private void armRevealFallback() {
        cancelRevealFallback();
        if (mLoadingOverlay == null) return;
        mRevealFallbackRunnable = this::hideLoadingOverlay;
        mMainHandler.postDelayed(mRevealFallbackRunnable, FIRST_FRAME_FALLBACK_MS);
    }

    private void hideLoadingOverlay() {
        cancelRevealFallback();
        final View overlay = mLoadingOverlay;
        if (overlay == null) return;
        mLoadingOverlay = null;
        mLoadingIconView = null;
        overlay.animate()
                .alpha(0f)
                .setDuration(120L)
                .withEndAction(() -> {
                    if (mRootContainer != null) {
                        mRootContainer.removeView(overlay);
                    }
                    if (mSurfaceView != null) {
                        mSurfaceView.onHostWindowReady();
                    }
                })
                .start();
    }

    private void cancelPendingTimeout() {
        if (mPendingTimeoutRunnable != null) {
            mMainHandler.removeCallbacks(mPendingTimeoutRunnable);
            mPendingTimeoutRunnable = null;
        }
    }

    private void cancelRevealFallback() {
        if (mRevealFallbackRunnable != null) {
            mMainHandler.removeCallbacks(mRevealFallbackRunnable);
            mRevealFallbackRunnable = null;
        }
    }

    private void drainPendingDialogsForCurrentWindow() {
        if (mWinId <= 0) return;
        List<WindowRegistry.WindowRecord> pendingDialogs =
                WindowRegistry.get().drainPendingDialogs(mWinId);
        for (WindowRegistry.WindowRecord dialog : pendingDialogs) {
            if (!dialog.destroyedByHost) {
                LinuxWindowService.launchDialogFromParent(this, dialog);
            }
        }
    }

    protected void setupBackHandler() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (mWinId <= 0) {
                    cancelPendingTimeout();
                    if (mLaunchToken > 0L) {
                        WindowRegistry.get().cancelPendingLaunch(mLaunchToken);
                        mLaunchToken = 0L;
                    }
                    finishAndRemoveTask();
                    return;
                }
                if (mPopups.size() > 0) {
                    int popupId = mPopups.keyAt(mPopups.size() - 1);
                    NativeWmBridge.sendDismissPopup(popupId);
                    return;
                }
                onBackRequested();
            }
        });
    }

    protected void onBackRequested() {
        if (mWinId <= 0) return;
        long now = SystemClock.uptimeMillis();
        switch (mBackAction) {
            case AppPreferences.BACK_ACTION_ESC:
                NativeWmBridge.sendKeyEvent(mWinId, LinuxKeyMap.EVDEV_KEY_ESC, true, 0, 0, 0, now);
                NativeWmBridge.sendKeyEvent(mWinId, LinuxKeyMap.EVDEV_KEY_ESC, false, 0, 0, 0, now);
                break;
            case AppPreferences.BACK_ACTION_ALT_LEFT:
                NativeWmBridge.sendKeyEvent(mWinId, LinuxKeyMap.EVDEV_KEY_LEFTALT, true,
                        NativeWmBridge.MOD_ALT, 0, 0, now);
                NativeWmBridge.sendKeyEvent(mWinId, LinuxKeyMap.EVDEV_KEY_LEFT, true,
                        NativeWmBridge.MOD_ALT, 0, 0, now);
                NativeWmBridge.sendKeyEvent(mWinId, LinuxKeyMap.EVDEV_KEY_LEFT, false,
                        NativeWmBridge.MOD_ALT, 0, 0, now);
                NativeWmBridge.sendKeyEvent(mWinId, LinuxKeyMap.EVDEV_KEY_LEFTALT, false,
                        0, 0, 0, now);
                break;
            case AppPreferences.BACK_ACTION_NAV_BACK:
            default:
                NativeWmBridge.sendKeyEvent(mWinId, LinuxKeyMap.EVDEV_KEY_BACK, true, 0, 0, 0, now);
                NativeWmBridge.sendKeyEvent(mWinId, LinuxKeyMap.EVDEV_KEY_BACK, false, 0, 0, 0, now);
                break;
        }
    }

    protected void applyAppPreferences(@Nullable WindowRegistry.WindowRecord rec) {
        String key = (rec != null && !TextUtils.isEmpty(rec.appId)) ? rec.appId : mAppId;
        applyAppPreferencesForKey(key);
    }

    protected void applyAppPreferencesForKey(String appKey) {
        float newScale = DisplayScaleResolver.resolveScale(
                this, getResources().getConfiguration(), mScale);
        if (Math.abs(newScale - mScale) > 0.01f) {
            Log.i(TAG, "Display scale updated in prefs win=" + mWinId
                    + ": " + mScale + " -> " + newScale + " freeform=" + mFreeform);
            mScale = newScale;
        }
        AppPreferences.EffectiveSettings settings = mPrefs.getEffectiveSettings(appKey);
        mPointerMode = settings.pointerMode;
        mBackAction = settings.backAction;
        mTapResummonIme = settings.tapResummonIme;
        if (mSurfaceView != null) {
            mSurfaceView.setScale(mScale);
            mSurfaceView.setPointerModeForTouch(mPointerMode);
            mSurfaceView.setTapResummonImeEnabled(mTapResummonIme);
        }
        for (int i = 0; i < mPopups.size(); i++) {
            mPopups.valueAt(i).setPointerModeForTouch(mPointerMode);
        }
    }

    protected void replayCachedImeState(@Nullable WindowRegistry.WindowRecord rec) {
        if (rec == null || mSurfaceView == null || !rec.imeEnabled) return;
        boolean show = rec.imeShowPending;
        rec.imeShowPending = false;
        mSurfaceView.applyImeState(true, show, rec.imeHint, rec.imePurpose,
                rec.imeSurroundingText, rec.imeSurroundingCursor);
    }

    protected static boolean isFreeformConfig(@Nullable Configuration config) {
        if (config == null) return false;
        try {
            int wm = config.windowConfiguration.getWindowingMode();
            return wm == WindowConfiguration.WINDOWING_MODE_FREEFORM;
        } catch (Throwable ignored) {
            return false;
        }
    }

    protected boolean isFreeformMode() {
        return mFreeform;
    }

    protected void sendConfigureIfReady() {
        if (mWinId <= 0 || mSurfaceView == null || !mSurfaceView.isSurfaceReady()) return;
        int w = mSurfaceView.getSurfaceWidth();
        int h = mSurfaceView.getSurfaceHeight();
        if (w <= 0 || h <= 0) return;
        NativeWmBridge.sendConfigure(
                mWinId, w, h, mScale, mFocused, mSuspended, isFreeformMode());
    }

    @Override
    protected void onStart() {
        super.onStart();
        mSuspended = false;
        sendConfigureIfReady();
    }

    @Override
    protected void onResume() {
        super.onResume();
        mSuspended = false;
        Configuration cfg = getResources().getConfiguration();
        mFreeform = isFreeformConfig(cfg);
        updateSystemBarsAppearance(isNightMode(cfg));
        if (mWinId > 0) {
            WindowRegistry.WindowRecord rec = WindowRegistry.get().getWindow(mWinId);
            applyAppPreferences(rec);
            if (mSurfaceView != null) {
                mSurfaceView.requestFocus();
            }
            sendConfigureIfReady();
        }
    }

    @Override
    public void onTopResumedActivityChanged(boolean isTopResumedActivity) {
        super.onTopResumedActivityChanged(isTopResumedActivity);
        if (isTopResumedActivity) {
            mSuspended = false;
            if (mSurfaceView != null) {
                mSurfaceView.requestFocus();
                mSurfaceView.onHostWindowReady();
            }
            LinuxWindowService.notifyWindowFocused();
            if (mWinId > 0) {
                WindowRegistry.WindowRecord rec = WindowRegistry.get().getWindow(mWinId);
                applyAppPreferences(rec);
                if (mFocused) {
                    NativeWmBridge.sendFocusWindow(mWinId, true);
                    sendConfigureIfReady();
                }
            }
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        mFocused = hasFocus;
        if (hasFocus) {
            updateSystemBarsAppearance(isNightMode(getResources().getConfiguration()));
            if (mSurfaceView != null) {
                mSurfaceView.requestFocus();
            }
            LinuxWindowService.notifyWindowFocused();
        } else {
            dismissAllPopups(true);
        }
        if (mWinId > 0) {
            NativeWmBridge.sendFocusWindow(mWinId, hasFocus);
            sendConfigureIfReady();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        mSuspended = true;
        sendConfigureIfReady();
        if (mSurfaceView != null) {
            mSurfaceView.hideIme();
        }
        dismissAllPopups(true);
    }

    private boolean applyConfigurationUpdate(Configuration newConfig) {
        if (newConfig == null) return false;
        boolean oldFreeform = mFreeform;
        mFreeform = isFreeformConfig(newConfig);
        boolean night = isNightMode(newConfig);
        int surfaceColor = resolveSurfaceColor(night);
        if (mRootContainer != null && mSurfaceContainer != null) {
            mRootContainer.setBackgroundColor(surfaceColor);
        }
        if (mLoadingOverlay != null) {
            mLoadingOverlay.setBackgroundColor(surfaceColor);
        }
        updateSystemBarsAppearance(night);
        updateTaskDescription(mWinId > 0 ? WindowRegistry.get().getWindow(mWinId) : null, newConfig);

        boolean scaleChanged = false;
        float newScale = DisplayScaleResolver.resolveScale(this, newConfig, mScale);
        if (Math.abs(newScale - mScale) > 0.01f) {
            Log.i(TAG, "Display scale changed win=" + mWinId + ": " + mScale + " -> " + newScale
                    + " freeform=" + mFreeform
                    + " maxBounds=" + newConfig.windowConfiguration.getMaxBounds()
                    + " bounds=" + newConfig.windowConfiguration.getBounds()
                    + " swDp=" + newConfig.smallestScreenWidthDp
                    + " dpi=" + newConfig.densityDpi);
            mScale = newScale;
            scaleChanged = true;
            if (mSurfaceView != null) {
                mSurfaceView.setScale(mScale);
            }
            dismissAllPopups(true);
        }
        return scaleChanged || (oldFreeform != mFreeform);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (applyConfigurationUpdate(newConfig)) {
            sendConfigureIfReady();
        }
    }

    @Override
    public void onMultiWindowModeChanged(boolean isInMultiWindowMode, Configuration newConfig) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig);
        applyConfigurationUpdate(newConfig);
        dismissAllPopups(true);
        sendConfigureIfReady();
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode,
            Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        applyConfigurationUpdate(newConfig);
        if (isInPictureInPictureMode) {
            dismissAllPopups(true);
        }
        sendConfigureIfReady();
    }

    @Override
    protected void onDestroy() {
        cancelPendingTimeout();
        cancelRevealFallback();
        mBgExecutor.shutdownNow();
        dismissAllPopups(true);

        if (mLaunchToken > 0L) {
            WindowRegistry.get().cancelPendingLaunch(mLaunchToken);
            mLaunchToken = 0L;
        }
        if (mWinId > 0) {
            WindowRegistry.get().unregisterActivity(mWinId, this);
        }
        if (mSurfaceView != null) {
            mSurfaceView.detachSwapchain(true);
        }
        WindowRegistry.WindowRecord rec = mWinId > 0 ? WindowRegistry.get().getWindow(mWinId) : null;
        boolean hostDestroyed = mDestroyedByHost || (rec != null && rec.destroyedByHost);
        if (isFinishing() && !hostDestroyed && mWinId > 0) {
            boolean alreadySent = (rec != null && rec.closeRequestedByRecents);
            if (rec != null && rec.parentWinId == 0) {
                rec.taskId = -1;
                rec.closeRequestedByRecents = true;
            }
            if (!alreadySent) {
                NativeWmBridge.sendCloseWindow(mWinId, false);
            }
        }
        super.onDestroy();
    }

    // --- LinuxSurfaceView.SizeListener ---

    @Override
    public void onSurfaceReadyOrResized(int physW, int physH) {
        if (mPopups.size() > 0) {
            dismissAllPopups(true);
        }
        sendConfigureIfReady();
    }

    @Override
    public void onSurfaceDestroyed() {
        dismissAllPopups(true);
    }

    // --- WindowRegistry.WindowHostActivity ---

    @Override
    public int getWinId() {
        return mWinId;
    }

    @Override
    public Activity asActivity() {
        return this;
    }

    @Override
    public void onWindowMetadataUpdated(WindowRegistry.WindowRecord record) {
        runOnUiThread(() -> {
            if (record != null) {
                if (!TextUtils.isEmpty(record.displayName)) {
                    mAppDisplayName = record.displayName;
                }
                if (record.icon != null) {
                    mDisplayIcon = record.icon;
                    updateLoadingIconView();
                }
            }
            applyAppPreferences(record);
            updateTaskDescription(record);
            sendConfigureIfReady();
        });
    }

    @Override
    public void onFirstFramePresented() {
        runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed()) {
                hideLoadingOverlay();
            }
        });
    }

    @Override
    public void onHostDestroyed() {
        mDestroyedByHost = true;
        runOnUiThread(() -> {
            dismissAllPopups(false);
            if (!isFinishing() && !isDestroyed()) {
                finishAndRemoveTask();
            }
        });
    }

    @Override
    public void onImeState(boolean enabled, boolean showKeyboard, int hint, int purpose,
            String surroundingText, int surroundingCursor) {
        runOnUiThread(() -> {
            if (mSurfaceView != null && !isFinishing() && !isDestroyed()) {
                mSurfaceView.applyImeState(enabled, showKeyboard, hint, purpose,
                        surroundingText, surroundingCursor);
            }
        });
    }

    @Override
    public void onPopupCreated(int popupId, int x, int y, int w, int h) {
        runOnUiThread(() -> {
            if (mSurfaceView == null || isFinishing() || isDestroyed()) return;
            LinuxPopupOverlay existing = mPopups.get(popupId);
            if (existing != null) {
                existing.reposition(x, y, w, h, mScale);
                return;
            }
            LinuxPopupOverlay overlay = new LinuxPopupOverlay(
                    this, mSurfaceView, mWinId, popupId, x, y, w, h, mScale, mPointerMode);
            mPopups.put(popupId, overlay);
            overlay.show();
        });
    }

    @Override
    public void onPopupRepositioned(int popupId, int x, int y, int w, int h) {
        runOnUiThread(() -> {
            LinuxPopupOverlay overlay = mPopups.get(popupId);
            if (overlay != null) {
                overlay.reposition(x, y, w, h, mScale);
            }
        });
    }

    @Override
    public void onPopupDestroyed(int popupId) {
        runOnUiThread(() -> {
            LinuxPopupOverlay overlay = mPopups.get(popupId);
            if (overlay != null) {
                mPopups.remove(popupId);
                overlay.destroy(false);
            }
        });
    }

    @Override
    public void onConnectionRestored() {
        runOnUiThread(() -> {
            if (mSurfaceView != null) {
                mSurfaceView.reRegisterSwapchainIfReady();
                sendConfigureIfReady();
            }
        });
    }

    private void dismissAllPopups(boolean sendUnregister) {
        for (int i = 0; i < mPopups.size(); i++) {
            mPopups.valueAt(i).destroy(sendUnregister);
        }
        mPopups.clear();
    }

    protected void updateTaskDescription(@Nullable WindowRegistry.WindowRecord rec) {
        updateTaskDescription(rec, getResources().getConfiguration());
    }

    protected void updateTaskDescription(@Nullable WindowRegistry.WindowRecord rec,
            @Nullable Configuration config) {
        String label = resolveTaskLabel(rec);
        setTitle(label);
        Bitmap icon = (rec != null && rec.icon != null) ? rec.icon : mDisplayIcon;
        int bgColor = resolveSurfaceColor(isNightMode(
                config != null ? config : getResources().getConfiguration()));
        if (TextUtils.equals(label, mLastTaskDescLabel)
                && icon == mLastTaskDescIcon
                && bgColor == mLastTaskDescBgColor) {
            return;
        }
        mLastTaskDescLabel = label;
        mLastTaskDescIcon = icon;
        mLastTaskDescBgColor = bgColor;
        setTaskDescription(new ActivityManager.TaskDescription(
                label,
                icon != null ? Icon.createWithBitmap(icon) : null,
                0, bgColor, 0, 0, 0, 0, false, false,
                ActivityInfo.RESIZE_MODE_RESIZEABLE, -1, -1, 0));
    }

    private String resolveTaskLabel(@Nullable WindowRegistry.WindowRecord rec) {
        if (rec != null && !TextUtils.isEmpty(rec.title)) {
            String trimmedTitle = rec.title.trim();
            if (!trimmedTitle.isEmpty()) {
                return trimmedTitle;
            }
        }
        if (!TextUtils.isEmpty(mAppDisplayName)) {
            return mAppDisplayName;
        }
        if (rec != null && !TextUtils.isEmpty(rec.displayName)) {
            return rec.displayName;
        }
        if (rec != null && !TextUtils.isEmpty(rec.appId)) {
            SysBridgeClient.LinuxAppInfo match = SysBridgeClient.findAppByIdentifier(rec.appId);
            if (match != null && !TextUtils.isEmpty(match.name)) {
                rec.displayName = match.name;
                mAppDisplayName = match.name;
                return match.name;
            }
        }
        if (rec != null && !TextUtils.isEmpty(rec.appId)) {
            return rec.appId;
        }
        if (!TextUtils.isEmpty(mAppId)) {
            return mAppId;
        }
        return getString(R.string.app_name);
    }

    protected int resolveSurfaceColor(boolean night) {
        try {
            return getColor(night
                    ? android.R.color.system_surface_dark
                    : android.R.color.system_surface_light);
        } catch (Throwable ignored) {
            return night ? 0xFF141218 : 0xFFFEF7FF;
        }
    }

    private static boolean isNightMode(Configuration config) {
        return config != null
                && (config.uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    private static String safeStr(@Nullable String s) {
        return s != null ? s : "";
    }

    private static int extractWinId(@Nullable Intent intent) {
        if (intent == null) return 0;
        int id = intent.getIntExtra(LinuxWindowService.EXTRA_WIN_ID, 0);
        if (id > 0) return id;
        Uri uri = intent.getData();
        if (uri != null && ("window".equals(uri.getHost()) || "dialog".equals(uri.getHost()))) {
            String last = uri.getLastPathSegment();
            if (!TextUtils.isEmpty(last)) {
                try {
                    return Integer.parseInt(last);
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return 0;
    }
}
