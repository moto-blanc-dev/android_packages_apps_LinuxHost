/*
 * Copyright (C) 2026 Mainline Linux Android Bridge Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.linuxhost;

import android.util.SparseIntArray;
import android.view.KeyEvent;

/**
 * Maps Android KeyEvent keycodes and metastate to Linux evdev keycodes
 * (<linux/input-event-codes.h>) and XKB modifier bitmasks.
 */
public final class LinuxKeyMap {
    public static final int EVDEV_KEY_ESC = 1;
    public static final int EVDEV_KEY_BACKSPACE = 14;
    public static final int EVDEV_KEY_ENTER = 28;
    public static final int EVDEV_KEY_LEFTALT = 56;
    public static final int EVDEV_KEY_LEFT = 105;
    public static final int EVDEV_KEY_DELETE = 111;
    public static final int EVDEV_KEY_BACK = 158;

    private static final SparseIntArray KEYCODE_TO_EVDEV = new SparseIntArray(160);

    static {
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_ESCAPE, 1);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_1, 2);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_2, 3);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_3, 4);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_4, 5);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_5, 6);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_6, 7);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_7, 8);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_8, 9);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_9, 10);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_0, 11);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_MINUS, 12);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_EQUALS, 13);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_DEL, 14);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_TAB, 15);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_Q, 16);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_W, 17);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_E, 18);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_R, 19);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_T, 20);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_Y, 21);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_U, 22);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_I, 23);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_O, 24);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_P, 25);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_LEFT_BRACKET, 26);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_RIGHT_BRACKET, 27);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_ENTER, 28);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_CTRL_LEFT, 29);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_A, 30);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_S, 31);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_D, 32);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_F, 33);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_G, 34);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_H, 35);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_J, 36);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_K, 37);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_L, 38);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_SEMICOLON, 39);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_APOSTROPHE, 40);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_GRAVE, 41);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_SHIFT_LEFT, 42);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_BACKSLASH, 43);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_Z, 44);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_X, 45);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_C, 46);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_V, 47);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_B, 48);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_N, 49);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_M, 50);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_COMMA, 51);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_PERIOD, 52);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_SLASH, 53);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_SHIFT_RIGHT, 54);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_NUMPAD_MULTIPLY, 55);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_ALT_LEFT, 56);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_SPACE, 57);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_CAPS_LOCK, 58);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_F1, 59);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_F2, 60);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_F3, 61);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_F4, 62);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_F5, 63);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_F6, 64);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_F7, 65);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_F8, 66);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_F9, 67);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_F10, 68);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_NUM_LOCK, 69);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_SCROLL_LOCK, 70);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_NUMPAD_7, 71);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_NUMPAD_8, 72);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_NUMPAD_9, 73);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_NUMPAD_SUBTRACT, 74);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_NUMPAD_4, 75);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_NUMPAD_5, 76);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_NUMPAD_6, 77);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_NUMPAD_ADD, 78);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_NUMPAD_1, 79);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_NUMPAD_2, 80);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_NUMPAD_3, 81);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_NUMPAD_0, 82);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_NUMPAD_DOT, 83);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_ZENKAKU_HANKAKU, 85);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_F11, 87);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_F12, 88);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_RO, 89);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_HENKAN, 92);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_KATAKANA_HIRAGANA, 93);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_MUHENKAN, 94);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_NUMPAD_ENTER, 96);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_CTRL_RIGHT, 97);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_NUMPAD_DIVIDE, 98);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_SYSRQ, 99);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_ALT_RIGHT, 100);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_MOVE_HOME, 102);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_DPAD_UP, 103);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_PAGE_UP, 104);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_DPAD_LEFT, 105);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_DPAD_RIGHT, 106);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_MOVE_END, 107);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_DPAD_DOWN, 108);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_PAGE_DOWN, 109);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_INSERT, 110);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_FORWARD_DEL, 111);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_VOLUME_MUTE, 113);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_NUMPAD_EQUALS, 117);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_BREAK, 119);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_NUMPAD_COMMA, 121);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_KANA, 122);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_EISU, 123);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_YEN, 124);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_META_LEFT, 125);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_META_RIGHT, 126);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_MENU, 127);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_COPY, 133);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_PASTE, 135);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_CUT, 137);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_BACK, 158);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_FORWARD, 159);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_MEDIA_NEXT, 163);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 164);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_MEDIA_PREVIOUS, 165);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_MEDIA_STOP, 166);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_REFRESH, 173);
        KEYCODE_TO_EVDEV.put(KeyEvent.KEYCODE_DPAD_CENTER, 28);
    }

    private LinuxKeyMap() {}

    public static int toEvdevKeycode(KeyEvent event) {
        int scanCode = event.getScanCode();
        // Hardware keyboard events carry authentic Linux evdev scan codes directly.
        if (scanCode > 0 && scanCode < 768 && event.getDeviceId() > 0) {
            return scanCode;
        }
        return KEYCODE_TO_EVDEV.get(event.getKeyCode(), 0);
    }

    public static int toXkbDepressedMods(int metaState) {
        int mods = 0;
        if ((metaState & KeyEvent.META_SHIFT_ON) != 0) mods |= NativeWmBridge.MOD_SHIFT;
        if ((metaState & KeyEvent.META_CTRL_ON) != 0) mods |= NativeWmBridge.MOD_CTRL;
        if ((metaState & KeyEvent.META_ALT_LEFT_ON) != 0
                || ((metaState & KeyEvent.META_ALT_ON) != 0
                && (metaState & KeyEvent.META_ALT_RIGHT_ON) == 0)) {
            mods |= NativeWmBridge.MOD_ALT;
        }
        if ((metaState & KeyEvent.META_ALT_RIGHT_ON) != 0) mods |= NativeWmBridge.MOD_MOD5;
        if ((metaState & KeyEvent.META_META_ON) != 0) mods |= NativeWmBridge.MOD_LOGO;
        return mods;
    }

    public static int toXkbLockedMods(int metaState) {
        int mods = 0;
        if ((metaState & KeyEvent.META_CAPS_LOCK_ON) != 0) mods |= NativeWmBridge.MOD_CAPS;
        if ((metaState & KeyEvent.META_NUM_LOCK_ON) != 0) mods |= NativeWmBridge.MOD_MOD2;
        return mods;
    }
}
