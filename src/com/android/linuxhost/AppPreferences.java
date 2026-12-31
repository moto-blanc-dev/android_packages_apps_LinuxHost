/*
 * Copyright (C) 2026 Mainline Linux Android Bridge Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.linuxhost;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Stores global Linux app defaults (touch input mode, XWayland access, back key,
 * IME behavior, global environment variables), optional per-app overrides
 * (falling back to global settings when unset, plus per-app launch arguments and
 * environment variables), and recent launch history for dynamic shortcuts.
 */
public final class AppPreferences {
    private static final String PREFS_NAME = "linux_app_prefs";
    private static final String KEY_RECENT_APPS = "recent_apps";
    private static final int MAX_RECENTS = 4;

    public static final int BACK_ACTION_NAV_BACK = 0;
    public static final int BACK_ACTION_ESC = 1;
    public static final int BACK_ACTION_ALT_LEFT = 2;

    public static final int ENV_ERR_FORMAT = 1;
    public static final int ENV_ERR_INVALID_KEY = 2;
    public static final int ENV_ERR_RESERVED_KEY = 3;

    private static final String KEY_GLOBAL_POINTER_MODE = "global_pointer_mode";
    private static final String KEY_GLOBAL_ALLOW_XWAYLAND = "global_allow_xwayland";
    private static final String KEY_GLOBAL_BACK_ACTION = "global_back_action";
    private static final String KEY_GLOBAL_TAP_RESUMMON_IME = "global_tap_resummon_ime";
    private static final String KEY_GLOBAL_EXTRA_ENV = "global_extra_env";
    private static final String LEGACY_KEY_GLOBAL_FORCE_X11 = "global_force_x11";

    private static final String PREFIX_APP_POINTER = "app_pointer_mode_";
    private static final String PREFIX_APP_ALLOW_XWAYLAND = "app_allow_xwayland_";
    private static final String PREFIX_APP_BACK_ACTION = "app_back_action_";
    private static final String PREFIX_APP_TAP_RESUMMON_IME = "app_tap_resummon_ime_";
    private static final String PREFIX_APP_EXTRA_ARGS = "app_extra_args_";
    private static final String PREFIX_APP_EXTRA_ENV = "app_extra_env_";
    private static final String LEGACY_PREFIX_APP_FORCE_X11 = "app_force_x11_";

    public static final class EnvValidationError {
        public final int code;
        public final String token;

        public EnvValidationError(int code, String token) {
            this.code = code;
            this.token = token != null ? token : "";
        }
    }

    public static final class GlobalSettings {
        public final boolean pointerMode;
        public final boolean allowXwayland;
        public final int backAction;
        public final boolean tapResummonIme;
        public final String extraEnv;

        public GlobalSettings(boolean pointerMode, boolean allowXwayland, int backAction) {
            this(pointerMode, allowXwayland, backAction, true, "");
        }

        public GlobalSettings(boolean pointerMode, boolean allowXwayland, int backAction,
                boolean tapResummonIme) {
            this(pointerMode, allowXwayland, backAction, tapResummonIme, "");
        }

        public GlobalSettings(boolean pointerMode, boolean allowXwayland, int backAction,
                boolean tapResummonIme, @Nullable String extraEnv) {
            this.pointerMode = pointerMode;
            this.allowXwayland = allowXwayland;
            this.backAction = sanitizeBackAction(backAction);
            this.tapResummonIme = tapResummonIme;
            this.extraEnv = extraEnv != null ? extraEnv : "";
        }
    }

    /**
     * Per-app override values; null indicates "follow global setting".
     * extraArgs and extraEnv are raw text strings (empty when unset).
     */
    public static final class AppOverrides {
        @Nullable public final Boolean pointerMode;
        @Nullable public final Boolean allowXwayland;
        @Nullable public final Integer backAction;
        @Nullable public final Boolean tapResummonIme;
        public final String extraArgs;
        public final String extraEnv;

        public AppOverrides(@Nullable Boolean pointerMode, @Nullable Boolean allowXwayland,
                @Nullable Integer backAction) {
            this(pointerMode, allowXwayland, backAction, null, "", "");
        }

        public AppOverrides(@Nullable Boolean pointerMode, @Nullable Boolean allowXwayland,
                @Nullable Integer backAction, @Nullable Boolean tapResummonIme) {
            this(pointerMode, allowXwayland, backAction, tapResummonIme, "", "");
        }

        public AppOverrides(@Nullable Boolean pointerMode, @Nullable Boolean allowXwayland,
                @Nullable Integer backAction, @Nullable Boolean tapResummonIme,
                @Nullable String extraArgs, @Nullable String extraEnv) {
            this.pointerMode = pointerMode;
            this.allowXwayland = allowXwayland;
            this.backAction = backAction != null ? sanitizeBackAction(backAction) : null;
            this.tapResummonIme = tapResummonIme;
            this.extraArgs = extraArgs != null ? extraArgs : "";
            this.extraEnv = extraEnv != null ? extraEnv : "";
        }
    }

    public static final class EffectiveSettings {
        public final boolean pointerMode;
        public final boolean allowXwayland;
        public final int backAction;
        public final boolean tapResummonIme;
        public final List<String> extraArgs;
        public final Map<String, String> extraEnv;

        public EffectiveSettings(boolean pointerMode, boolean allowXwayland, int backAction,
                boolean tapResummonIme, List<String> extraArgs, Map<String, String> extraEnv) {
            this.pointerMode = pointerMode;
            this.allowXwayland = allowXwayland;
            this.backAction = sanitizeBackAction(backAction);
            this.tapResummonIme = tapResummonIme;
            this.extraArgs = extraArgs != null
                    ? Collections.unmodifiableList(new ArrayList<>(extraArgs))
                    : Collections.emptyList();
            this.extraEnv = extraEnv != null
                    ? Collections.unmodifiableMap(new LinkedHashMap<>(extraEnv))
                    : Collections.emptyMap();
        }
    }

    public static int sanitizeBackAction(int action) {
        if (action == BACK_ACTION_ESC || action == BACK_ACTION_ALT_LEFT) {
            return action;
        }
        return BACK_ACTION_NAV_BACK;
    }

    public static boolean isReservedEnvKey(@Nullable String key) {
        return "WAYLAND_DISPLAY".equals(key)
                || "WAYLAND_SOCKET".equals(key)
                || "ROBOT_WM_WAYLAND_DISPLAY".equals(key);
    }

    public static boolean isValidEnvKey(@Nullable String key) {
        if (TextUtils.isEmpty(key)) return false;
        char c0 = key.charAt(0);
        if (!((c0 >= 'A' && c0 <= 'Z') || (c0 >= 'a' && c0 <= 'z') || c0 == '_')) {
            return false;
        }
        for (int i = 1; i < key.length(); i++) {
            char c = key.charAt(i);
            if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '_')) {
                return false;
            }
        }
        return !isReservedEnvKey(key);
    }

    /**
     * Tokenizes a shell-style launch arguments string (supporting single quotes,
     * double quotes, and backslash escapes) into individual argv tokens.
     */
    public static List<String> parseArgs(@Nullable String raw) {
        List<String> result = new ArrayList<>();
        if (TextUtils.isEmpty(raw)) return result;

        StringBuilder cur = new StringBuilder();
        boolean hasToken = false;
        char quote = 0;
        int len = raw.length();

        for (int i = 0; i < len; i++) {
            char c = raw.charAt(i);
            if (quote == 0) {
                if (Character.isWhitespace(c)) {
                    if (hasToken) {
                        result.add(cur.toString());
                        cur.setLength(0);
                        hasToken = false;
                    }
                } else if (c == '\'' || c == '"') {
                    quote = c;
                    hasToken = true;
                } else if (c == '\\' && i + 1 < len) {
                    cur.append(raw.charAt(++i));
                    hasToken = true;
                } else {
                    cur.append(c);
                    hasToken = true;
                }
            } else if (quote == '\'') {
                if (c == '\'') {
                    quote = 0;
                } else {
                    cur.append(c);
                }
            } else { // double quote
                if (c == '"') {
                    quote = 0;
                } else if (c == '\\' && i + 1 < len) {
                    char next = raw.charAt(i + 1);
                    if (next == '"' || next == '\\') {
                        cur.append(next);
                        i++;
                    } else {
                        cur.append(c);
                    }
                } else {
                    cur.append(c);
                }
            }
        }

        if (hasToken) {
            result.add(cur.toString());
        }
        return result;
    }

    /**
     * Parses newline-separated KEY=VALUE lines into an ordered map.
     * Blank lines, # comment lines, invalid keys, and reserved compositor keys are skipped.
     */
    public static Map<String, String> parseEnvVars(@Nullable String raw) {
        Map<String, String> result = new LinkedHashMap<>();
        if (TextUtils.isEmpty(raw)) return result;

        String[] lines = raw.split("\n", -1);
        for (String line : lines) {
            if (line.endsWith("\r")) {
                line = line.substring(0, line.length() - 1);
            }
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = line.substring(0, eq).trim();
            String val = line.substring(eq + 1);
            if (!isValidEnvKey(key)) {
                continue;
            }
            result.put(key, val);
        }
        return result;
    }

    /**
     * Validates newline-separated KEY=VALUE input for inline UI feedback.
     * Returns null when every non-blank, non-comment line is valid.
     */
    @Nullable
    public static EnvValidationError validateEnvVars(@Nullable String raw) {
        if (TextUtils.isEmpty(raw)) return null;

        String[] lines = raw.split("\n", -1);
        for (String line : lines) {
            if (line.endsWith("\r")) {
                line = line.substring(0, line.length() - 1);
            }
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int eq = line.indexOf('=');
            if (eq <= 0) {
                return new EnvValidationError(ENV_ERR_FORMAT, trimmed);
            }
            String key = line.substring(0, eq).trim();
            if (isReservedEnvKey(key)) {
                return new EnvValidationError(ENV_ERR_RESERVED_KEY, key);
            }
            if (!isValidEnvKey(key)) {
                return new EnvValidationError(ENV_ERR_INVALID_KEY, key);
            }
        }
        return null;
    }

    private final SharedPreferences mPrefs;

    public AppPreferences(Context context) {
        Context storageCtx = context.createDeviceProtectedStorageContext();
        mPrefs = storageCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static String normalizeKey(String appKey) {
        if (TextUtils.isEmpty(appKey)) return "";
        String k = appKey.trim().toLowerCase(Locale.ROOT);
        if (k.endsWith(".desktop")) {
            k = k.substring(0, k.length() - ".desktop".length());
        }
        return k;
    }

    public GlobalSettings getGlobalSettings() {
        boolean pointer = mPrefs.getBoolean(KEY_GLOBAL_POINTER_MODE, false);
        boolean allowXwayland = mPrefs.getBoolean(KEY_GLOBAL_ALLOW_XWAYLAND, true);
        int backAction = sanitizeBackAction(
                mPrefs.getInt(KEY_GLOBAL_BACK_ACTION, BACK_ACTION_NAV_BACK));
        boolean tapResummonIme = mPrefs.getBoolean(KEY_GLOBAL_TAP_RESUMMON_IME, true);
        String extraEnv = mPrefs.getString(KEY_GLOBAL_EXTRA_ENV, "");
        return new GlobalSettings(pointer, allowXwayland, backAction, tapResummonIme, extraEnv);
    }

    public void saveGlobalSettings(boolean pointerMode, boolean allowXwayland, int backAction,
            boolean tapResummonIme, @Nullable String extraEnv) {
        SharedPreferences.Editor ed = mPrefs.edit()
                .putBoolean(KEY_GLOBAL_POINTER_MODE, pointerMode)
                .putBoolean(KEY_GLOBAL_ALLOW_XWAYLAND, allowXwayland)
                .putInt(KEY_GLOBAL_BACK_ACTION, sanitizeBackAction(backAction))
                .putBoolean(KEY_GLOBAL_TAP_RESUMMON_IME, tapResummonIme)
                .remove(LEGACY_KEY_GLOBAL_FORCE_X11);
        if (TextUtils.isEmpty(extraEnv)) {
            ed.remove(KEY_GLOBAL_EXTRA_ENV);
        } else {
            ed.putString(KEY_GLOBAL_EXTRA_ENV, extraEnv);
        }
        ed.apply();
    }

    public AppOverrides getAppOverrides(String appKey) {
        String k = normalizeKey(appKey);
        if (TextUtils.isEmpty(k)) {
            return new AppOverrides(null, null, null, null, "", "");
        }

        Boolean pointer = readNullableBool(PREFIX_APP_POINTER + k);
        Boolean allowXwayland = readNullableBool(PREFIX_APP_ALLOW_XWAYLAND + k);
        Integer backAction = readNullableInt(PREFIX_APP_BACK_ACTION + k);
        Boolean tapResummonIme = readNullableBool(PREFIX_APP_TAP_RESUMMON_IME + k);
        String extraArgs = mPrefs.getString(PREFIX_APP_EXTRA_ARGS + k, null);
        String extraEnv = mPrefs.getString(PREFIX_APP_EXTRA_ENV + k, null);

        if (pointer == null || allowXwayland == null || backAction == null
                || tapResummonIme == null || extraArgs == null || extraEnv == null) {
            int dot = k.lastIndexOf('.');
            if (dot >= 0 && dot + 1 < k.length()) {
                String tail = k.substring(dot + 1);
                if (pointer == null) {
                    pointer = readNullableBool(PREFIX_APP_POINTER + tail);
                }
                if (allowXwayland == null) {
                    allowXwayland = readNullableBool(PREFIX_APP_ALLOW_XWAYLAND + tail);
                }
                if (backAction == null) {
                    backAction = readNullableInt(PREFIX_APP_BACK_ACTION + tail);
                }
                if (tapResummonIme == null) {
                    tapResummonIme = readNullableBool(PREFIX_APP_TAP_RESUMMON_IME + tail);
                }
                if (extraArgs == null) {
                    extraArgs = mPrefs.getString(PREFIX_APP_EXTRA_ARGS + tail, null);
                }
                if (extraEnv == null) {
                    extraEnv = mPrefs.getString(PREFIX_APP_EXTRA_ENV + tail, null);
                }
            }
        }
        return new AppOverrides(
                pointer, allowXwayland, backAction, tapResummonIme, extraArgs, extraEnv);
    }

    public EffectiveSettings getEffectiveSettings(String appKey) {
        return getEffectiveSettings(appKey, null);
    }

    public EffectiveSettings getEffectiveSettings(String primaryKey, @Nullable String fallbackKey) {
        GlobalSettings global = getGlobalSettings();
        AppOverrides primary = getAppOverrides(primaryKey);
        AppOverrides fallback = !TextUtils.isEmpty(fallbackKey)
                && !normalizeKey(primaryKey).equals(normalizeKey(fallbackKey))
                ? getAppOverrides(fallbackKey) : null;

        Boolean ovPointer = primary.pointerMode != null
                ? primary.pointerMode : (fallback != null ? fallback.pointerMode : null);
        Boolean ovAllowXw = primary.allowXwayland != null
                ? primary.allowXwayland : (fallback != null ? fallback.allowXwayland : null);
        Integer ovBack = primary.backAction != null
                ? primary.backAction : (fallback != null ? fallback.backAction : null);
        Boolean ovTapIme = primary.tapResummonIme != null
                ? primary.tapResummonIme : (fallback != null ? fallback.tapResummonIme : null);

        String rawArgs = !TextUtils.isEmpty(primary.extraArgs)
                ? primary.extraArgs : (fallback != null ? fallback.extraArgs : "");
        String rawAppEnv = !TextUtils.isEmpty(primary.extraEnv)
                ? primary.extraEnv : (fallback != null ? fallback.extraEnv : "");

        boolean pointer = ovPointer != null ? ovPointer : global.pointerMode;
        boolean allowXwayland = ovAllowXw != null ? ovAllowXw : global.allowXwayland;
        int backAction = ovBack != null ? ovBack : global.backAction;
        boolean tapResummonIme = ovTapIme != null ? ovTapIme : global.tapResummonIme;

        List<String> parsedArgs = parseArgs(rawArgs);
        Map<String, String> mergedEnv = new LinkedHashMap<>(parseEnvVars(global.extraEnv));
        mergedEnv.putAll(parseEnvVars(rawAppEnv));

        return new EffectiveSettings(
                pointer, allowXwayland, backAction, tapResummonIme, parsedArgs, mergedEnv);
    }

    public void saveAppOverrides(String appKey, @Nullable Boolean pointerMode,
            @Nullable Boolean allowXwayland, @Nullable Integer backAction,
            @Nullable Boolean tapResummonIme, @Nullable String extraArgs,
            @Nullable String extraEnv) {
        String k = normalizeKey(appKey);
        if (TextUtils.isEmpty(k)) return;

        SharedPreferences.Editor ed = mPrefs.edit();
        if (pointerMode == null) {
            ed.remove(PREFIX_APP_POINTER + k);
        } else {
            ed.putBoolean(PREFIX_APP_POINTER + k, pointerMode);
        }
        if (allowXwayland == null) {
            ed.remove(PREFIX_APP_ALLOW_XWAYLAND + k);
        } else {
            ed.putBoolean(PREFIX_APP_ALLOW_XWAYLAND + k, allowXwayland);
        }
        if (backAction == null) {
            ed.remove(PREFIX_APP_BACK_ACTION + k);
        } else {
            ed.putInt(PREFIX_APP_BACK_ACTION + k, sanitizeBackAction(backAction));
        }
        if (tapResummonIme == null) {
            ed.remove(PREFIX_APP_TAP_RESUMMON_IME + k);
        } else {
            ed.putBoolean(PREFIX_APP_TAP_RESUMMON_IME + k, tapResummonIme);
        }
        if (TextUtils.isEmpty(extraArgs)) {
            ed.remove(PREFIX_APP_EXTRA_ARGS + k);
        } else {
            ed.putString(PREFIX_APP_EXTRA_ARGS + k, extraArgs);
        }
        if (TextUtils.isEmpty(extraEnv)) {
            ed.remove(PREFIX_APP_EXTRA_ENV + k);
        } else {
            ed.putString(PREFIX_APP_EXTRA_ENV + k, extraEnv);
        }
        // Clean up legacy per-app keys if present
        ed.remove("scale_" + k);
        ed.remove(LEGACY_PREFIX_APP_FORCE_X11 + k);
        ed.apply();
    }

    @Nullable
    private Boolean readNullableBool(String key) {
        return mPrefs.contains(key) ? mPrefs.getBoolean(key, false) : null;
    }

    @Nullable
    private Integer readNullableInt(String key) {
        return mPrefs.contains(key) ? mPrefs.getInt(key, BACK_ACTION_NAV_BACK) : null;
    }

    public void recordRecentLaunch(String desktopId, String name, String icon) {
        recordRecentLaunch(desktopId, name, icon, "");
    }

    public void recordRecentLaunch(String desktopId, String name, String icon,
            String startupWmClass) {
        if (TextUtils.isEmpty(desktopId)) return;
        List<String> recents = getRecentDesktopIds();
        recents.remove(desktopId);
        recents.add(0, desktopId);
        while (recents.size() > MAX_RECENTS) {
            recents.remove(recents.size() - 1);
        }
        SharedPreferences.Editor ed = mPrefs.edit();
        ed.putString(KEY_RECENT_APPS, TextUtils.join("\n", recents));
        if (!TextUtils.isEmpty(name)) {
            ed.putString("meta_name_" + desktopId, name);
        }
        if (!TextUtils.isEmpty(icon)) {
            ed.putString("meta_icon_" + desktopId, icon);
        }
        if (!TextUtils.isEmpty(startupWmClass)) {
            ed.putString("meta_wmclass_" + desktopId, startupWmClass);
        }
        ed.apply();
    }

    public List<String> getRecentDesktopIds() {
        String raw = mPrefs.getString(KEY_RECENT_APPS, "");
        List<String> out = new ArrayList<>();
        if (TextUtils.isEmpty(raw)) return out;
        for (String line : raw.split("\n")) {
            if (!TextUtils.isEmpty(line) && !out.contains(line)) {
                out.add(line);
            }
        }
        return out;
    }

    public String getCachedAppName(String desktopId) {
        return mPrefs.getString("meta_name_" + desktopId, desktopId);
    }

    public String getCachedAppIcon(String desktopId) {
        return mPrefs.getString("meta_icon_" + desktopId, "");
    }

    public String getCachedStartupWmClass(String desktopId) {
        return mPrefs.getString("meta_wmclass_" + desktopId, "");
    }
}
