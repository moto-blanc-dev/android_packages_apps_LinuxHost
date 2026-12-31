/*
 * Copyright (C) 2026 Mainline Linux Android Bridge Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.linuxhost;

import android.app.WindowConfiguration;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.DisplayInfo;
import android.view.WindowManager;
import android.view.WindowMetrics;

import androidx.annotation.Nullable;

/**
 * Resolves the crisp integer Wayland/XWayland scale factor strictly from the
 * active physical display (never from resized freeform/split/PiP window bounds):
 * - Unfolded inner display (2232x2484, sw850dp): 3.0x (744x828 logical)
 * - Folded outer display (1080x2520, sw411dp): 2.0x (540x1260 logical)
 */
public final class DisplayScaleResolver {
    public static final float INNER_DISPLAY_SCALE = 3.0f;
    public static final float OUTER_DISPLAY_SCALE = 2.0f;
    public static final float DEFAULT_SCALE = OUTER_DISPLAY_SCALE;

    private static final int INNER_MIN_SMALLEST_WIDTH_DP = 600;
    private static final int INNER_MIN_SHORT_SIDE_PX = 1600;

    private DisplayScaleResolver() {}

    public static boolean isLargeDisplay(Context context) {
        if (context == null) return false;
        return isLargeDisplay(context, context.getResources().getConfiguration());
    }

    public static boolean isLargeDisplay(Context context, Configuration config) {
        Boolean large = resolveIsLargeDisplay(context, config);
        return Boolean.TRUE.equals(large);
    }

    public static float resolveScale(Context context) {
        if (context == null) return DEFAULT_SCALE;
        return resolveScale(context, context.getResources().getConfiguration(), DEFAULT_SCALE);
    }

    public static float resolveScale(Context context, Configuration config) {
        return resolveScale(context, config, DEFAULT_SCALE);
    }

    public static float resolveScale(Context context, Configuration config, float fallbackScale) {
        Boolean large = resolveIsLargeDisplay(context, config);
        if (large == null) {
            return fallbackScale > 0f ? fallbackScale : DEFAULT_SCALE;
        }
        return large ? INNER_DISPLAY_SCALE : OUTER_DISPLAY_SCALE;
    }

    @Nullable
    private static Boolean resolveIsLargeDisplay(@Nullable Context context,
            @Nullable Configuration config) {
        final boolean constrainedWindow = isConstrainedWindowingMode(config);
        DisplayInfo displayInfo = null;
        boolean queriedDisplayInfo = false;

        // 1. Primary: Configuration.windowConfiguration.getMaxBounds().
        // Updates atomically on foldable panel switches before DisplayManager refreshes DisplayInfo,
        // and represents the full DisplayArea rather than resized freeform/split task bounds.
        if (config != null) {
            try {
                Rect maxBounds = config.windowConfiguration.getMaxBounds();
                if (maxBounds != null && !maxBounds.isEmpty()) {
                    boolean sandboxed = false;
                    if (constrainedWindow) {
                        Rect bounds = config.windowConfiguration.getBounds();
                        if (bounds != null && !bounds.isEmpty() && maxBounds.equals(bounds)) {
                            if (maxBounds.left != 0 || maxBounds.top != 0) {
                                sandboxed = true;
                            } else {
                                displayInfo = queryDisplayInfo(context);
                                queriedDisplayInfo = true;
                                if (displayInfo != null
                                        && maxBounds.width() < displayInfo.logicalWidth
                                        && maxBounds.height() < displayInfo.logicalHeight) {
                                    sandboxed = true;
                                }
                            }
                        }
                    }
                    if (!sandboxed) {
                        int dpi = config.densityDpi;
                        if (dpi <= 0) {
                            if (!queriedDisplayInfo) {
                                displayInfo = queryDisplayInfo(context);
                                queriedDisplayInfo = true;
                            }
                            if (displayInfo != null) {
                                dpi = displayInfo.logicalDensityDpi;
                            }
                        }
                        return isLargeFromBounds(maxBounds.width(), maxBounds.height(), dpi);
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // 2. Secondary: True logical/physical DisplayInfo directly from DisplayManager.
        // Completely immune to freeform/multi-window bounds and partial/override Configurations.
        if (!queriedDisplayInfo) {
            displayInfo = queryDisplayInfo(context);
        }
        if (displayInfo != null && displayInfo.logicalWidth > 0 && displayInfo.logicalHeight > 0) {
            int dpi = displayInfo.logicalDensityDpi > 0
                    ? displayInfo.logicalDensityDpi
                    : (config != null ? config.densityDpi : 0);
            return isLargeFromBounds(displayInfo.logicalWidth, displayInfo.logicalHeight, dpi);
        }

        // 3. Tertiary: WindowManager.getMaximumWindowMetrics() with density awareness.
        if (context != null) {
            try {
                WindowManager wm = context.getSystemService(WindowManager.class);
                if (wm != null) {
                    WindowMetrics metrics = wm.getMaximumWindowMetrics();
                    Rect maxBounds = metrics.getBounds();
                    if (maxBounds != null && !maxBounds.isEmpty()) {
                        int shortSidePx = Math.min(maxBounds.width(), maxBounds.height());
                        float density = metrics.getDensity();
                        if (density > 0f) {
                            return (shortSidePx / density) >= INNER_MIN_SMALLEST_WIDTH_DP;
                        }
                        int dpi = config != null ? config.densityDpi : 0;
                        return isLargeFromBounds(maxBounds.width(), maxBounds.height(), dpi);
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // 4. Last resort: smallestScreenWidthDp ONLY when NOT in floating/freeform/multi-window
        // mode. In Android freeform mode (TaskFragment.computeConfigResourceOverrides),
        // smallestScreenWidthDp reflects the resized floating window bounds, NOT the display,
        // which would jump scale between 3.0x and 2.0x whenever dragged across 600dp (1575px).
        if (!constrainedWindow
                && config != null
                && config.smallestScreenWidthDp != Configuration.SMALLEST_SCREEN_WIDTH_DP_UNDEFINED
                && config.smallestScreenWidthDp > 0) {
            return config.smallestScreenWidthDp >= INNER_MIN_SMALLEST_WIDTH_DP;
        }

        return null;
    }

    private static boolean isConstrainedWindowingMode(@Nullable Configuration config) {
        if (config == null) return false;
        try {
            int mode = config.windowConfiguration.getWindowingMode();
            return WindowConfiguration.inMultiWindowMode(mode)
                    || WindowConfiguration.isFloating(mode);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isLargeFromBounds(int widthPx, int heightPx, int densityDpi) {
        int shortSidePx = Math.min(widthPx, heightPx);
        if (densityDpi > 0) {
            float shortSideDp = shortSidePx * (float) DisplayMetrics.DENSITY_DEFAULT / densityDpi;
            return shortSideDp >= INNER_MIN_SMALLEST_WIDTH_DP;
        }
        return shortSidePx >= INNER_MIN_SHORT_SIDE_PX;
    }

    @Nullable
    private static DisplayInfo queryDisplayInfo(@Nullable Context context) {
        if (context == null) return null;
        try {
            Display display = context.getDisplayNoVerify();
            if (display == null) {
                DisplayManager dm = context.getSystemService(DisplayManager.class);
                if (dm != null) {
                    display = dm.getDisplay(Display.DEFAULT_DISPLAY);
                }
            }
            if (display != null) {
                DisplayInfo info = new DisplayInfo();
                if (display.getDisplayInfo(info)
                        && info.logicalWidth > 0 && info.logicalHeight > 0) {
                    return info;
                }
                Display.Mode mode = display.getMode();
                if (mode != null && mode.getPhysicalWidth() > 0 && mode.getPhysicalHeight() > 0) {
                    info.logicalWidth = mode.getPhysicalWidth();
                    info.logicalHeight = mode.getPhysicalHeight();
                    return info;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
