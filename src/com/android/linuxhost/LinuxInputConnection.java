/*
 * Copyright (C) 2026 Mainline Linux Android Bridge Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.linuxhost;

import android.os.SystemClock;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.inputmethod.BaseInputConnection;

import java.nio.charset.StandardCharsets;

/**
 * Bridges Android IME InputConnection calls to linux-wm.sock
 * `ime_commit`, `ime_preedit`, `ime_delete_surrounding`, and `key_event`.
 */
public final class LinuxInputConnection extends BaseInputConnection {
    private final LinuxSurfaceView mSurfaceView;
    private final int mWinId;
    private String mComposingText = "";
    private String mSurroundingText = "";
    private int mSurroundingCursorByte = 0;

    public LinuxInputConnection(LinuxSurfaceView targetView, int winId) {
        super(targetView, false);
        mSurfaceView = targetView;
        mWinId = winId;
    }

    public void updateSurrounding(String surroundingText, int cursorByte) {
        mSurroundingText = surroundingText != null ? surroundingText : "";
        mSurroundingCursorByte = Math.max(0, cursorByte);
    }

    public void resetComposing() {
        if (!mComposingText.isEmpty()) {
            mComposingText = "";
            NativeWmBridge.sendImePreedit(mWinId, "", 0, 0);
        }
    }

    @Override
    public boolean commitText(CharSequence text, int newCursorPosition) {
        String s = text != null ? text.toString() : "";
        mComposingText = "";
        if (!s.isEmpty()) {
            commitWithNewlines(s);
        } else {
            NativeWmBridge.sendImePreedit(mWinId, "", 0, 0);
        }
        return true;
    }

    @Override
    public boolean setComposingText(CharSequence text, int newCursorPosition) {
        String s = text != null ? text.toString() : "";
        mComposingText = s;
        int utf8Len = s.getBytes(StandardCharsets.UTF_8).length;
        int cursorByte = (newCursorPosition > 0) ? utf8Len : 0;
        NativeWmBridge.sendImePreedit(mWinId, s, cursorByte, cursorByte);
        return true;
    }

    @Override
    public boolean finishComposingText() {
        flushComposingText();
        return true;
    }

    @Override
    public boolean deleteSurroundingText(int beforeLength, int afterLength) {
        int beforeChars = Math.max(0, beforeLength);
        int afterChars = Math.max(0, afterLength);
        if (beforeChars == 0 && afterChars == 0) {
            return true;
        }

        int beforeBytes = computeBeforeBytes(beforeChars);
        int afterBytes = computeAfterBytes(afterChars);
        NativeWmBridge.sendImeDeleteSurrounding(mWinId, beforeBytes, afterBytes,
                beforeChars, afterChars);
        return true;
    }

    @Override
    public boolean sendKeyEvent(KeyEvent event) {
        if (event != null && event.getAction() == KeyEvent.ACTION_DOWN) {
            int code = event.getKeyCode();
            if (code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                flushComposingText();
            }
        }
        return mSurfaceView.handleKeyEvent(event);
    }

    @Override
    public boolean performEditorAction(int editorAction) {
        flushComposingText();
        sendEnterKey();
        return true;
    }

    private void flushComposingText() {
        if (!mComposingText.isEmpty()) {
            String pending = mComposingText;
            mComposingText = "";
            commitWithNewlines(pending);
        }
    }

    private void commitWithNewlines(String text) {
        int len = text.length();
        int segStart = 0;
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r') {
                if (i > segStart) {
                    NativeWmBridge.sendImeCommit(mWinId, text.substring(segStart, i));
                }
                sendEnterKey();
                if (c == '\r' && i + 1 < len && text.charAt(i + 1) == '\n') {
                    i++;
                }
                segStart = i + 1;
            }
        }
        if (segStart < len) {
            NativeWmBridge.sendImeCommit(mWinId, text.substring(segStart));
        }
    }

    private void sendEnterKey() {
        long now = SystemClock.uptimeMillis();
        NativeWmBridge.sendKeyEvent(mWinId, LinuxKeyMap.EVDEV_KEY_ENTER, true, 0, 0, 0, now);
        NativeWmBridge.sendKeyEvent(mWinId, LinuxKeyMap.EVDEV_KEY_ENTER, false, 0, 0, 0, now);
    }

    @Override
    public CharSequence getTextBeforeCursor(int n, int flags) {
        if (n <= 0 || TextUtils.isEmpty(mSurroundingText)) {
            return "";
        }
        int charCursor = byteOffsetToCharIndex(mSurroundingText, mSurroundingCursorByte);
        int start = Math.max(0, charCursor - n);
        return mSurroundingText.substring(start, charCursor);
    }

    @Override
    public CharSequence getTextAfterCursor(int n, int flags) {
        if (n <= 0 || TextUtils.isEmpty(mSurroundingText)) {
            return "";
        }
        int charCursor = byteOffsetToCharIndex(mSurroundingText, mSurroundingCursorByte);
        int end = Math.min(mSurroundingText.length(), charCursor + n);
        return mSurroundingText.substring(charCursor, end);
    }

    private int computeBeforeBytes(int beforeChars) {
        if (beforeChars <= 0) return 0;
        if (!mSurroundingText.isEmpty() && mSurroundingCursorByte > 0) {
            int charCursor = byteOffsetToCharIndex(mSurroundingText, mSurroundingCursorByte);
            int start = Math.max(0, charCursor - beforeChars);
            String slice = mSurroundingText.substring(start, charCursor);
            int bytes = slice.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > 0) return bytes;
        }
        return beforeChars;
    }

    private int computeAfterBytes(int afterChars) {
        if (afterChars <= 0) return 0;
        if (!mSurroundingText.isEmpty()) {
            int charCursor = byteOffsetToCharIndex(mSurroundingText, mSurroundingCursorByte);
            int end = Math.min(mSurroundingText.length(), charCursor + afterChars);
            String slice = mSurroundingText.substring(charCursor, end);
            int bytes = slice.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > 0) return bytes;
        }
        return afterChars;
    }

    private static int byteOffsetToCharIndex(String text, int byteOffset) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        int clamped = Math.max(0, Math.min(byteOffset, bytes.length));
        return new String(bytes, 0, clamped, StandardCharsets.UTF_8).length();
    }
}
