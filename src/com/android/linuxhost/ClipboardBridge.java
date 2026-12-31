/*
 * Copyright (C) 2026 Mainline Linux Android Bridge Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.linuxhost;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Bidirectional Android <-> Linux clipboard synchronization with hash-based loop prevention.
 */
public final class ClipboardBridge implements ClipboardManager.OnPrimaryClipChangedListener {
    private static final String TAG = "ClipboardBridge";

    private final Context mContext;
    private final ClipboardManager mClipboard;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    private boolean mRegistered = false;
    private String mLastLinuxHash = "";
    private String mLastAndroidHash = "";
    private boolean mSuppressNextLocalCallback = false;

    public ClipboardBridge(Context context) {
        mContext = context.getApplicationContext();
        mClipboard = mContext.getSystemService(ClipboardManager.class);
    }

    public void start() {
        mMainHandler.post(() -> {
            if (!mRegistered && mClipboard != null) {
                mClipboard.addPrimaryClipChangedListener(this);
                mRegistered = true;
            }
        });
    }

    public void stop() {
        mMainHandler.post(() -> {
            if (mRegistered && mClipboard != null) {
                mClipboard.removePrimaryClipChangedListener(this);
                mRegistered = false;
            }
        });
    }

    /** Called when Linux host emits `clipboard_changed`. */
    public void onHostClipboardChanged(String text) {
        if (text == null) return;
        final String hash = sha256Hex(text);
        mMainHandler.post(() -> {
            if (mClipboard == null) return;
            if (hash.equals(mLastAndroidHash)) {
                return;
            }
            mLastLinuxHash = hash;
            mSuppressNextLocalCallback = true;
            try {
                mClipboard.setPrimaryClip(ClipData.newPlainText("Linux", text));
            } catch (Exception e) {
                mSuppressNextLocalCallback = false;
                Log.w(TAG, "Failed to update Android clipboard", e);
            }
        });
    }

    /** Syncs current Android clipboard to Linux (e.g., when a Linux window gains focus). */
    public void syncAndroidToHostIfChanged() {
        mMainHandler.post(() -> pushCurrentAndroidClip(false));
    }

    @Override
    public void onPrimaryClipChanged() {
        pushCurrentAndroidClip(true);
    }

    private void pushCurrentAndroidClip(boolean fromListener) {
        if (mClipboard == null || !NativeWmBridge.isConnected()) return;
        try {
            if (!mClipboard.hasPrimaryClip()) return;
            ClipData clip = mClipboard.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return;
            CharSequence cs = clip.getItemAt(0).coerceToText(mContext);
            if (cs == null) return;
            String text = truncateUtf8(cs.toString(), NativeWmBridge.CLIPBOARD_MAX_BYTES);
            String hash = sha256Hex(text);
            if (fromListener && mSuppressNextLocalCallback && hash.equals(mLastLinuxHash)) {
                mSuppressNextLocalCallback = false;
                return;
            }
            mSuppressNextLocalCallback = false;
            if (hash.equals(mLastAndroidHash) || hash.equals(mLastLinuxHash)) {
                return;
            }
            mLastAndroidHash = hash;
            NativeWmBridge.sendClipboardSet(text);
        } catch (Exception e) {
            Log.w(TAG, "Failed to read Android clipboard", e);
        }
    }

    private static String truncateUtf8(String s, int maxBytes) {
        if (TextUtils.isEmpty(s)) return "";
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) return s;
        int end = maxBytes;
        // Back up past UTF-8 continuation bytes (10xxxxxx) to avoid splitting a codepoint.
        while (end > 0 && (bytes[end] & 0xC0) == 0x80) {
            end--;
        }
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }

    private static String sha256Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(dig.length * 2);
            for (byte b : dig) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(s.hashCode());
        }
    }
}
