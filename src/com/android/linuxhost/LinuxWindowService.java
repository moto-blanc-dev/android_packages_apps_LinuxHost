/*
 * Copyright (C) 2026 Mainline Linux Android Bridge Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.linuxhost;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;

import org.json.JSONObject;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Persistent privileged foreground service owning the /run/robot-bridge/linux-wm.sock
 * connection, Android Task lifecycle for Linux windows, and bidirectional clipboard sync.
 */
public final class LinuxWindowService extends Service implements NativeWmBridge.EventCallback {
    private static final String TAG = "LinuxWindowService";
    private static final String CHANNEL_ID = "linux_host";
    private static final int NOTIFICATION_ID = 1001;

    public static final String EXTRA_WIN_ID = "com.android.linuxhost.EXTRA_WIN_ID";
    public static final String EXTRA_PARENT_WIN_ID = "com.android.linuxhost.EXTRA_PARENT_WIN_ID";

    private static volatile LinuxWindowService sInstance;

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService mBgExecutor = Executors.newFixedThreadPool(2);

    private ClipboardBridge mClipboardBridge;
    private Set<Integer> mPreHelloWinIds = new HashSet<>();
    private Set<Integer> mReplayedWinIds = new HashSet<>();
    private Runnable mReplayCleanupRunnable;

    public static void ensureStarted(Context context) {
        if (sInstance != null) return;
        try {
            Intent intent = new Intent(context.getApplicationContext(), LinuxWindowService.class);
            context.getApplicationContext().startForegroundService(intent);
        } catch (Exception e) {
            Log.w(TAG, "Failed to start LinuxWindowService", e);
        }
    }

    public static void notifyWindowFocused() {
        LinuxWindowService svc = sInstance;
        if (svc != null && svc.mClipboardBridge != null) {
            svc.mClipboardBridge.syncAndroidToHostIfChanged();
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        startAsForeground();
        mClipboardBridge = new ClipboardBridge(this);
        mClipboardBridge.start();
        NativeWmBridge.start(NativeWmBridge.DEFAULT_SOCKET_PATH, this);
        // Warm desktop catalog so CLI-launched windows also resolve localized app names.
        mBgExecutor.execute(() -> SysBridgeClient.listApps(true));
        Log.i(TAG, "LinuxWindowService created and socket client started");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        mMainHandler.post(this::reconcileRemovedTasks);
    }

    @Override
    public void onDestroy() {
        if (mReplayCleanupRunnable != null) {
            mMainHandler.removeCallbacks(mReplayCleanupRunnable);
            mReplayCleanupRunnable = null;
        }
        if (mClipboardBridge != null) {
            mClipboardBridge.stop();
        }
        NativeWmBridge.stop();
        mBgExecutor.shutdownNow();
        sInstance = null;
        super.onDestroy();
    }

    private void startAsForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.service_channel_name),
                    NotificationManager.IMPORTANCE_MIN);
            channel.setShowBadge(false);
            channel.setSound(null, null);
            channel.enableVibration(false);
            nm.createNotificationChannel(channel);
        }

        Intent openApps = new Intent(this, LinuxAppsActivity.class);
        openApps.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, openApps, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification notif = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_linux_app_default)
                .setContentTitle(getString(R.string.service_notification_title))
                .setOngoing(true)
                .setSilent(true)
                .setContentIntent(pi)
                .build();

        startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
    }

    // --- NativeWmBridge.EventCallback (called on JNI reader thread) ---

    @Override
    public void onConnectionChanged(boolean connected) {
        Log.i(TAG, "linux-wm.sock connected=" + connected);
        if (!connected) {
            mMainHandler.post(() -> {
                if (mReplayCleanupRunnable != null) {
                    mMainHandler.removeCallbacks(mReplayCleanupRunnable);
                    mReplayCleanupRunnable = null;
                }
            });
        }
    }

    @Override
    public void onProtocolEvent(String json) {
        if (TextUtils.isEmpty(json)) return;
        mMainHandler.post(() -> handleProtocolJson(json));
    }

    private void handleProtocolJson(String raw) {
        try {
            JSONObject msg = new JSONObject(raw);
            String type = msg.optString("type", "");
            switch (type) {
                case "hello":
                    handleHello(msg);
                    break;
                case "window_created":
                    handleWindowCreated(msg);
                    break;
                case "window_updated":
                    handleWindowUpdated(msg);
                    break;
                case "window_destroyed":
                    handleWindowDestroyed(msg);
                    break;
                case "window_activate_request":
                    handleWindowActivateRequest(msg);
                    break;
                case "first_frame_presented":
                    handleFirstFramePresented(msg);
                    break;
                case "popup_created":
                    handlePopupCreated(msg);
                    break;
                case "popup_repositioned":
                    handlePopupRepositioned(msg);
                    break;
                case "popup_destroyed":
                    handlePopupDestroyed(msg);
                    break;
                case "ime_state":
                    handleImeState(msg);
                    break;
                case "clipboard_changed":
                    handleClipboardChanged(msg);
                    break;
                default:
                    Log.d(TAG, "Unhandled message type: " + type);
                    break;
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to handle protocol message", e);
        }
    }

    private void handleHello(JSONObject msg) {
        int protoVer = msg.optInt("protocol_version", 1);
        Log.i(TAG, "Compositor hello v" + protoVer
                + " wl=" + msg.optString("wayland_display")
                + " x11=" + msg.optString("x11_display"));

        mPreHelloWinIds.clear();
        mReplayedWinIds.clear();
        for (WindowRegistry.WindowRecord rec : WindowRegistry.get().snapshotWindows()) {
            mPreHelloWinIds.add(rec.winId);
        }
        if (mReplayCleanupRunnable != null) {
            mMainHandler.removeCallbacks(mReplayCleanupRunnable);
        }
        if (!mPreHelloWinIds.isEmpty()) {
            mReplayCleanupRunnable = () -> {
                for (int oldId : mPreHelloWinIds) {
                    if (!mReplayedWinIds.contains(oldId)) {
                        WindowRegistry.WindowRecord stale = WindowRegistry.get().removeWindow(oldId);
                        if (stale != null) {
                            stale.destroyedByHost = true;
                        }
                        WindowRegistry.WindowHostActivity host =
                                WindowRegistry.get().getActivity(oldId);
                        if (host != null) {
                            host.onHostDestroyed();
                        }
                    }
                }
                mPreHelloWinIds.clear();
                mReplayedWinIds.clear();
            };
            mMainHandler.postDelayed(mReplayCleanupRunnable, 1200L);
        }
    }

    private void handleWindowCreated(JSONObject msg) {
        int winId = msg.optInt("win_id", 0);
        if (winId <= 0) return;

        mReplayedWinIds.add(winId);
        String appId = msg.optString("app_id", "");
        String title = msg.optString("title", "");
        int pid = msg.optInt("pid", 0);
        boolean isXwayland = msg.optBoolean("is_xwayland", false);
        int parentWinId = msg.optInt("parent_win_id", 0);
        boolean isModal = msg.optBoolean("is_modal", false);
        int minW = msg.optInt("min_w", 0);
        int minH = msg.optInt("min_h", 0);
        int maxW = msg.optInt("max_w", 0);
        int maxH = msg.optInt("max_h", 0);
        int initW = msg.optInt("init_w", 0);
        int initH = msg.optInt("init_h", 0);
        String iconB64 = msg.optString("icon_png_b64", "");

        Bitmap icon = SysBridgeClient.decodeBase64Png(iconB64);
        if (icon == null && !TextUtils.isEmpty(appId)) {
            icon = SysBridgeClient.getCachedIcon("app:" + appId + ":128");
        }

        WindowRegistry.WindowRecord rec = new WindowRegistry.WindowRecord(
                winId, appId, title, pid, isXwayland, parentWinId, isModal,
                minW, minH, maxW, maxH, initW, initH, icon);

        if (!TextUtils.isEmpty(appId)) {
            SysBridgeClient.LinuxAppInfo catalogMatch = SysBridgeClient.findAppByIdentifier(appId);
            if (catalogMatch != null && !TextUtils.isEmpty(catalogMatch.name)) {
                rec.displayName = catalogMatch.name;
            }
        }
        WindowRegistry.get().putWindow(rec);

        // If Activity already exists (e.g. compositor reconnect replay), restore instead of relaunch.
        WindowRegistry.WindowHostActivity existing = WindowRegistry.get().getActivity(winId);
        if (existing != null && !existing.asActivity().isFinishing()) {
            if (rec.icon == null && !TextUtils.isEmpty(appId)) {
                fetchIconAsync(rec);
            }
            existing.onWindowMetadataUpdated(rec);
            existing.onConnectionRestored();
            return;
        }

        if (parentWinId > 0) {
            if (rec.icon == null && !TextUtils.isEmpty(appId)) {
                fetchIconAsync(rec);
            }
            launchChildDialog(rec);
            return;
        }

        // Seamless handoff to an already-open loading screen Activity if one is waiting.
        WindowRegistry.PendingLaunch pending = WindowRegistry.get().claimPendingLaunchForWindow(rec);
        if (pending != null && pending.activity != null
                && !pending.activity.isFinishing() && !pending.activity.isDestroyed()) {
            if (!TextUtils.isEmpty(pending.appName)) {
                rec.displayName = pending.appName;
            }
            if (rec.icon == null && pending.icon != null) {
                rec.icon = pending.icon;
            }
            if (rec.icon == null && !TextUtils.isEmpty(appId)) {
                fetchIconAsync(rec);
            }
            pending.activity.attachLaunchedWindow(rec);
            return;
        }

        if (rec.icon == null && !TextUtils.isEmpty(appId)) {
            fetchIconAsync(rec);
        }
        launchTopLevelWindow(rec);
    }

    private void launchTopLevelWindow(WindowRegistry.WindowRecord rec) {
        Intent intent = new Intent(this, LinuxWindowActivity.class);
        intent.setData(Uri.parse("linux-host://window/" + rec.winId));
        intent.putExtra(EXTRA_WIN_ID, rec.winId);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_NEW_DOCUMENT
                | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        try {
            startActivity(intent);
        } catch (Exception e) {
            Log.e(TAG, "Failed to launch LinuxWindowActivity for win_id=" + rec.winId, e);
        }
    }

    public static void launchDialogFromParent(Activity parent, WindowRegistry.WindowRecord dialog) {
        if (parent == null || parent.isFinishing() || parent.isDestroyed()) return;
        Intent intent = new Intent(parent, LinuxDialogActivity.class);
        intent.setData(Uri.parse("linux-host://dialog/" + dialog.winId));
        intent.putExtra(EXTRA_WIN_ID, dialog.winId);
        intent.putExtra(EXTRA_PARENT_WIN_ID, dialog.parentWinId);
        try {
            parent.startActivity(intent);
        } catch (Exception e) {
            Log.e(TAG, "Failed to launch LinuxDialogActivity inside parent task", e);
        }
    }

    private void launchStandaloneDialog(WindowRegistry.WindowRecord rec) {
        Intent intent = new Intent(this, LinuxDialogActivity.class);
        intent.setData(Uri.parse("linux-host://dialog/" + rec.winId));
        intent.putExtra(EXTRA_WIN_ID, rec.winId);
        intent.putExtra(EXTRA_PARENT_WIN_ID, rec.parentWinId);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_NEW_DOCUMENT
                | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        try {
            startActivity(intent);
        } catch (Exception e) {
            Log.e(TAG, "Failed to launch standalone LinuxDialogActivity for win_id=" + rec.winId, e);
        }
    }

    private void launchChildDialog(WindowRegistry.WindowRecord rec) {
        WindowRegistry.WindowHostActivity parentHost =
                WindowRegistry.get().getActivity(rec.parentWinId);
        if (parentHost != null && !parentHost.asActivity().isFinishing()) {
            launchDialogFromParent(parentHost.asActivity(), rec);
            return;
        }
        // Parent Activity might still be starting; queue and fall back if parent never registers.
        WindowRegistry.get().queuePendingDialog(rec.parentWinId, rec);
        mMainHandler.postDelayed(() -> {
            WindowRegistry.WindowRecord stillThere = WindowRegistry.get().getWindow(rec.winId);
            if (stillThere == null || stillThere.destroyedByHost) return;
            if (WindowRegistry.get().getActivity(rec.winId) != null) return;
            WindowRegistry.WindowHostActivity host =
                    WindowRegistry.get().getActivity(rec.parentWinId);
            if (host != null && !host.asActivity().isFinishing()) {
                launchDialogFromParent(host.asActivity(), stillThere);
            } else {
                // Parent task already gone (e.g. close-confirmation dialog after swiping parent
                // from Recents); open as floating centered dialog task instead of stretched fullscreen.
                launchStandaloneDialog(stillThere);
            }
        }, 600L);
    }

    private void handleWindowUpdated(JSONObject msg) {
        int winId = msg.optInt("win_id", 0);
        WindowRegistry.WindowRecord rec = WindowRegistry.get().getWindow(winId);
        if (rec == null) return;

        String oldAppId = rec.appId;
        if (msg.has("app_id")) rec.appId = msg.optString("app_id", rec.appId);
        if (msg.has("title")) rec.title = msg.optString("title", rec.title);
        if (msg.has("min_w")) rec.minW = msg.optInt("min_w", rec.minW);
        if (msg.has("min_h")) rec.minH = msg.optInt("min_h", rec.minH);
        if (msg.has("max_w")) rec.maxW = msg.optInt("max_w", rec.maxW);
        if (msg.has("max_h")) rec.maxH = msg.optInt("max_h", rec.maxH);

        if (TextUtils.isEmpty(rec.displayName) && !TextUtils.isEmpty(rec.appId)) {
            SysBridgeClient.LinuxAppInfo match = SysBridgeClient.findAppByIdentifier(rec.appId);
            if (match != null && !TextUtils.isEmpty(match.name)) {
                rec.displayName = match.name;
            }
        }

        boolean iconChanged = msg.optBoolean("icon_changed", false);
        if (iconChanged) {
            String iconB64 = msg.optString("icon_png_b64", "");
            Bitmap bmp = SysBridgeClient.decodeBase64Png(iconB64);
            if (bmp != null) {
                rec.icon = bmp;
            }
        } else if (rec.icon == null && !TextUtils.isEmpty(rec.appId)
                && !rec.appId.equals(oldAppId)) {
            fetchIconAsync(rec);
        }

        WindowRegistry.WindowHostActivity host = WindowRegistry.get().getActivity(winId);
        if (host != null) {
            host.onWindowMetadataUpdated(rec);
        }
    }

    private void handleWindowDestroyed(JSONObject msg) {
        int winId = msg.optInt("win_id", 0);
        WindowRegistry.WindowRecord rec = WindowRegistry.get().removeWindow(winId);
        if (rec != null) {
            rec.destroyedByHost = true;
        }
        WindowRegistry.WindowHostActivity host = WindowRegistry.get().getActivity(winId);
        if (host != null) {
            host.onHostDestroyed();
        }
        // If a close-confirmation dialog was cancelled by the user after the parent Task
        // was swiped from Recents, restore the parent window if it stays alive.
        if (rec != null && rec.parentWinId > 0 && !rec.swipedFromRecents) {
            final int parentId = rec.parentWinId;
            mMainHandler.postDelayed(() -> {
                WindowRegistry.WindowRecord parent = WindowRegistry.get().getWindow(parentId);
                if (parent == null || parent.destroyedByHost || !parent.closeRequestedByRecents) {
                    return;
                }
                if (WindowRegistry.get().getActivity(parentId) != null) {
                    return;
                }
                for (WindowRegistry.WindowRecord other : WindowRegistry.get().snapshotWindows()) {
                    if (other.parentWinId == parentId && !other.destroyedByHost) {
                        return;
                    }
                }
                parent.closeRequestedByRecents = false;
                launchTopLevelWindow(parent);
            }, 400L);
        }
    }

    private void handleWindowActivateRequest(JSONObject msg) {
        int winId = msg.optInt("win_id", 0);
        WindowRegistry.WindowRecord rec = WindowRegistry.get().getWindow(winId);
        if (rec == null) return;

        // If a single-instance app activated its existing window instead of creating a new one,
        // dismiss any waiting loading Activity for that app cleanly.
        List<LinuxWindowActivity> waiting =
                WindowRegistry.get().drainMatchingPendingLaunchesForActivate(rec);
        for (LinuxWindowActivity pendingAct : waiting) {
            pendingAct.dismissPendingLaunch();
        }

        int taskId = rec.taskId;
        WindowRegistry.WindowHostActivity host = WindowRegistry.get().getActivity(winId);
        if (host != null) {
            taskId = host.asActivity().getTaskId();
            rec.taskId = taskId;
        }
        if (taskId != -1) {
            ActivityManager am = getSystemService(ActivityManager.class);
            if (am != null) {
                try {
                    am.moveTaskToFront(taskId, 0);
                } catch (Exception e) {
                    Log.w(TAG, "moveTaskToFront failed for task=" + taskId, e);
                }
            }
        }
    }

    private void handleFirstFramePresented(JSONObject msg) {
        int winId = msg.optInt("win_id", 0);
        if (winId <= 0) return;
        WindowRegistry.WindowHostActivity host = WindowRegistry.get().getActivity(winId);
        if (host != null) {
            host.onFirstFramePresented();
        }
    }

    private void handlePopupCreated(JSONObject msg) {
        int popupId = msg.optInt("popup_id", 0);
        int parentWinId = msg.optInt("parent_win_id", 0);
        if (popupId <= 0 || parentWinId <= 0) return;

        WindowRegistry.get().mapPopup(popupId, parentWinId);
        WindowRegistry.WindowHostActivity host = WindowRegistry.get().getActivity(parentWinId);
        if (host != null) {
            host.onPopupCreated(
                    popupId,
                    msg.optInt("x", 0),
                    msg.optInt("y", 0),
                    msg.optInt("width", 1),
                    msg.optInt("height", 1));
        }
    }

    private void handlePopupRepositioned(JSONObject msg) {
        int popupId = msg.optInt("popup_id", 0);
        int parentWinId = msg.optInt("parent_win_id", 0);
        if (parentWinId <= 0) {
            Integer mapped = WindowRegistry.get().getPopupParent(popupId);
            if (mapped != null) parentWinId = mapped;
        }
        WindowRegistry.WindowHostActivity host = WindowRegistry.get().getActivity(parentWinId);
        if (host != null) {
            host.onPopupRepositioned(
                    popupId,
                    msg.optInt("x", 0),
                    msg.optInt("y", 0),
                    msg.optInt("width", 1),
                    msg.optInt("height", 1));
        }
    }

    private void handlePopupDestroyed(JSONObject msg) {
        int popupId = msg.optInt("popup_id", 0);
        int parentWinId = msg.optInt("parent_win_id", 0);
        Integer mapped = WindowRegistry.get().unmapPopup(popupId);
        if (parentWinId <= 0 && mapped != null) {
            parentWinId = mapped;
        }
        WindowRegistry.WindowHostActivity host = WindowRegistry.get().getActivity(parentWinId);
        if (host != null) {
            host.onPopupDestroyed(popupId);
        }
    }

    private void handleImeState(JSONObject msg) {
        int winId = msg.optInt("win_id", 0);
        boolean enabled = msg.optBoolean("enabled", false);
        boolean showKeyboard = msg.optBoolean("show_keyboard", enabled);
        int hint = msg.optInt("content_hint", 0);
        int purpose = msg.optInt("content_purpose", NativeWmBridge.IME_PURPOSE_NORMAL);
        String surroundingText = msg.optString("surrounding_text", "");
        int surroundingCursor = msg.optInt("surrounding_cursor", 0);

        WindowRegistry.WindowHostActivity host = WindowRegistry.get().getActivity(winId);
        WindowRegistry.WindowRecord rec = WindowRegistry.get().getWindow(winId);
        if (rec != null) {
            rec.imeEnabled = enabled;
            rec.imeHint = hint;
            rec.imePurpose = purpose;
            rec.imeSurroundingText = surroundingText;
            rec.imeSurroundingCursor = surroundingCursor;
            if (!enabled) {
                rec.imeShowPending = false;
            } else if (showKeyboard && host == null) {
                rec.imeShowPending = true;
            }
        }
        if (host != null) {
            if (rec != null) {
                rec.imeShowPending = false;
            }
            host.onImeState(enabled, showKeyboard, hint, purpose,
                    surroundingText, surroundingCursor);
        }
    }

    private void handleClipboardChanged(JSONObject msg) {
        if (mClipboardBridge != null) {
            mClipboardBridge.onHostClipboardChanged(msg.optString("text", ""));
        }
    }

    private void fetchIconAsync(WindowRegistry.WindowRecord rec) {
        final int winId = rec.winId;
        final String appId = rec.appId;
        mBgExecutor.execute(() -> {
            Bitmap bmp = SysBridgeClient.fetchAppIcon(appId, null, 192);
            if (bmp == null) return;
            mMainHandler.post(() -> {
                WindowRegistry.WindowRecord cur = WindowRegistry.get().getWindow(winId);
                if (cur != null && cur.icon == null) {
                    cur.icon = bmp;
                    WindowRegistry.WindowHostActivity host =
                            WindowRegistry.get().getActivity(winId);
                    if (host != null) {
                        host.onWindowMetadataUpdated(cur);
                    }
                }
            });
        });
    }

    private void reconcileRemovedTasks() {
        ActivityManager am = getSystemService(ActivityManager.class);
        if (am == null) return;
        Set<Integer> liveTaskIds = new HashSet<>();
        List<ActivityManager.AppTask> appTasks = am.getAppTasks();
        if (appTasks != null) {
            for (ActivityManager.AppTask task : appTasks) {
                try {
                    ActivityManager.RecentTaskInfo info = task.getTaskInfo();
                    if (info != null) {
                        liveTaskIds.add(info.taskId);
                    }
                } catch (Exception ignored) {
                }
            }
        }
        List<WindowRegistry.WindowRecord> snapshot = WindowRegistry.get().snapshotWindows();
        // Pass 1: gracefully close top-level windows whose Task was removed from Recents.
        // Clear taskId immediately so a confirmation dialog closing later never re-triggers
        // close_window on the parent in an infinite loop.
        for (WindowRegistry.WindowRecord rec : snapshot) {
            if (rec.parentWinId == 0 && rec.taskId != -1 && !rec.destroyedByHost
                    && !liveTaskIds.contains(rec.taskId)) {
                int removedTaskId = rec.taskId;
                rec.taskId = -1;
                if (!rec.closeRequestedByRecents) {
                    rec.closeRequestedByRecents = true;
                    Log.i(TAG, "Task " + removedTaskId + " removed from Recents; closing win_id=" + rec.winId);
                    NativeWmBridge.sendCloseWindow(rec.winId, false);
                }
            }
        }
        // Pass 2: if the user also swiped a standalone child/confirmation dialog Task out of
        // Recents after its parent was already swiped away, force-close the stuck parent app.
        for (WindowRegistry.WindowRecord rec : snapshot) {
            if (rec.parentWinId > 0 && rec.taskId != -1 && !rec.destroyedByHost
                    && !liveTaskIds.contains(rec.taskId)) {
                int removedTaskId = rec.taskId;
                rec.taskId = -1;
                rec.swipedFromRecents = true;
                Log.i(TAG, "Dialog task " + removedTaskId + " removed from Recents; closing win_id=" + rec.winId);
                NativeWmBridge.sendCloseWindow(rec.winId, false);
                WindowRegistry.WindowRecord parent = WindowRegistry.get().getWindow(rec.parentWinId);
                if (parent != null && !parent.destroyedByHost && parent.closeRequestedByRecents
                        && WindowRegistry.get().getActivity(parent.winId) == null) {
                    Log.i(TAG, "Parent win_id=" + parent.winId
                            + " already removed from Recents; force-closing stuck app");
                    NativeWmBridge.sendCloseWindow(parent.winId, true);
                }
            }
        }
    }
}
