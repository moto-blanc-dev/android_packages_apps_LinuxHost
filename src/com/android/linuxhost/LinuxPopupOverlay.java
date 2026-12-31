/*
 * Copyright (C) 2026 Mainline Linux Android Bridge Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.linuxhost;

import android.app.Activity;
import android.graphics.PixelFormat;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

/**
 * Phase 3 Freeform Out-of-Bounds Popup Overlay.
 * Attaches a TYPE_APPLICATION_SUB_PANEL with its own zero-copy SurfaceView +
 * ASurfaceControl swapchain so Wayland xdg_popup / X11 override_redirect menus
 * can cleanly extend outside a freeform Android window.
 */
public final class LinuxPopupOverlay {
    private static final String TAG = "LinuxPopupOverlay";

    private final Activity mActivity;
    private final View mAnchorView;
    private final int mParentWinId;
    private final int mPopupId;
    private final WindowManager mWindowManager;
    private final FrameLayout mContainer;
    private final LinuxSurfaceView mSurfaceView;
    private final WindowManager.LayoutParams mLayoutParams;

    private float mScale;
    private int mLogicalX;
    private int mLogicalY;
    private int mLogicalW;
    private int mLogicalH;
    private boolean mAttached = false;

    public LinuxPopupOverlay(Activity activity, View anchorView, int parentWinId, int popupId,
            int logicalX, int logicalY, int logicalW, int logicalH,
            float scale, boolean pointerMode) {
        mActivity = activity;
        mAnchorView = anchorView;
        mParentWinId = parentWinId;
        mPopupId = popupId;
        mScale = Math.max(0.5f, scale);
        mLogicalX = logicalX;
        mLogicalY = logicalY;
        mLogicalW = Math.max(1, logicalW);
        mLogicalH = Math.max(1, logicalH);

        mWindowManager = activity.getWindowManager();
        mContainer = new FrameLayout(activity) {
            @Override
            public boolean onTouchEvent(MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
                    NativeWmBridge.sendDismissPopup(mPopupId);
                    return true;
                }
                return super.onTouchEvent(event);
            }
        };

        mSurfaceView = new LinuxSurfaceView(activity, parentWinId, popupId, false, null);
        mSurfaceView.setZOrderOnTop(true);
        mSurfaceView.setScale(mScale);
        mSurfaceView.setPointerModeForTouch(pointerMode);
        mSurfaceView.setTapResummonImeEnabled(false);
        mContainer.addView(mSurfaceView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        mLayoutParams = new WindowManager.LayoutParams();
        mLayoutParams.type = WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL;
        mLayoutParams.format = PixelFormat.TRANSLUCENT;
        mLayoutParams.gravity = Gravity.TOP | Gravity.START;
        mLayoutParams.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                | WindowManager.LayoutParams.FLAG_SPLIT_TOUCH;
        mLayoutParams.setTitle("LinuxPopup-" + popupId);
        updateLayoutParamsFromLogical();
    }

    public int getPopupId() {
        return mPopupId;
    }

    public void show() {
        if (mAttached || mActivity.isFinishing() || mActivity.isDestroyed()) return;
        if (mAnchorView.getWindowToken() == null) return;
        mLayoutParams.token = mAnchorView.getWindowToken();
        updateLayoutParamsFromLogical();
        try {
            mWindowManager.addView(mContainer, mLayoutParams);
            mAttached = true;
        } catch (Exception e) {
            Log.w(TAG, "Failed to attach popup " + mPopupId, e);
        }
    }

    public void reposition(int logicalX, int logicalY, int logicalW, int logicalH, float scale) {
        mScale = Math.max(0.5f, scale);
        mLogicalX = logicalX;
        mLogicalY = logicalY;
        mLogicalW = Math.max(1, logicalW);
        mLogicalH = Math.max(1, logicalH);
        mSurfaceView.setScale(mScale);
        updateLayoutParamsFromLogical();
        if (mAttached) {
            try {
                mWindowManager.updateViewLayout(mContainer, mLayoutParams);
            } catch (Exception e) {
                Log.w(TAG, "Failed to reposition popup " + mPopupId, e);
            }
        }
    }

    public void syncAnchorPosition() {
        if (!mAttached || mActivity.isFinishing() || mActivity.isDestroyed()) return;
        int prevX = mLayoutParams.x;
        int prevY = mLayoutParams.y;
        updateLayoutParamsFromLogical();
        if (mLayoutParams.x != prevX || mLayoutParams.y != prevY) {
            try {
                mWindowManager.updateViewLayout(mContainer, mLayoutParams);
            } catch (Exception e) {
                Log.w(TAG, "Failed to sync anchor position for popup " + mPopupId, e);
            }
        }
    }

    public void setPointerModeForTouch(boolean enabled) {
        mSurfaceView.setPointerModeForTouch(enabled);
    }

    public void destroy(boolean sendUnregister) {
        mSurfaceView.detachSwapchain(sendUnregister);
        if (mAttached) {
            mAttached = false;
            try {
                mWindowManager.removeViewImmediate(mContainer);
            } catch (Exception e) {
                Log.w(TAG, "Failed to remove popup " + mPopupId, e);
            }
        }
    }

    private void updateLayoutParamsFromLogical() {
        int[] anchorLoc = new int[2];
        mAnchorView.getLocationOnScreen(anchorLoc);
        mLayoutParams.x = anchorLoc[0] + Math.round(mLogicalX * mScale);
        mLayoutParams.y = anchorLoc[1] + Math.round(mLogicalY * mScale);
        mLayoutParams.width = Math.max(1, Math.round(mLogicalW * mScale));
        mLayoutParams.height = Math.max(1, Math.round(mLogicalH * mScale));
    }
}
