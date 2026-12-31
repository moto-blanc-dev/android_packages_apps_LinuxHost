/*
 * Copyright (C) 2026 Mainline Linux Android Bridge Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.linuxhost;

import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Rect;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.widget.FrameLayout;

import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

/**
 * Hosts transient and modal Linux child windows (parent_win_id != 0) inside the
 * parent window's Android Task.
 */
public final class LinuxDialogActivity extends LinuxWindowActivity {

    @Override
    protected void setupWindowChrome() {
        WindowRegistry.WindowRecord rec = WindowRegistry.get().getWindow(mWinId);
        applyDialogWindowBounds(rec);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        setFinishOnTouchOutside(rec == null || !rec.isModal);
    }

    private void applyDialogWindowBounds(@Nullable WindowRegistry.WindowRecord rec) {
        WindowMetrics metrics = getWindowManager().getCurrentWindowMetrics();
        Rect bounds = metrics.getBounds();
        int maxW = Math.max(1, Math.round(bounds.width() * 0.92f));
        int maxH = Math.max(1, Math.round(bounds.height() * 0.88f));
        int minW = Math.min(maxW, Math.round(280 * mScale));
        int minH = Math.min(maxH, Math.round(180 * mScale));

        int desiredW = maxW;
        int desiredH = Math.max(minH, Math.min(maxH, Math.round(bounds.height() * 0.65f)));
        if (rec != null && rec.initW > 0 && rec.initH > 0) {
            desiredW = Math.max(minW, Math.min(maxW, Math.round(rec.initW * mScale)));
            desiredH = Math.max(minH, Math.min(maxH, Math.round(rec.initH * mScale)));
        }

        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.width = desiredW;
        lp.height = desiredH;
        lp.gravity = Gravity.CENTER;
        lp.dimAmount = 0.45f;
        getWindow().setAttributes(lp);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyDialogWindowBounds(mWinId > 0 ? WindowRegistry.get().getWindow(mWinId) : null);
    }

    @Override
    protected void updateSystemBarsAppearance(boolean night) {
        // Floating dialog does not own system bars.
    }

    @Override
    protected void setupRootContent() {
        mRootContainer = new FrameLayout(this);
        mRootContainer.setBackgroundColor(Color.TRANSPARENT);

        mSurfaceView = new LinuxSurfaceView(this, mWinId, 0, false, this);
        mSurfaceView.setZOrderMediaOverlay(true);
        mSurfaceView.setScale(mScale);
        mSurfaceView.setPointerModeForTouch(mPointerMode);
        mSurfaceView.setTapResummonImeEnabled(mTapResummonIme);
        mRootContainer.addView(mSurfaceView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ViewCompat.setOnApplyWindowInsetsListener(mRootContainer, (view, windowInsets) -> {
            boolean imeVisible = windowInsets.isVisible(WindowInsetsCompat.Type.ime());
            if (mSurfaceView != null) {
                mSurfaceView.setImeVisible(imeVisible);
            }
            return windowInsets;
        });

        setContentView(mRootContainer);
        mSurfaceView.requestFocus();
    }

    @Override
    protected void onBackRequested() {
        if (mWinId > 0) {
            NativeWmBridge.sendCloseWindow(mWinId);
        }
    }

    @Override
    public void onFirstFramePresented() {
        // Child dialogs have no loading overlay.
    }

    @Override
    public void onHostDestroyed() {
        mDestroyedByHost = true;
        runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed()) {
                if (isTaskRoot()) {
                    finishAndRemoveTask();
                } else {
                    finish();
                }
            }
        });
    }

    @Override
    protected void updateTaskDescription(@Nullable WindowRegistry.WindowRecord rec,
            @Nullable Configuration config) {
        // Keep the parent window's TaskDescription intact in Recents and Desktop Windowing header.
        if (rec != null && rec.title != null) {
            setTitle(rec.title);
        }
    }
}
