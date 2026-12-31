/*
 * Copyright (C) 2026 Mainline Linux Android Bridge Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.linuxhost;

import android.util.Log;
import android.view.SurfaceControl;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;

/**
 * JNI bridge to /run/robot-bridge/linux-wm.sock and zero-copy AHardwareBuffer
 * + ASurfaceControl swapchain rendering.
 */
public final class NativeWmBridge {
    private static final String TAG = "NativeWmBridge";
    public static final String DEFAULT_SOCKET_PATH = "/run/robot-bridge/linux-wm.sock";

    // Linux evdev pointer buttons (matches linux_wm_proto.h)
    public static final int BTN_LEFT = 0x110;
    public static final int BTN_RIGHT = 0x111;
    public static final int BTN_MIDDLE = 0x112;
    public static final int BTN_SIDE = 0x113;
    public static final int BTN_EXTRA = 0x114;

    // XKB modifier bitmasks (matches linux_wm_proto.h)
    public static final int MOD_SHIFT = 1 << 0;
    public static final int MOD_CAPS = 1 << 1;
    public static final int MOD_CTRL = 1 << 2;
    public static final int MOD_ALT = 1 << 3;
    public static final int MOD_MOD2 = 1 << 4;
    public static final int MOD_MOD3 = 1 << 5;
    public static final int MOD_LOGO = 1 << 6;
    public static final int MOD_MOD5 = 1 << 7;

    // zwp_text_input_v3 content hints
    public static final int IME_HINT_COMPLETION = 0x1;
    public static final int IME_HINT_SPELLCHECK = 0x2;
    public static final int IME_HINT_AUTO_CAPITALIZATION = 0x4;
    public static final int IME_HINT_LOWERCASE = 0x8;
    public static final int IME_HINT_UPPERCASE = 0x10;
    public static final int IME_HINT_TITLECASE = 0x20;
    public static final int IME_HINT_HIDDEN_TEXT = 0x40;
    public static final int IME_HINT_SENSITIVE_DATA = 0x80;
    public static final int IME_HINT_LATIN = 0x100;
    public static final int IME_HINT_MULTILINE = 0x200;

    // zwp_text_input_v3 content purposes
    public static final int IME_PURPOSE_NORMAL = 0;
    public static final int IME_PURPOSE_ALPHA = 1;
    public static final int IME_PURPOSE_DIGITS = 2;
    public static final int IME_PURPOSE_NUMBER = 3;
    public static final int IME_PURPOSE_PHONE = 4;
    public static final int IME_PURPOSE_URL = 5;
    public static final int IME_PURPOSE_EMAIL = 6;
    public static final int IME_PURPOSE_NAME = 7;
    public static final int IME_PURPOSE_PASSWORD = 8;
    public static final int IME_PURPOSE_PIN = 9;
    public static final int IME_PURPOSE_DATE = 10;
    public static final int IME_PURPOSE_TIME = 11;
    public static final int IME_PURPOSE_DATETIME = 12;
    public static final int IME_PURPOSE_TERMINAL = 13;

    public static final int CLIPBOARD_MAX_BYTES = 49152;

    static {
        System.loadLibrary("linux_host_jni");
    }

    public interface EventCallback {
        void onProtocolEvent(String json);
        void onConnectionChanged(boolean connected);
    }

    /**
     * Internal JNI callback receiver decoding standard UTF-8 byte[] (avoiding
     * JNI Modified UTF-8 issues on 4-byte emoji codepoints).
     */
    private static final class NativeCallbackAdapter {
        private final EventCallback mDelegate;

        NativeCallbackAdapter(EventCallback delegate) {
            mDelegate = delegate;
        }

        @SuppressWarnings("unused") // Called from JNI
        void onNativeEvent(byte[] utf8Json) {
            if (utf8Json == null || utf8Json.length == 0) return;
            mDelegate.onProtocolEvent(new String(utf8Json, StandardCharsets.UTF_8));
        }

        @SuppressWarnings("unused") // Called from JNI
        void onConnectionChanged(boolean connected) {
            mDelegate.onConnectionChanged(connected);
        }
    }

    private NativeWmBridge() {}

    public static boolean start(String socketPath, EventCallback callback) {
        if (callback == null) return false;
        return nativeStart(socketPath != null ? socketPath : DEFAULT_SOCKET_PATH,
                new NativeCallbackAdapter(callback));
    }

    private static boolean sendJson(JSONObject obj) {
        byte[] utf8 = obj.toString().getBytes(StandardCharsets.UTF_8);
        return nativeSendJsonBytes(utf8);
    }

    public static void stop() {
        nativeStop();
    }

    public static boolean isConnected() {
        return nativeIsConnected();
    }

    public static boolean attachSurface(int winId, int popupId, SurfaceControl parentSc,
            int width, int height, boolean opaque, String debugName) {
        if (parentSc == null || !parentSc.isValid()) {
            return false;
        }
        return nativeAttachSurface(winId, popupId, parentSc, width, height, opaque, debugName);
    }

    public static boolean resizeSurface(int winId, int popupId, int width, int height) {
        if (width <= 0 || height <= 0) return false;
        return nativeResizeSurface(winId, popupId, width, height);
    }

    public static void detachSurface(int winId, int popupId, boolean sendUnregister) {
        nativeDetachSurface(winId, popupId, sendUnregister);
    }

    public static boolean sendConfigure(int winId, int physW, int physH, double scale,
            boolean focused, boolean suspended, boolean freeform) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "configure");
            obj.put("win_id", winId);
            obj.put("phys_w", Math.max(1, physW));
            obj.put("phys_h", Math.max(1, physH));
            obj.put("scale", scale);
            obj.put("focused", focused);
            obj.put("suspended", suspended);
            obj.put("freeform", freeform);
            obj.put("fd_count", 0);
            return sendJson(obj);
        } catch (JSONException e) {
            Log.e(TAG, "sendConfigure failed", e);
            return false;
        }
    }

    public static boolean sendFocusWindow(int winId, boolean focused) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "focus_window");
            obj.put("win_id", winId);
            obj.put("focused", focused);
            obj.put("fd_count", 0);
            return sendJson(obj);
        } catch (JSONException e) {
            return false;
        }
    }

    public static boolean sendCloseWindow(int winId) {
        return sendCloseWindow(winId, false);
    }

    public static boolean sendCloseWindow(int winId, boolean force) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "close_window");
            obj.put("win_id", winId);
            if (force) {
                obj.put("force", true);
            }
            obj.put("fd_count", 0);
            return sendJson(obj);
        } catch (JSONException e) {
            return false;
        }
    }

    public static boolean sendDismissPopup(int popupId) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "dismiss_popup");
            obj.put("popup_id", popupId);
            obj.put("fd_count", 0);
            return sendJson(obj);
        } catch (JSONException e) {
            return false;
        }
    }

    public static boolean sendTouchEvent(int winId, int popupId, String action,
            int touchId, double x, double y, long timeMs) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "touch_event");
            obj.put("win_id", winId);
            obj.put("popup_id", popupId);
            obj.put("action", action);
            obj.put("touch_id", touchId);
            obj.put("x", x);
            obj.put("y", y);
            obj.put("time_ms", timeMs);
            obj.put("fd_count", 0);
            return sendJson(obj);
        } catch (JSONException e) {
            return false;
        }
    }

    public static boolean sendPointerMotion(int winId, int popupId, String action,
            double x, double y, long timeMs) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "pointer_event");
            obj.put("win_id", winId);
            obj.put("popup_id", popupId);
            obj.put("action", action);
            obj.put("x", x);
            obj.put("y", y);
            obj.put("time_ms", timeMs);
            obj.put("fd_count", 0);
            return sendJson(obj);
        } catch (JSONException e) {
            return false;
        }
    }

    public static boolean sendPointerButton(int winId, int popupId, int button,
            boolean pressed, double x, double y, long timeMs) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "pointer_event");
            obj.put("win_id", winId);
            obj.put("popup_id", popupId);
            obj.put("action", "button");
            obj.put("x", x);
            obj.put("y", y);
            obj.put("button", button);
            obj.put("pressed", pressed);
            obj.put("time_ms", timeMs);
            obj.put("fd_count", 0);
            return sendJson(obj);
        } catch (JSONException e) {
            return false;
        }
    }

    public static boolean sendPointerAxis(int winId, int popupId, String axis,
            double value, int discrete, double x, double y, long timeMs) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "pointer_event");
            obj.put("win_id", winId);
            obj.put("popup_id", popupId);
            obj.put("action", "axis");
            obj.put("x", x);
            obj.put("y", y);
            obj.put("axis", axis);
            obj.put("axis_value", value);
            obj.put("axis_discrete", discrete);
            obj.put("time_ms", timeMs);
            obj.put("fd_count", 0);
            return sendJson(obj);
        } catch (JSONException e) {
            return false;
        }
    }

    public static boolean sendPointerFrame(int winId, int popupId, long timeMs) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "pointer_event");
            obj.put("win_id", winId);
            obj.put("popup_id", popupId);
            obj.put("action", "frame");
            obj.put("time_ms", timeMs);
            obj.put("fd_count", 0);
            return sendJson(obj);
        } catch (JSONException e) {
            return false;
        }
    }

    public static boolean sendKeyEvent(int winId, int evdevKeycode, boolean pressed,
            int modsDepressed, int modsLatched, int modsLocked, long timeMs) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "key_event");
            obj.put("win_id", winId);
            obj.put("keycode", evdevKeycode);
            obj.put("pressed", pressed);
            if (modsDepressed >= 0) {
                obj.put("mods_depressed", modsDepressed);
                obj.put("mods_latched", Math.max(0, modsLatched));
                obj.put("mods_locked", Math.max(0, modsLocked));
                obj.put("group", 0);
            }
            obj.put("time_ms", timeMs);
            obj.put("fd_count", 0);
            return sendJson(obj);
        } catch (JSONException e) {
            return false;
        }
    }

    public static boolean sendImeCommit(int winId, String text) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "ime_commit");
            obj.put("win_id", winId);
            obj.put("text", text != null ? text : "");
            obj.put("fd_count", 0);
            return sendJson(obj);
        } catch (JSONException e) {
            return false;
        }
    }

    public static boolean sendImePreedit(int winId, String text, int cursorBeginBytes,
            int cursorEndBytes) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "ime_preedit");
            obj.put("win_id", winId);
            obj.put("text", text != null ? text : "");
            obj.put("cursor_begin", Math.max(0, cursorBeginBytes));
            obj.put("cursor_end", Math.max(0, cursorEndBytes));
            obj.put("fd_count", 0);
            return sendJson(obj);
        } catch (JSONException e) {
            return false;
        }
    }

    public static boolean sendImeDeleteSurrounding(int winId, int beforeBytes, int afterBytes,
            int beforeChars, int afterChars) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "ime_delete_surrounding");
            obj.put("win_id", winId);
            obj.put("before_bytes", Math.max(0, beforeBytes));
            obj.put("after_bytes", Math.max(0, afterBytes));
            obj.put("before_chars", Math.max(0, beforeChars));
            obj.put("after_chars", Math.max(0, afterChars));
            obj.put("fd_count", 0);
            return sendJson(obj);
        } catch (JSONException e) {
            return false;
        }
    }

    public static boolean sendClipboardSet(String text) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", "clipboard_set");
            JSONArray mimes = new JSONArray();
            mimes.put("text/plain;charset=utf-8");
            mimes.put("text/plain");
            obj.put("mime_types", mimes);
            obj.put("text", text != null ? text : "");
            obj.put("fd_count", 0);
            return sendJson(obj);
        } catch (JSONException e) {
            return false;
        }
    }

    private static native boolean nativeStart(String socketPath, Object callback);
    private static native void nativeStop();
    private static native boolean nativeIsConnected();
    private static native boolean nativeSendJsonBytes(byte[] utf8Json);
    private static native boolean nativeAttachSurface(int winId, int popupId,
            SurfaceControl parentSc, int width, int height, boolean opaque, String debugName);
    private static native boolean nativeResizeSurface(int winId, int popupId,
            int width, int height);
    private static native void nativeDetachSurface(int winId, int popupId, boolean sendUnregister);
}
