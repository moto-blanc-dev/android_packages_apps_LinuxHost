/*
 * Copyright (C) 2026 Mainline Linux Android Bridge Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.linuxhost;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import androidx.annotation.Nullable;

/**
 * Translates Android touch, mouse, hover, scroll, and touch-to-pointer gestures
 * into linux-wm.sock `touch_event` and `pointer_event` messages in logical coordinates.
 */
public final class LinuxInputHandler {
    public interface TapListener {
        void onCleanTouchTap();
    }

    private static final long LONG_PRESS_TIMEOUT_MS = 450L;
    private static final double WHEEL_PIXELS_PER_DETENT = 15.0;

    private final View mHostView;
    private final int mWinId;
    private final int mPopupId;
    private final float mTouchSlopPx;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    @Nullable private TapListener mTapListener;

    private float mScale = DisplayScaleResolver.DEFAULT_SCALE;
    private boolean mPointerModeForTouch = false;

    // Physical mouse state
    private int mLastMouseButtons = 0;
    private boolean mPointerEntered = false;

    // Direct-touch single-finger tap-slop state (prevents micro-jitter on taps
    // from turning into accidental tab/CSD titlebar drags in desktop apps like Firefox)
    private boolean mDirectSingleTouch = false;
    private boolean mDirectSlopExceeded = false;
    private int mDirectPrimaryId = MotionEvent.INVALID_POINTER_ID;
    private float mDirectDownX;
    private float mDirectDownY;

    // Touch-to-pointer gesture state
    private boolean mTouchDown = false;
    private boolean mDragging = false;
    private boolean mLongPressed = false;
    private boolean mTwoFingerScroll = false;
    private float mDownX;
    private float mDownY;
    private float mLastLogicalX;
    private float mLastLogicalY;
    private float mLastMidX;
    private float mLastMidY;
    private float mScrollAccumY;
    private float mScrollAccumX;

    private final Runnable mLongPressRunnable;

    public LinuxInputHandler(Context context, View hostView, int winId, int popupId) {
        mHostView = hostView;
        mWinId = winId;
        mPopupId = popupId;
        mTouchSlopPx = ViewConfiguration.get(context).getScaledTouchSlop();
        mLongPressRunnable = () -> {
            if (!mTouchDown || mDragging || mTwoFingerScroll) return;
            mLongPressed = true;
            mHostView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            long now = android.os.SystemClock.uptimeMillis();
            ensurePointerEntered(mLastLogicalX, mLastLogicalY, now);
            NativeWmBridge.sendPointerMotion(mWinId, mPopupId, "motion",
                    mLastLogicalX, mLastLogicalY, now);
            NativeWmBridge.sendPointerButton(mWinId, mPopupId, NativeWmBridge.BTN_RIGHT,
                    true, mLastLogicalX, mLastLogicalY, now);
            NativeWmBridge.sendPointerFrame(mWinId, mPopupId, now);
            NativeWmBridge.sendPointerButton(mWinId, mPopupId, NativeWmBridge.BTN_RIGHT,
                    false, mLastLogicalX, mLastLogicalY, now);
            NativeWmBridge.sendPointerFrame(mWinId, mPopupId, now);
        };
    }

    public void setScale(float scale) {
        mScale = Math.max(0.5f, scale);
    }

    public void setPointerModeForTouch(boolean enabled) {
        if (mPointerModeForTouch != enabled) {
            cancelPendingGestures();
            mPointerModeForTouch = enabled;
        }
    }

    public void setTapListener(@Nullable TapListener listener) {
        mTapListener = listener;
    }

    public void cancelPendingGestures() {
        mHandler.removeCallbacks(mLongPressRunnable);
        if (mDragging) {
            long now = android.os.SystemClock.uptimeMillis();
            NativeWmBridge.sendPointerButton(mWinId, mPopupId, NativeWmBridge.BTN_LEFT,
                    false, mLastLogicalX, mLastLogicalY, now);
            NativeWmBridge.sendPointerFrame(mWinId, mPopupId, now);
        }
        mTouchDown = false;
        mDragging = false;
        mLongPressed = false;
        mTwoFingerScroll = false;
        mDirectSingleTouch = false;
        mDirectSlopExceeded = false;
        mDirectPrimaryId = MotionEvent.INVALID_POINTER_ID;
    }

    private double toLogical(float px) {
        return px / (double) mScale;
    }

    private boolean isMouseEvent(MotionEvent ev) {
        if (ev.getPointerCount() > 0 && ev.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE) {
            return true;
        }
        int src = ev.getSource();
        return (src & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE
                || (src & InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE;
    }

    private void ensurePointerEntered(double lx, double ly, long timeMs) {
        if (!mPointerEntered) {
            mPointerEntered = true;
            NativeWmBridge.sendPointerMotion(mWinId, mPopupId, "enter", lx, ly, timeMs);
            NativeWmBridge.sendPointerFrame(mWinId, mPopupId, timeMs);
        }
    }

    public boolean onHoverEvent(MotionEvent ev) {
        double lx = toLogical(ev.getX());
        double ly = toLogical(ev.getY());
        long timeMs = ev.getEventTime();
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_HOVER_ENTER:
                mPointerEntered = true;
                NativeWmBridge.sendPointerMotion(mWinId, mPopupId, "enter", lx, ly, timeMs);
                NativeWmBridge.sendPointerFrame(mWinId, mPopupId, timeMs);
                return true;
            case MotionEvent.ACTION_HOVER_MOVE:
                ensurePointerEntered(lx, ly, timeMs);
                NativeWmBridge.sendPointerMotion(mWinId, mPopupId, "motion", lx, ly, timeMs);
                NativeWmBridge.sendPointerFrame(mWinId, mPopupId, timeMs);
                return true;
            case MotionEvent.ACTION_HOVER_EXIT:
                if (mPointerEntered) {
                    mPointerEntered = false;
                    NativeWmBridge.sendPointerMotion(mWinId, mPopupId, "leave", lx, ly, timeMs);
                    NativeWmBridge.sendPointerFrame(mWinId, mPopupId, timeMs);
                }
                return true;
            default:
                return false;
        }
    }

    public boolean onGenericMotionEvent(MotionEvent ev) {
        long timeMs = ev.getEventTime();
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_SCROLL: {
                double lx = toLogical(ev.getX());
                double ly = toLogical(ev.getY());
                ensurePointerEntered(lx, ly, timeMs);
                float vScroll = ev.getAxisValue(MotionEvent.AXIS_VSCROLL);
                float hScroll = ev.getAxisValue(MotionEvent.AXIS_HSCROLL);
                boolean sent = false;
                if (Math.abs(vScroll) > 1e-4f) {
                    // Android positive VSCROLL is up; Wayland positive vertical axis is down.
                    double val = -vScroll * WHEEL_PIXELS_PER_DETENT;
                    int discrete = Math.round(-vScroll);
                    NativeWmBridge.sendPointerAxis(mWinId, mPopupId, "vertical",
                            val, discrete, lx, ly, timeMs);
                    sent = true;
                }
                if (Math.abs(hScroll) > 1e-4f) {
                    double val = hScroll * WHEEL_PIXELS_PER_DETENT;
                    int discrete = Math.round(hScroll);
                    NativeWmBridge.sendPointerAxis(mWinId, mPopupId, "horizontal",
                            val, discrete, lx, ly, timeMs);
                    sent = true;
                }
                if (sent) {
                    NativeWmBridge.sendPointerFrame(mWinId, mPopupId, timeMs);
                    return true;
                }
                return false;
            }
            case MotionEvent.ACTION_BUTTON_PRESS:
            case MotionEvent.ACTION_BUTTON_RELEASE:
                return handleMouseMotionOrButtons(ev);
            case MotionEvent.ACTION_HOVER_ENTER:
            case MotionEvent.ACTION_HOVER_MOVE:
            case MotionEvent.ACTION_HOVER_EXIT:
                return onHoverEvent(ev);
            default:
                return false;
        }
    }

    public boolean onTouchEvent(MotionEvent ev) {
        if (isMouseEvent(ev)) {
            return handleMouseMotionOrButtons(ev);
        }
        if (mPointerModeForTouch) {
            return handleTouchAsPointer(ev);
        }
        return handleDirectTouch(ev);
    }

    private boolean handleMouseMotionOrButtons(MotionEvent ev) {
        double lx = toLogical(ev.getX());
        double ly = toLogical(ev.getY());
        long timeMs = ev.getEventTime();
        int action = ev.getActionMasked();

        ensurePointerEntered(lx, ly, timeMs);
        NativeWmBridge.sendPointerMotion(mWinId, mPopupId, "motion", lx, ly, timeMs);

        int newButtons = ev.getButtonState();
        // Some mouse touch paths set buttonState=0 on ACTION_DOWN; default to primary.
        if (action == MotionEvent.ACTION_DOWN && newButtons == 0) {
            newButtons = MotionEvent.BUTTON_PRIMARY;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            newButtons = 0;
        }

        int changed = newButtons ^ mLastMouseButtons;
        if (changed != 0) {
            emitButtonDiff(changed, newButtons, MotionEvent.BUTTON_PRIMARY,
                    NativeWmBridge.BTN_LEFT, lx, ly, timeMs);
            emitButtonDiff(changed, newButtons, MotionEvent.BUTTON_SECONDARY,
                    NativeWmBridge.BTN_RIGHT, lx, ly, timeMs);
            emitButtonDiff(changed, newButtons, MotionEvent.BUTTON_TERTIARY,
                    NativeWmBridge.BTN_MIDDLE, lx, ly, timeMs);
            emitButtonDiff(changed, newButtons, MotionEvent.BUTTON_BACK,
                    NativeWmBridge.BTN_SIDE, lx, ly, timeMs);
            emitButtonDiff(changed, newButtons, MotionEvent.BUTTON_FORWARD,
                    NativeWmBridge.BTN_EXTRA, lx, ly, timeMs);
            mLastMouseButtons = newButtons;
        }

        NativeWmBridge.sendPointerFrame(mWinId, mPopupId, timeMs);
        return true;
    }

    private void emitButtonDiff(int changed, int newMask, int androidBit, int linuxBtn,
            double lx, double ly, long timeMs) {
        if ((changed & androidBit) != 0) {
            boolean pressed = (newMask & androidBit) != 0;
            NativeWmBridge.sendPointerButton(mWinId, mPopupId, linuxBtn, pressed, lx, ly, timeMs);
        }
    }

    private boolean handleDirectTouch(MotionEvent ev) {
        int action = ev.getActionMasked();
        long timeMs = ev.getEventTime();

        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                int id = ev.getPointerId(0);
                float px = ev.getX(0);
                float py = ev.getY(0);
                mDirectSingleTouch = true;
                mDirectSlopExceeded = false;
                mDirectPrimaryId = id;
                mDirectDownX = px;
                mDirectDownY = py;
                double lx = toLogical(px);
                double ly = toLogical(py);
                NativeWmBridge.sendTouchEvent(mWinId, mPopupId, "down", id, lx, ly, timeMs);
                NativeWmBridge.sendTouchEvent(mWinId, mPopupId, "frame", 0, 0, 0, timeMs);
                return true;
            }
            case MotionEvent.ACTION_POINTER_DOWN: {
                mDirectSingleTouch = false;
                mDirectSlopExceeded = true;
                int idx = ev.getActionIndex();
                int id = ev.getPointerId(idx);
                double lx = toLogical(ev.getX(idx));
                double ly = toLogical(ev.getY(idx));
                NativeWmBridge.sendTouchEvent(mWinId, mPopupId, "down", id, lx, ly, timeMs);
                NativeWmBridge.sendTouchEvent(mWinId, mPopupId, "frame", 0, 0, 0, timeMs);
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                int count = ev.getPointerCount();
                if (mDirectSingleTouch && !mDirectSlopExceeded && count == 1
                        && ev.getPointerId(0) == mDirectPrimaryId) {
                    float dx = ev.getX(0) - mDirectDownX;
                    float dy = ev.getY(0) - mDirectDownY;
                    if (Math.hypot(dx, dy) < mTouchSlopPx) {
                        return true;
                    }
                    mDirectSlopExceeded = true;
                }
                for (int i = 0; i < count; i++) {
                    int id = ev.getPointerId(i);
                    double lx = toLogical(ev.getX(i));
                    double ly = toLogical(ev.getY(i));
                    NativeWmBridge.sendTouchEvent(mWinId, mPopupId, "motion", id, lx, ly, timeMs);
                }
                NativeWmBridge.sendTouchEvent(mWinId, mPopupId, "frame", 0, 0, 0, timeMs);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                int idx = ev.getActionIndex();
                int id = ev.getPointerId(idx);
                double lx = toLogical(ev.getX(idx));
                double ly = toLogical(ev.getY(idx));
                boolean cleanTap = false;
                if (action == MotionEvent.ACTION_UP) {
                    cleanTap = mDirectSingleTouch && !mDirectSlopExceeded && id == mDirectPrimaryId;
                    mDirectSingleTouch = false;
                    mDirectSlopExceeded = false;
                    mDirectPrimaryId = MotionEvent.INVALID_POINTER_ID;
                }
                NativeWmBridge.sendTouchEvent(mWinId, mPopupId, "up", id, lx, ly, timeMs);
                NativeWmBridge.sendTouchEvent(mWinId, mPopupId, "frame", 0, 0, 0, timeMs);
                if (cleanTap && mTapListener != null) {
                    mTapListener.onCleanTouchTap();
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                mDirectSingleTouch = false;
                mDirectSlopExceeded = false;
                mDirectPrimaryId = MotionEvent.INVALID_POINTER_ID;
                NativeWmBridge.sendTouchEvent(mWinId, mPopupId, "cancel", 0, 0, 0, timeMs);
                NativeWmBridge.sendTouchEvent(mWinId, mPopupId, "frame", 0, 0, 0, timeMs);
                return true;
            default:
                return false;
        }
    }

    private boolean handleTouchAsPointer(MotionEvent ev) {
        int action = ev.getActionMasked();
        long timeMs = ev.getEventTime();

        switch (action) {
            case MotionEvent.ACTION_DOWN: {
                mTouchDown = true;
                mDragging = false;
                mLongPressed = false;
                mTwoFingerScroll = false;
                mDownX = ev.getX(0);
                mDownY = ev.getY(0);
                mLastLogicalX = (float) toLogical(mDownX);
                mLastLogicalY = (float) toLogical(mDownY);
                mScrollAccumX = 0f;
                mScrollAccumY = 0f;
                ensurePointerEntered(mLastLogicalX, mLastLogicalY, timeMs);
                NativeWmBridge.sendPointerMotion(mWinId, mPopupId, "motion",
                        mLastLogicalX, mLastLogicalY, timeMs);
                NativeWmBridge.sendPointerFrame(mWinId, mPopupId, timeMs);
                mHandler.removeCallbacks(mLongPressRunnable);
                mHandler.postDelayed(mLongPressRunnable, LONG_PRESS_TIMEOUT_MS);
                return true;
            }
            case MotionEvent.ACTION_POINTER_DOWN: {
                mHandler.removeCallbacks(mLongPressRunnable);
                if (ev.getPointerCount() >= 2 && !mDragging) {
                    mTwoFingerScroll = true;
                    mLastMidX = (ev.getX(0) + ev.getX(1)) * 0.5f;
                    mLastMidY = (ev.getY(0) + ev.getY(1)) * 0.5f;
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (mTwoFingerScroll && ev.getPointerCount() >= 2) {
                    float midX = (ev.getX(0) + ev.getX(1)) * 0.5f;
                    float midY = (ev.getY(0) + ev.getY(1)) * 0.5f;
                    double dx = toLogical(midX - mLastMidX);
                    double dy = toLogical(midY - mLastMidY);
                    mLastMidX = midX;
                    mLastMidY = midY;
                    double midLx = toLogical(midX);
                    double midLy = toLogical(midY);
                    boolean sent = false;
                    if (Math.abs(dy) > 0.5) {
                        mScrollAccumY += (float) (-dy);
                        int discrete = (int) (mScrollAccumY / WHEEL_PIXELS_PER_DETENT);
                        mScrollAccumY -= discrete * (float) WHEEL_PIXELS_PER_DETENT;
                        NativeWmBridge.sendPointerAxis(mWinId, mPopupId, "vertical",
                                -dy, discrete, midLx, midLy, timeMs);
                        sent = true;
                    }
                    if (Math.abs(dx) > 0.5) {
                        mScrollAccumX += (float) (-dx);
                        int discrete = (int) (mScrollAccumX / WHEEL_PIXELS_PER_DETENT);
                        mScrollAccumX -= discrete * (float) WHEEL_PIXELS_PER_DETENT;
                        NativeWmBridge.sendPointerAxis(mWinId, mPopupId, "horizontal",
                                -dx, discrete, midLx, midLy, timeMs);
                        sent = true;
                    }
                    if (sent) {
                        NativeWmBridge.sendPointerFrame(mWinId, mPopupId, timeMs);
                    }
                    return true;
                }
                if (mTouchDown && !mLongPressed && !mTwoFingerScroll) {
                    float x = ev.getX(0);
                    float y = ev.getY(0);
                    double lx = toLogical(x);
                    double ly = toLogical(y);
                    mLastLogicalX = (float) lx;
                    mLastLogicalY = (float) ly;
                    if (!mDragging && Math.hypot(x - mDownX, y - mDownY) > mTouchSlopPx) {
                        mHandler.removeCallbacks(mLongPressRunnable);
                        mDragging = true;
                        double startLx = toLogical(mDownX);
                        double startLy = toLogical(mDownY);
                        NativeWmBridge.sendPointerMotion(mWinId, mPopupId, "motion",
                                startLx, startLy, timeMs);
                        NativeWmBridge.sendPointerButton(mWinId, mPopupId, NativeWmBridge.BTN_LEFT,
                                true, startLx, startLy, timeMs);
                        NativeWmBridge.sendPointerFrame(mWinId, mPopupId, timeMs);
                    }
                    if (mDragging) {
                        NativeWmBridge.sendPointerMotion(mWinId, mPopupId, "motion",
                                lx, ly, timeMs);
                        NativeWmBridge.sendPointerFrame(mWinId, mPopupId, timeMs);
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                mHandler.removeCallbacks(mLongPressRunnable);
                double lx = toLogical(ev.getX(0));
                double ly = toLogical(ev.getY(0));
                mLastLogicalX = (float) lx;
                mLastLogicalY = (float) ly;
                if (mDragging) {
                    NativeWmBridge.sendPointerMotion(mWinId, mPopupId, "motion", lx, ly, timeMs);
                    NativeWmBridge.sendPointerButton(mWinId, mPopupId, NativeWmBridge.BTN_LEFT,
                            false, lx, ly, timeMs);
                    NativeWmBridge.sendPointerFrame(mWinId, mPopupId, timeMs);
                    if (mTapListener != null) {
                        mTapListener.onCleanTouchTap();
                    }
                } else if (mTouchDown && !mLongPressed && !mTwoFingerScroll) {
                    ensurePointerEntered(lx, ly, timeMs);
                    NativeWmBridge.sendPointerMotion(mWinId, mPopupId, "motion", lx, ly, timeMs);
                    NativeWmBridge.sendPointerButton(mWinId, mPopupId, NativeWmBridge.BTN_LEFT,
                            true, lx, ly, timeMs);
                    NativeWmBridge.sendPointerFrame(mWinId, mPopupId, timeMs);
                    NativeWmBridge.sendPointerButton(mWinId, mPopupId, NativeWmBridge.BTN_LEFT,
                            false, lx, ly, timeMs);
                    NativeWmBridge.sendPointerFrame(mWinId, mPopupId, timeMs);
                    if (mTapListener != null) {
                        mTapListener.onCleanTouchTap();
                    }
                }
                mTouchDown = false;
                mDragging = false;
                mLongPressed = false;
                mTwoFingerScroll = false;
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                cancelPendingGestures();
                return true;
            default:
                return true;
        }
    }
}
