/*
 * Copyright (C) 2026 Mainline Linux Android Bridge Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.linuxhost;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.text.TextUtils;
import android.util.Base64;
import android.util.Log;
import android.util.LruCache;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Client for /run/robot-bridge/sys.sock NDJSON RPCs:
 * apps_list, app_icon, apps_launch, apps_launch_cmd, linux_wm_status.
 */
public final class SysBridgeClient {
    private static final String TAG = "SysBridgeClient";
    private static final String SYS_SOCK = "/run/robot-bridge/sys.sock";
    private static final int TIMEOUT_MS = 4000;

    private static final AtomicInteger sNextRpcId = new AtomicInteger(1);

    private static volatile List<LinuxAppInfo> sCachedCatalog = new ArrayList<>();

    private static final LruCache<String, Bitmap> sIconCache = new LruCache<String, Bitmap>(128) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return 1;
        }
    };

    public static final class LinuxAppInfo {
        public final String id;
        public final String name;
        public final String comment;
        public final String icon;
        public final String categories;
        public final String startupWmClass;
        public final boolean terminal;
        public final String exec;

        public LinuxAppInfo(String id, String name, String comment, String icon,
                String categories, String startupWmClass, boolean terminal, String exec) {
            this.id = id;
            this.name = name;
            this.comment = comment;
            this.icon = icon;
            this.categories = categories;
            this.startupWmClass = startupWmClass;
            this.terminal = terminal;
            this.exec = exec;
        }
    }

    public static final class LaunchResult {
        public final boolean ok;
        public final int pid;
        public final String error;

        public LaunchResult(boolean ok, int pid, String error) {
            this.ok = ok;
            this.pid = pid;
            this.error = error;
        }
    }

    private SysBridgeClient() {}

    public static JSONObject rpc(JSONObject req) {
        LocalSocket sock = new LocalSocket(LocalSocket.SOCKET_STREAM);
        try {
            req.put("id", sNextRpcId.getAndIncrement());
            sock.connect(new LocalSocketAddress(SYS_SOCK, LocalSocketAddress.Namespace.FILESYSTEM));
            sock.setSoTimeout(TIMEOUT_MS);
            OutputStream os = sock.getOutputStream();
            os.write((req.toString() + "\n").getBytes(StandardCharsets.UTF_8));
            os.flush();

            BufferedReader br = new BufferedReader(
                    new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8), 65536);
            String line = br.readLine();
            if (!TextUtils.isEmpty(line)) {
                return new JSONObject(line);
            }
        } catch (Exception e) {
            Log.w(TAG, "sys.sock RPC failed (" + req.optString("cmd") + "): " + e.getMessage());
        } finally {
            try {
                sock.close();
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    public static List<LinuxAppInfo> listApps(boolean includeTerminal) {
        List<LinuxAppInfo> result = new ArrayList<>();
        String localeTag = Locale.getDefault().toString();
        int offset = 0;
        final int pageLimit = 200;

        for (int page = 0; page < 20; page++) {
            try {
                JSONObject req = new JSONObject();
                req.put("cmd", "apps_list");
                req.put("includeTerminal", includeTerminal);
                if (!TextUtils.isEmpty(localeTag)) {
                    req.put("locale", localeTag);
                }
                req.put("offset", offset);
                req.put("limit", pageLimit);

                JSONObject resp = rpc(req);
                if (resp == null || !resp.optBoolean("ok", false)) {
                    break;
                }
                JSONArray arr = resp.optJSONArray("apps");
                if (arr == null || arr.length() == 0) {
                    break;
                }
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject item = arr.optJSONObject(i);
                    if (item == null) continue;
                    String id = item.optString("id", "");
                    String name = item.optString("name", id);
                    if (TextUtils.isEmpty(id)) continue;
                    result.add(new LinuxAppInfo(
                            id,
                            TextUtils.isEmpty(name) ? id : name,
                            item.optString("comment", ""),
                            item.optString("icon", ""),
                            item.optString("categories", ""),
                            item.optString("startupWmClass", ""),
                            item.optBoolean("terminal", false),
                            item.optString("exec", "")
                    ));
                }
                if (!resp.optBoolean("hasMore", false)) {
                    break;
                }
                offset += arr.length();
            } catch (Exception e) {
                Log.w(TAG, "listApps error", e);
                break;
            }
        }
        if (!result.isEmpty()) {
            sCachedCatalog = new ArrayList<>(result);
        }
        return result;
    }

    public static LinuxAppInfo findAppByIdentifier(String identifier) {
        if (TextUtils.isEmpty(identifier)) return null;
        List<LinuxAppInfo> catalog = sCachedCatalog;
        if (catalog == null || catalog.isEmpty()) return null;

        String needle = normalizeAppToken(identifier);
        String needleTail = tailAfterDot(needle);

        // Pass 1: exact id stem or StartupWMClass
        for (LinuxAppInfo app : catalog) {
            String idStem = normalizeAppToken(app.id);
            String wmClass = normalizeAppToken(app.startupWmClass);
            if (needle.equals(idStem) || (!wmClass.isEmpty() && needle.equals(wmClass))) {
                return app;
            }
        }
        // Pass 2: reverse-DNS tail or exec basename match
        for (LinuxAppInfo app : catalog) {
            String idTail = tailAfterDot(normalizeAppToken(app.id));
            String wmTail = tailAfterDot(normalizeAppToken(app.startupWmClass));
            String execBase = extractExecBasename(app.exec);
            if ((!idTail.isEmpty() && (needle.equals(idTail) || needleTail.equals(idTail)))
                    || (!wmTail.isEmpty() && (needle.equals(wmTail) || needleTail.equals(wmTail)))
                    || (!execBase.isEmpty()
                            && (needle.equals(execBase) || needleTail.equals(execBase)))) {
                return app;
            }
        }
        return null;
    }

    public static String normalizeAppToken(String raw) {
        if (TextUtils.isEmpty(raw)) return "";
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.endsWith(".desktop")) {
            s = s.substring(0, s.length() - ".desktop".length());
        }
        return s;
    }

    public static String tailAfterDot(String token) {
        if (TextUtils.isEmpty(token)) return "";
        int dot = token.lastIndexOf('.');
        return (dot >= 0 && dot + 1 < token.length()) ? token.substring(dot + 1) : token;
    }

    public static String extractExecBasename(String exec) {
        if (TextUtils.isEmpty(exec)) return "";
        String trimmed = exec.trim();
        if (trimmed.isEmpty()) return "";
        int sp = 0;
        while (sp < trimmed.length() && !Character.isWhitespace(trimmed.charAt(sp))) {
            sp++;
        }
        String first = trimmed.substring(0, sp).replace("\"", "").replace("'", "");
        int slash = first.lastIndexOf('/');
        String base = slash >= 0 ? first.substring(slash + 1) : first;
        return base.toLowerCase(Locale.ROOT);
    }

    public static Bitmap getCachedIcon(String key) {
        if (TextUtils.isEmpty(key)) return null;
        return sIconCache.get(key);
    }

    public static void putCachedIcon(String key, Bitmap bmp) {
        if (!TextUtils.isEmpty(key) && bmp != null) {
            sIconCache.put(key, bmp);
        }
    }

    public static Bitmap decodeBase64Png(String b64) {
        if (TextUtils.isEmpty(b64)) return null;
        try {
            byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
            if (bytes == null || bytes.length == 0) return null;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        } catch (Exception e) {
            Log.w(TAG, "Failed to decode base64 icon", e);
            return null;
        }
    }

    /**
     * Fetches and caches a decoded PNG icon via sys.sock `app_icon`.
     * Accepts either freedesktop icon name (`iconName`) or desktop/WM class (`appId`).
     */
    public static Bitmap fetchAppIcon(String appId, String iconName, int sizePx) {
        String cacheKey = !TextUtils.isEmpty(iconName) ? ("icon:" + iconName + ":" + sizePx)
                : (!TextUtils.isEmpty(appId) ? ("app:" + appId + ":" + sizePx) : "");
        if (TextUtils.isEmpty(cacheKey)) return null;

        Bitmap cached = sIconCache.get(cacheKey);
        if (cached != null) return cached;

        try {
            JSONObject req = new JSONObject();
            req.put("cmd", "app_icon");
            if (!TextUtils.isEmpty(iconName)) {
                req.put("icon", iconName);
            }
            if (!TextUtils.isEmpty(appId)) {
                req.put("appId", appId);
            }
            req.put("size", Math.max(16, Math.min(512, sizePx)));

            JSONObject resp = rpc(req);
            if (resp != null && resp.optBoolean("ok", false)) {
                String fmt = resp.optString("format", "");
                String data = resp.optString("data", "");
                if (!"svg".equalsIgnoreCase(fmt) && !TextUtils.isEmpty(data)) {
                    Bitmap bmp = decodeBase64Png(data);
                    if (bmp != null) {
                        sIconCache.put(cacheKey, bmp);
                        if (!TextUtils.isEmpty(appId)) {
                            sIconCache.put("app:" + appId + ":" + sizePx, bmp);
                        }
                        return bmp;
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "fetchAppIcon failed for " + cacheKey, e);
        }
        return null;
    }

    public static LaunchResult launchApp(String appId, boolean allowXwayland, float scale) {
        return launchApp(appId, allowXwayland, scale, null, null);
    }

    public static LaunchResult launchApp(String appId, boolean allowXwayland, float scale,
            @Nullable List<String> extraArgs, @Nullable Map<String, String> extraEnv) {
        try {
            JSONObject req = new JSONObject();
            req.put("cmd", "apps_launch");
            req.put("appId", appId);
            req.put("allowXwayland", allowXwayland);
            if (scale > 0.0f) {
                req.put("scale", (double) scale);
            }
            if (extraArgs != null && !extraArgs.isEmpty()) {
                JSONArray arr = new JSONArray();
                for (String a : extraArgs) {
                    if (a != null) arr.put(a);
                }
                if (arr.length() > 0) {
                    req.put("args", arr);
                }
            }
            if (extraEnv != null && !extraEnv.isEmpty()) {
                JSONObject envObj = new JSONObject();
                for (Map.Entry<String, String> entry : extraEnv.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        envObj.put(entry.getKey(), entry.getValue());
                    }
                }
                if (envObj.length() > 0) {
                    req.put("extraEnv", envObj);
                }
            }
            JSONObject resp = rpc(req);
            if (resp == null) {
                return new LaunchResult(false, -1, "bridge_unreachable");
            }
            boolean ok = resp.optBoolean("ok", false);
            return new LaunchResult(ok, resp.optInt("pid", -1), resp.optString("error", ""));
        } catch (Exception e) {
            return new LaunchResult(false, -1, e.getMessage());
        }
    }

    public static LaunchResult launchCommand(String command, List<String> args,
            boolean allowXwayland, float scale, boolean terminal) {
        return launchCommand(command, args, allowXwayland, scale, terminal, null);
    }

    public static LaunchResult launchCommand(String command, List<String> args,
            boolean allowXwayland, float scale, boolean terminal,
            @Nullable Map<String, String> extraEnv) {
        try {
            JSONObject req = new JSONObject();
            req.put("cmd", "apps_launch_cmd");
            req.put("command", command);
            if (args != null && !args.isEmpty()) {
                JSONArray arr = new JSONArray();
                for (String a : args) arr.put(a);
                req.put("args", arr);
            }
            req.put("allowXwayland", allowXwayland);
            if (scale > 0.0f) {
                req.put("scale", (double) scale);
            }
            req.put("terminal", terminal);
            if (extraEnv != null && !extraEnv.isEmpty()) {
                JSONObject envObj = new JSONObject();
                for (Map.Entry<String, String> entry : extraEnv.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        envObj.put(entry.getKey(), entry.getValue());
                    }
                }
                if (envObj.length() > 0) {
                    req.put("extraEnv", envObj);
                }
            }
            JSONObject resp = rpc(req);
            if (resp == null) {
                return new LaunchResult(false, -1, "bridge_unreachable");
            }
            boolean ok = resp.optBoolean("ok", false);
            return new LaunchResult(ok, resp.optInt("pid", -1), resp.optString("error", ""));
        } catch (Exception e) {
            return new LaunchResult(false, -1, e.getMessage());
        }
    }

    public static JSONObject getLinuxWmStatus() {
        try {
            JSONObject req = new JSONObject();
            req.put("cmd", "linux_wm_status");
            return rpc(req);
        } catch (Exception e) {
            return null;
        }
    }
}
