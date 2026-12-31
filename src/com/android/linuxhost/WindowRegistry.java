/*
 * Copyright (C) 2026 Mainline Linux Android Bridge Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.linuxhost;

import android.app.Activity;
import android.graphics.Bitmap;
import android.os.SystemClock;
import android.text.TextUtils;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * In-process registry tracking live Linux windows, pending app launches (loading screens),
 * child dialogs, active Activities, and Phase 3 popups.
 */
public final class WindowRegistry {
    private static final long PENDING_MATCH_FALLBACK_WINDOW_MS = 12000L;

    public static final class WindowRecord {
        public final int winId;
        public volatile String appId;
        public volatile String title;
        public volatile String displayName;
        public final int pid;
        public final boolean isXwayland;
        public final int parentWinId;
        public final boolean isModal;
        public volatile int minW;
        public volatile int minH;
        public volatile int maxW;
        public volatile int maxH;
        public final int initW;
        public final int initH;
        public volatile Bitmap icon;
        public volatile int taskId = -1;
        public volatile boolean destroyedByHost = false;
        public volatile boolean closeRequestedByRecents = false;
        public volatile boolean swipedFromRecents = false;
        public volatile boolean imeEnabled = false;
        public volatile int imeHint = 0;
        public volatile int imePurpose = NativeWmBridge.IME_PURPOSE_NORMAL;
        public volatile String imeSurroundingText = "";
        public volatile int imeSurroundingCursor = 0;
        public volatile boolean imeShowPending = false;

        public WindowRecord(int winId, String appId, String title, int pid, boolean isXwayland,
                int parentWinId, boolean isModal, int minW, int minH, int maxW, int maxH,
                int initW, int initH, Bitmap icon) {
            this.winId = winId;
            this.appId = appId != null ? appId : "";
            this.title = title != null ? title : "";
            this.displayName = "";
            this.pid = pid;
            this.isXwayland = isXwayland;
            this.parentWinId = parentWinId;
            this.isModal = isModal;
            this.minW = minW;
            this.minH = minH;
            this.maxW = maxW;
            this.maxH = maxH;
            this.initW = initW;
            this.initH = initH;
            this.icon = icon;
        }
    }

    public static final class PendingLaunch {
        public final long launchToken;
        public final String appId;
        public final String appName;
        public final String iconName;
        public final String startupWmClass;
        public final String execBase;
        public final long createdAtMs;
        public volatile int pid = -1;
        public volatile Bitmap icon;
        public volatile LinuxWindowActivity activity;

        PendingLaunch(long launchToken, String appId, String appName, String iconName,
                String startupWmClass, String execBase, Bitmap icon) {
            this.launchToken = launchToken;
            this.appId = appId != null ? appId : "";
            this.appName = appName != null ? appName : "";
            this.iconName = iconName != null ? iconName : "";
            this.startupWmClass = startupWmClass != null ? startupWmClass : "";
            this.execBase = execBase != null ? execBase : "";
            this.createdAtMs = SystemClock.uptimeMillis();
            this.icon = icon;
        }
    }

    public interface WindowHostActivity {
        int getWinId();
        Activity asActivity();
        void onWindowMetadataUpdated(WindowRecord record);
        void onHostDestroyed();
        void onFirstFramePresented();
        void onImeState(boolean enabled, boolean showKeyboard, int hint, int purpose,
                String surroundingText, int surroundingCursor);
        void onPopupCreated(int popupId, int x, int y, int w, int h);
        void onPopupRepositioned(int popupId, int x, int y, int w, int h);
        void onPopupDestroyed(int popupId);
        void onConnectionRestored();
    }

    private static final WindowRegistry INSTANCE = new WindowRegistry();

    private final AtomicLong mNextLaunchToken = new AtomicLong(1L);
    private final Map<Integer, WindowRecord> mWindows = new ConcurrentHashMap<>();
    private final Map<Integer, WindowHostActivity> mActivities = new ConcurrentHashMap<>();
    private final Map<Integer, List<WindowRecord>> mPendingDialogs = new ConcurrentHashMap<>();
    private final Map<Integer, Integer> mPopupToParent = new ConcurrentHashMap<>();
    private final List<PendingLaunch> mPendingLaunches = new ArrayList<>();

    private WindowRegistry() {}

    public static WindowRegistry get() {
        return INSTANCE;
    }

    // --- Pending launch tracking (loading screen -> live window handoff) ---

    public PendingLaunch createPendingLaunch(String appId, String appName, String iconName,
            String startupWmClass, String exec, @Nullable Bitmap icon) {
        long token = mNextLaunchToken.getAndIncrement();
        String execBase = SysBridgeClient.extractExecBasename(exec);
        PendingLaunch pl = new PendingLaunch(
                token, appId, appName, iconName, startupWmClass, execBase, icon);
        synchronized (mPendingLaunches) {
            pruneStalePendingLaunchesLocked();
            mPendingLaunches.add(pl);
        }
        return pl;
    }

    @Nullable
    public PendingLaunch getPendingLaunch(long launchToken) {
        synchronized (mPendingLaunches) {
            for (PendingLaunch pl : mPendingLaunches) {
                if (pl.launchToken == launchToken) return pl;
            }
        }
        return null;
    }

    public void attachPendingLaunchActivity(long launchToken, LinuxWindowActivity activity) {
        synchronized (mPendingLaunches) {
            for (PendingLaunch pl : mPendingLaunches) {
                if (pl.launchToken == launchToken) {
                    pl.activity = activity;
                    return;
                }
            }
        }
    }

    public void setPendingLaunchPid(long launchToken, int pid) {
        if (pid <= 0) return;
        synchronized (mPendingLaunches) {
            for (PendingLaunch pl : mPendingLaunches) {
                if (pl.launchToken == launchToken) {
                    pl.pid = pid;
                    return;
                }
            }
        }
    }

    public void setPendingLaunchIcon(long launchToken, Bitmap icon) {
        if (icon == null) return;
        synchronized (mPendingLaunches) {
            for (PendingLaunch pl : mPendingLaunches) {
                if (pl.launchToken == launchToken) {
                    pl.icon = icon;
                    return;
                }
            }
        }
    }

    public void cancelPendingLaunch(long launchToken) {
        synchronized (mPendingLaunches) {
            Iterator<PendingLaunch> it = mPendingLaunches.iterator();
            while (it.hasNext()) {
                if (it.next().launchToken == launchToken) {
                    it.remove();
                    return;
                }
            }
        }
    }

    @Nullable
    public PendingLaunch claimPendingLaunchForWindow(WindowRecord rec) {
        if (rec == null) return null;
        synchronized (mPendingLaunches) {
            pruneStalePendingLaunchesLocked();
            if (mPendingLaunches.isEmpty()) return null;

            // Pass 1: exact PID match
            if (rec.pid > 0) {
                for (int i = mPendingLaunches.size() - 1; i >= 0; i--) {
                    PendingLaunch pl = mPendingLaunches.get(i);
                    if (isLiveHost(pl) && pl.pid > 0 && pl.pid == rec.pid) {
                        mPendingLaunches.remove(i);
                        return pl;
                    }
                }
            }

            // Pass 2: normalized app_id / startupWmClass / exec basename match
            if (!TextUtils.isEmpty(rec.appId)) {
                for (int i = mPendingLaunches.size() - 1; i >= 0; i--) {
                    PendingLaunch pl = mPendingLaunches.get(i);
                    if (isLiveHost(pl) && matchesPendingLaunch(pl, rec.appId)) {
                        mPendingLaunches.remove(i);
                        return pl;
                    }
                }
            }

            // Pass 3: sole recently-started loading screen (e.g. wrapper/Java apps whose WM_CLASS differs)
            long now = SystemClock.uptimeMillis();
            int liveCount = 0;
            int lastLiveIdx = -1;
            for (int i = 0; i < mPendingLaunches.size(); i++) {
                PendingLaunch pl = mPendingLaunches.get(i);
                if (isLiveHost(pl) && (now - pl.createdAtMs) <= PENDING_MATCH_FALLBACK_WINDOW_MS) {
                    liveCount++;
                    lastLiveIdx = i;
                }
            }
            if (liveCount == 1 && lastLiveIdx >= 0) {
                return mPendingLaunches.remove(lastLiveIdx);
            }
        }
        return null;
    }

    public List<LinuxWindowActivity> drainMatchingPendingLaunchesForActivate(WindowRecord rec) {
        List<LinuxWindowActivity> toDismiss = new ArrayList<>();
        if (rec == null) return toDismiss;
        synchronized (mPendingLaunches) {
            pruneStalePendingLaunchesLocked();
            Iterator<PendingLaunch> it = mPendingLaunches.iterator();
            while (it.hasNext()) {
                PendingLaunch pl = it.next();
                boolean matched = (rec.pid > 0 && pl.pid == rec.pid)
                        || (!TextUtils.isEmpty(rec.appId) && matchesPendingLaunch(pl, rec.appId));
                if (matched) {
                    if (isLiveHost(pl)) {
                        toDismiss.add(pl.activity);
                    }
                    it.remove();
                }
            }
        }
        return toDismiss;
    }

    private static boolean isLiveHost(PendingLaunch pl) {
        return pl.activity != null && !pl.activity.isFinishing() && !pl.activity.isDestroyed();
    }

    private static boolean matchesPendingLaunch(PendingLaunch pl, String winAppId) {
        String wNorm = SysBridgeClient.normalizeAppToken(winAppId);
        if (wNorm.isEmpty()) return false;
        String wTail = SysBridgeClient.tailAfterDot(wNorm);

        String[] candidates = new String[] {
                SysBridgeClient.normalizeAppToken(pl.appId),
                SysBridgeClient.normalizeAppToken(pl.startupWmClass),
                SysBridgeClient.normalizeAppToken(pl.execBase)
        };
        for (String c : candidates) {
            if (c.isEmpty()) continue;
            if (wNorm.equals(c) || wTail.equals(c)) return true;
            String cTail = SysBridgeClient.tailAfterDot(c);
            if (!cTail.isEmpty() && (wNorm.equals(cTail) || wTail.equals(cTail))) return true;
        }
        return false;
    }

    private void pruneStalePendingLaunchesLocked() {
        long now = SystemClock.uptimeMillis();
        Iterator<PendingLaunch> it = mPendingLaunches.iterator();
        while (it.hasNext()) {
            PendingLaunch pl = it.next();
            if ((pl.activity != null && (pl.activity.isFinishing() || pl.activity.isDestroyed()))
                    || (now - pl.createdAtMs) > 30000L) {
                it.remove();
            }
        }
    }

    // --- Live window registry ---

    public void putWindow(WindowRecord rec) {
        mWindows.put(rec.winId, rec);
    }

    public WindowRecord getWindow(int winId) {
        return mWindows.get(winId);
    }

    public WindowRecord removeWindow(int winId) {
        mPendingDialogs.remove(winId);
        return mWindows.remove(winId);
    }

    public List<WindowRecord> snapshotWindows() {
        return new ArrayList<>(mWindows.values());
    }

    public void registerActivity(int winId, WindowHostActivity host) {
        mActivities.put(winId, host);
        WindowRecord rec = mWindows.get(winId);
        if (rec != null) {
            rec.taskId = host.asActivity().getTaskId();
        }
    }

    public void unregisterActivity(int winId, WindowHostActivity host) {
        mActivities.remove(winId, host);
    }

    public WindowHostActivity getActivity(int winId) {
        return mActivities.get(winId);
    }

    public List<WindowHostActivity> snapshotActivities() {
        return new ArrayList<>(mActivities.values());
    }

    public void queuePendingDialog(int parentWinId, WindowRecord dialog) {
        mPendingDialogs.computeIfAbsent(parentWinId, k -> new ArrayList<>()).add(dialog);
    }

    public List<WindowRecord> drainPendingDialogs(int parentWinId) {
        List<WindowRecord> list = mPendingDialogs.remove(parentWinId);
        return list != null ? list : new ArrayList<>();
    }

    public void mapPopup(int popupId, int parentWinId) {
        mPopupToParent.put(popupId, parentWinId);
    }

    public Integer getPopupParent(int popupId) {
        return mPopupToParent.get(popupId);
    }

    public Integer unmapPopup(int popupId) {
        return mPopupToParent.remove(popupId);
    }
}
