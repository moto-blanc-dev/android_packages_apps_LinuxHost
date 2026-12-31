/*
 * Copyright (C) 2026 Mainline Linux Android Bridge Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.linuxhost;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceControl;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;

import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

/**
 * Zero-copy SurfaceView hosting a Linux window or popup via ASurfaceControl
 * + AHardwareBuffer triple-buffered swapchain, with full touch/pointer/key/IME input.
 */
public final class LinuxSurfaceView extends SurfaceView implements SurfaceHolder.Callback {
    public interface SizeListener {
        void onSurfaceReadyOrResized(int physW, int physH);
        void onSurfaceDestroyed();
    }

    private static final long TAP_RESUMMON_DELAY_MS = 55L;
    private static final long[] SHOW_IME_RETRY_DELAYS_MS = { 45L, 100L, 180L, 300L };

    private final int mWinId;
    private final int mPopupId;
    private final boolean mOpaque;
    private final LinuxInputHandler mInputHandler;
    private final SizeListener mSizeListener;
    private final Handler mUiHandler = new Handler(Looper.getMainLooper());

    private LinuxInputConnection mInputConnection;
    private boolean mSurfaceReady = false;
    private int mSurfaceW = 0;
    private int mSurfaceH = 0;

    // IME state received from host zwp_text_input_v3 / zwp_text_input_v1
    private boolean mImeEnabled = false;
    private boolean mImeVisible = false;
    private boolean mTapResummonImeEnabled = true;
    private boolean mPendingShowIme = false;
    private boolean mPendingRestartInput = false;
    private int mShowImeRetryIndex = 0;
    private int mImeHint = 0;
    private int mImePurpose = NativeWmBridge.IME_PURPOSE_NORMAL;
    private String mSurroundingText = "";
    private int mSurroundingCursor = 0;

    private final Runnable mTapResummonRunnable = () -> {
        if (!mTapResummonImeEnabled || !mImeEnabled || isImeCurrentlyVisible()) {
            return;
        }
        requestShowIme();
    };

    private final Runnable mShowImeRetryRunnable = this::attemptShowIme;

    public LinuxSurfaceView(Context context, int winId, int popupId, boolean opaque,
            SizeListener sizeListener) {
        super(context);
        mWinId = winId;
        mPopupId = popupId;
        mOpaque = opaque;
        mSizeListener = sizeListener;
        mInputHandler = new LinuxInputHandler(context, this, winId, popupId);
        mInputHandler.setTapListener(this::onCleanTouchTap);

        setFocusable(true);
        setFocusableInTouchMode(true);
        if (!opaque) {
            getHolder().setFormat(PixelFormat.TRANSLUCENT);
        } else {
            getHolder().setFormat(PixelFormat.RGBA_8888);
        }
        getHolder().addCallback(this);
    }

    public void setScale(float scale) {
        mInputHandler.setScale(scale);
    }

    public void setPointerModeForTouch(boolean enabled) {
        mInputHandler.setPointerModeForTouch(enabled);
    }

    public void setTapResummonImeEnabled(boolean enabled) {
        mTapResummonImeEnabled = enabled;
        if (!enabled) {
            mUiHandler.removeCallbacks(mTapResummonRunnable);
        }
    }

    public void setImeVisible(boolean visible) {
        mImeVisible = visible;
        if (visible) {
            mPendingShowIme = false;
            mShowImeRetryIndex = 0;
            mUiHandler.removeCallbacks(mShowImeRetryRunnable);
            mUiHandler.removeCallbacks(mTapResummonRunnable);
        }
    }

    public void onHostWindowReady() {
        if (mPendingShowIme && mImeEnabled) {
            mShowImeRetryIndex = 0;
            mUiHandler.removeCallbacks(mShowImeRetryRunnable);
            mUiHandler.post(this::attemptShowIme);
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (mPendingShowIme && mImeEnabled && hasWindowFocus()) {
            mShowImeRetryIndex = 0;
            mUiHandler.post(this::attemptShowIme);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        mUiHandler.removeCallbacks(mShowImeRetryRunnable);
        mUiHandler.removeCallbacks(mTapResummonRunnable);
        super.onDetachedFromWindow();
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (hasWindowFocus) {
            if (mPendingShowIme && mImeEnabled) {
                mShowImeRetryIndex = 0;
                mUiHandler.removeCallbacks(mShowImeRetryRunnable);
                mUiHandler.post(this::attemptShowIme);
            }
        } else {
            mUiHandler.removeCallbacks(mShowImeRetryRunnable);
            mUiHandler.removeCallbacks(mTapResummonRunnable);
        }
    }

    public boolean isSurfaceReady() {
        return mSurfaceReady && mSurfaceW > 0 && mSurfaceH > 0;
    }

    public int getSurfaceWidth() {
        return mSurfaceW;
    }

    public int getSurfaceHeight() {
        return mSurfaceH;
    }

    public void reRegisterSwapchainIfReady() {
        if (!mSurfaceReady || mSurfaceW <= 0 || mSurfaceH <= 0) return;
        if (NativeWmBridge.resizeSurface(mWinId, mPopupId, mSurfaceW, mSurfaceH)) {
            return;
        }
        SurfaceControl sc = getSurfaceControl();
        if (sc != null && sc.isValid()) {
            String debugName = mPopupId > 0
                    ? ("LinuxPopup-" + mPopupId)
                    : ("LinuxWin-" + mWinId);
            NativeWmBridge.attachSurface(mWinId, mPopupId, sc, mSurfaceW, mSurfaceH,
                    mOpaque, debugName);
        }
    }

    public void detachSwapchain(boolean sendUnregister) {
        mInputHandler.cancelPendingGestures();
        NativeWmBridge.detachSurface(mWinId, mPopupId, sendUnregister);
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        mSurfaceReady = true;
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        if (width <= 0 || height <= 0) return;
        boolean firstAttach = (mSurfaceW == 0 || mSurfaceH == 0);
        mSurfaceW = width;
        mSurfaceH = height;

        SurfaceControl sc = getSurfaceControl();
        if (sc != null && sc.isValid()) {
            String debugName = mPopupId > 0
                    ? ("LinuxPopup-" + mPopupId)
                    : ("LinuxWin-" + mWinId);
            if (firstAttach) {
                NativeWmBridge.attachSurface(mWinId, mPopupId, sc, width, height,
                        mOpaque, debugName);
            } else if (!NativeWmBridge.resizeSurface(mWinId, mPopupId, width, height)) {
                NativeWmBridge.attachSurface(mWinId, mPopupId, sc, width, height,
                        mOpaque, debugName);
            }
        }
        if (mSizeListener != null) {
            mSizeListener.onSurfaceReadyOrResized(width, height);
        }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        mSurfaceReady = false;
        mSurfaceW = 0;
        mSurfaceH = 0;
        detachSwapchain(true);
        if (mSizeListener != null) {
            mSizeListener.onSurfaceDestroyed();
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!hasFocus() && event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            requestFocus();
        }
        return mInputHandler.onTouchEvent(event);
    }

    @Override
    public boolean onHoverEvent(MotionEvent event) {
        return mInputHandler.onHoverEvent(event);
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        return mInputHandler.onGenericMotionEvent(event) || super.onGenericMotionEvent(event);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK
                || keyCode == KeyEvent.KEYCODE_VOLUME_UP
                || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
                || keyCode == KeyEvent.KEYCODE_POWER) {
            return super.onKeyDown(keyCode, event);
        }
        return handleKeyEvent(event) || super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK
                || keyCode == KeyEvent.KEYCODE_VOLUME_UP
                || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
                || keyCode == KeyEvent.KEYCODE_POWER) {
            return super.onKeyUp(keyCode, event);
        }
        return handleKeyEvent(event) || super.onKeyUp(keyCode, event);
    }

    @Override
    public boolean onKeyMultiple(int keyCode, int repeatCount, KeyEvent event) {
        String chars = event.getCharacters();
        if (!TextUtils.isEmpty(chars)) {
            NativeWmBridge.sendImeCommit(mWinId, chars);
            return true;
        }
        return super.onKeyMultiple(keyCode, repeatCount, event);
    }

    public boolean handleKeyEvent(KeyEvent event) {
        int action = event.getAction();
        if (action == KeyEvent.ACTION_MULTIPLE) {
            String chars = event.getCharacters();
            if (!TextUtils.isEmpty(chars)) {
                NativeWmBridge.sendImeCommit(mWinId, chars);
                return true;
            }
            return false;
        }
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) {
            return false;
        }

        int evdev = LinuxKeyMap.toEvdevKeycode(event);
        if (evdev > 0) {
            int depressed = LinuxKeyMap.toXkbDepressedMods(event.getMetaState());
            int locked = LinuxKeyMap.toXkbLockedMods(event.getMetaState());
            NativeWmBridge.sendKeyEvent(mWinId, evdev, action == KeyEvent.ACTION_DOWN,
                    depressed, 0, locked, event.getEventTime());
            return true;
        }

        // Soft keyboard synthetic Unicode characters with no evdev keycode
        if (action == KeyEvent.ACTION_DOWN) {
            int unicode = event.getUnicodeChar();
            if (unicode > 0 && !Character.isISOControl(unicode)) {
                NativeWmBridge.sendImeCommit(mWinId, new String(Character.toChars(unicode)));
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean onCheckIsTextEditor() {
        return true;
    }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        outAttrs.inputType = buildAndroidInputType(mImePurpose, mImeHint);
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_FULLSCREEN
                | buildAndroidImeAction(mImePurpose);
        mInputConnection = new LinuxInputConnection(this, mWinId);
        mInputConnection.updateSurrounding(mSurroundingText, mSurroundingCursor);
        return mInputConnection;
    }

    private boolean isImeCurrentlyVisible() {
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(this);
        if (insets != null) {
            return insets.isVisible(WindowInsetsCompat.Type.ime());
        }
        return mImeVisible;
    }

    private void onCleanTouchTap() {
        if (!mTapResummonImeEnabled || !mImeEnabled || isImeCurrentlyVisible()) {
            return;
        }
        mUiHandler.removeCallbacks(mTapResummonRunnable);
        mUiHandler.postDelayed(mTapResummonRunnable, TAP_RESUMMON_DELAY_MS);
    }

    private void requestShowIme() {
        mPendingShowIme = true;
        mShowImeRetryIndex = 0;
        mUiHandler.removeCallbacks(mShowImeRetryRunnable);
        attemptShowIme();
    }

    private void scheduleShowImeRetry() {
        if (!mPendingShowIme || !mImeEnabled) {
            return;
        }
        if (mShowImeRetryIndex >= SHOW_IME_RETRY_DELAYS_MS.length) {
            mPendingShowIme = false;
            return;
        }
        long delay = SHOW_IME_RETRY_DELAYS_MS[mShowImeRetryIndex++];
        mUiHandler.removeCallbacks(mShowImeRetryRunnable);
        mUiHandler.postDelayed(mShowImeRetryRunnable, delay);
    }

    private void attemptShowIme() {
        if (!mPendingShowIme || !mImeEnabled) {
            return;
        }
        if (isImeCurrentlyVisible()) {
            mPendingShowIme = false;
            mShowImeRetryIndex = 0;
            if (mPendingRestartInput) {
                mPendingRestartInput = false;
                InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
                if (imm != null) {
                    imm.restartInput(this);
                }
            }
            return;
        }
        if (!isAttachedToWindow() || !hasWindowFocus() || getWindowToken() == null) {
            // Retain mPendingShowIme; onWindowFocusChanged(true) / onAttachedToWindow() will fire.
            return;
        }
        if (!hasFocus()) {
            requestFocus();
        }
        InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
        if (imm == null) {
            mPendingShowIme = false;
            return;
        }
        if (mPendingRestartInput || (mShowImeRetryIndex > 0 && !imm.isActive(this))) {
            mPendingRestartInput = false;
            imm.restartInput(this);
        }
        boolean shown = imm.showSoftInput(this, 0);
        if (!shown || !imm.isActive(this)) {
            scheduleShowImeRetry();
        } else if (mShowImeRetryIndex == 0) {
            // One short verification retry in case Android IMM dropped an early startup show.
            scheduleShowImeRetry();
        } else {
            mPendingShowIme = false;
        }
    }

    public void applyImeState(boolean enabled, boolean showKeyboard, int hint, int purpose,
            String surroundingText, int surroundingCursor) {
        boolean typeChanged = (mImeHint != hint || mImePurpose != purpose);
        mImeEnabled = enabled;
        mImeHint = hint;
        mImePurpose = purpose;
        mSurroundingText = surroundingText != null ? surroundingText : "";
        mSurroundingCursor = surroundingCursor;

        if (mInputConnection != null) {
            mInputConnection.updateSurrounding(mSurroundingText, mSurroundingCursor);
        }

        InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
        if (imm == null) return;

        if (enabled) {
            if (typeChanged) {
                mPendingRestartInput = true;
            }
            if (showKeyboard) {
                mUiHandler.removeCallbacks(mTapResummonRunnable);
                requestShowIme();
            } else if (typeChanged && isImeCurrentlyVisible()) {
                mPendingRestartInput = false;
                imm.restartInput(this);
            }
        } else {
            mPendingShowIme = false;
            mPendingRestartInput = false;
            mShowImeRetryIndex = 0;
            mUiHandler.removeCallbacks(mShowImeRetryRunnable);
            mUiHandler.removeCallbacks(mTapResummonRunnable);
            if (mInputConnection != null) {
                mInputConnection.resetComposing();
            }
            if (getWindowToken() != null) {
                imm.hideSoftInputFromWindow(getWindowToken(), 0);
            }
        }
    }

    public void hideIme() {
        mPendingShowIme = false;
        mShowImeRetryIndex = 0;
        mUiHandler.removeCallbacks(mShowImeRetryRunnable);
        mUiHandler.removeCallbacks(mTapResummonRunnable);
        if (mInputConnection != null) {
            mInputConnection.resetComposing();
        }
        InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
        if (imm != null && getWindowToken() != null) {
            imm.hideSoftInputFromWindow(getWindowToken(), 0);
        }
    }

    private static int buildAndroidInputType(int purpose, int hint) {
        int inputType;
        switch (purpose) {
            case NativeWmBridge.IME_PURPOSE_DIGITS:
                inputType = InputType.TYPE_CLASS_NUMBER;
                break;
            case NativeWmBridge.IME_PURPOSE_NUMBER:
                inputType = InputType.TYPE_CLASS_NUMBER
                        | InputType.TYPE_NUMBER_FLAG_DECIMAL
                        | InputType.TYPE_NUMBER_FLAG_SIGNED;
                break;
            case NativeWmBridge.IME_PURPOSE_PHONE:
                inputType = InputType.TYPE_CLASS_PHONE;
                break;
            case NativeWmBridge.IME_PURPOSE_URL:
                inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI;
                break;
            case NativeWmBridge.IME_PURPOSE_EMAIL:
                inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS;
                break;
            case NativeWmBridge.IME_PURPOSE_PASSWORD:
                inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
                break;
            case NativeWmBridge.IME_PURPOSE_PIN:
                inputType = InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD;
                break;
            case NativeWmBridge.IME_PURPOSE_DATE:
                inputType = InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_DATE;
                break;
            case NativeWmBridge.IME_PURPOSE_TIME:
                inputType = InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_TIME;
                break;
            case NativeWmBridge.IME_PURPOSE_DATETIME:
                inputType = InputType.TYPE_CLASS_DATETIME;
                break;
            case NativeWmBridge.IME_PURPOSE_TERMINAL:
                inputType = InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
                break;
            default:
                inputType = InputType.TYPE_CLASS_TEXT;
                break;
        }

        if ((inputType & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT) {
            if ((hint & NativeWmBridge.IME_HINT_MULTILINE) != 0) {
                inputType |= InputType.TYPE_TEXT_FLAG_MULTI_LINE;
            }
            if ((hint & NativeWmBridge.IME_HINT_AUTO_CAPITALIZATION) != 0) {
                inputType |= InputType.TYPE_TEXT_FLAG_CAP_SENTENCES;
            }
            if ((hint & NativeWmBridge.IME_HINT_UPPERCASE) != 0) {
                inputType |= InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS;
            }
            if ((hint & NativeWmBridge.IME_HINT_TITLECASE) != 0) {
                inputType |= InputType.TYPE_TEXT_FLAG_CAP_WORDS;
            }
            if ((hint & (NativeWmBridge.IME_HINT_HIDDEN_TEXT
                    | NativeWmBridge.IME_HINT_SENSITIVE_DATA)) != 0) {
                inputType |= InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
            }
        }
        return inputType;
    }

    private static int buildAndroidImeAction(int purpose) {
        if (purpose == NativeWmBridge.IME_PURPOSE_URL) {
            return EditorInfo.IME_ACTION_GO;
        }
        return EditorInfo.IME_ACTION_NONE;
    }
}
