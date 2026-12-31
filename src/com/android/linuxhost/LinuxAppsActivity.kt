/*
 * Copyright (C) 2026 Mainline Linux Android Bridge Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.linuxhost

import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Jetpack Compose Material 3 Linux Apps launcher.
 * Clean AOSP / Material 3 searchable app grid with icons aligned to Android Home screen shape
 * and navigation to dedicated LinuxSettingsActivity (no decorative pills, badges, counts, or tech labels).
 */
class LinuxAppsActivity : ComponentActivity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor: ExecutorService = Executors.newFixedThreadPool(3)

    private lateinit var prefs: AppPreferences

    private var isDarkTheme by mutableStateOf(false)
    private var screenWidthDp by mutableIntStateOf(411)
    private var canOpenInWindow by mutableStateOf(false)
    private var isLoading by mutableStateOf(true)
    private var allApps by mutableStateOf<List<SysBridgeClient.LinuxAppInfo>>(emptyList())
    private val iconMap = mutableStateMapOf<String, Bitmap>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        updateFromConfig(resources.configuration)
        applySystemBarsStyle(isDarkTheme)

        LinuxWindowService.ensureStarted(this)
        prefs = AppPreferences(this)

        setContent {
            val context = LocalContext.current
            val dark = isDarkTheme
            val colorScheme = if (dark) {
                dynamicDarkColorScheme(context)
            } else {
                dynamicLightColorScheme(context)
            }
            val iconShape = remember(context) {
                LauncherIconShape.loadSystemIconShape(context)
            }

            DisposableEffect(dark) {
                applySystemBarsStyle(dark)
                onDispose {}
            }

            MaterialTheme(colorScheme = colorScheme) {
                LinuxAppsScreen(
                    apps = allApps,
                    icons = iconMap,
                    isLoading = isLoading,
                    spanCount = computeSpanCount(screenWidthDp),
                    canOpenInWindow = canOpenInWindow,
                    iconShape = iconShape,
                    onRequestIcon = ::requestIconIfNeeded,
                    onLaunchApp = ::onAppClicked,
                    onOpenInWindow = ::onOpenInWindowClicked,
                    onPinApp = ::pinAppShortcut,
                    onOpenGlobalSettings = ::openGlobalSettings,
                    onOpenAppSettings = ::openAppSettings,
                )
            }
        }

        loadApps()
    }

    override fun onResume() {
        super.onResume()
        LinuxWindowService.ensureStarted(this)
        applySystemBarsStyle(isDarkTheme)
        loadApps()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateFromConfig(newConfig)
        applySystemBarsStyle(isDarkTheme)
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun updateFromConfig(config: Configuration) {
        isDarkTheme = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        screenWidthDp = config.screenWidthDp
        canOpenInWindow = DisplayScaleResolver.isLargeDisplay(this, config)
    }

    @Suppress("DEPRECATION")
    private fun applySystemBarsStyle(dark: Boolean) {
        val style = if (dark) {
            SystemBarStyle.dark(Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        }
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        window.isStatusBarContrastEnforced = false
        window.isNavigationBarContrastEnforced = false
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }

    private fun computeSpanCount(widthDp: Int): Int {
        return when {
            widthDp >= 840 -> 6
            widthDp >= 600 -> 5
            widthDp >= 360 -> 4
            else -> 3
        }
    }

    private fun loadApps() {
        if (allApps.isEmpty()) {
            isLoading = true
        }
        executor.execute {
            val apps = SysBridgeClient.listApps(false)
            mainHandler.post {
                allApps = apps
                isLoading = false
            }
        }
    }

    private fun requestIconIfNeeded(app: SysBridgeClient.LinuxAppInfo) {
        if (iconMap.containsKey(app.id)) return
        val cacheKey = if (!TextUtils.isEmpty(app.icon)) {
            "icon:${app.icon}:128"
        } else {
            "app:${app.id}:128"
        }
        val cached = SysBridgeClient.getCachedIcon(cacheKey)
        if (cached != null) {
            iconMap[app.id] = cached
            return
        }
        executor.execute {
            val bmp = SysBridgeClient.fetchAppIcon(app.id, app.icon, 128)
            if (bmp != null) {
                mainHandler.post {
                    iconMap[app.id] = bmp
                }
            }
        }
    }

    private fun onAppClicked(app: SysBridgeClient.LinuxAppInfo) {
        launchLinuxApp(app, launchInFreeformWindow = false)
    }

    private fun onOpenInWindowClicked(app: SysBridgeClient.LinuxAppInfo) {
        launchLinuxApp(app, launchInFreeformWindow = true)
    }

    private fun launchLinuxApp(
        app: SysBridgeClient.LinuxAppInfo,
        launchInFreeformWindow: Boolean,
    ) {
        LinuxWindowService.ensureStarted(this)
        prefs.recordRecentLaunch(app.id, app.name, app.icon, app.startupWmClass)
        val cachedBmp = iconMap[app.id]
        LinuxWindowActivity.launchPendingApp(
            this,
            app.id,
            app.name,
            app.icon,
            app.startupWmClass,
            app.exec,
            cachedBmp,
            launchInFreeformWindow,
        )
        executor.execute { publishDynamicShortcuts() }
    }

    private fun openGlobalSettings() {
        startActivity(LinuxSettingsActivity.createGlobalIntent(this))
    }

    private fun openAppSettings(app: SysBridgeClient.LinuxAppInfo) {
        startActivity(
            LinuxSettingsActivity.createAppIntent(
                this,
                app.id,
                app.name,
                app.startupWmClass,
            )
        )
    }

    private fun pinAppShortcut(app: SysBridgeClient.LinuxAppInfo) {
        val sm = getSystemService(ShortcutManager::class.java)
        if (sm == null || !sm.isRequestPinShortcutSupported) {
            Toast.makeText(this, R.string.pin_not_supported, Toast.LENGTH_SHORT).show()
            return
        }
        executor.execute {
            val bmp = SysBridgeClient.fetchAppIcon(app.id, app.icon, 192)
            val info = buildShortcutInfo(app.id, app.name, app.icon, app.startupWmClass, bmp)
            mainHandler.post { sm.requestPinShortcut(info, null) }
        }
    }

    private fun publishDynamicShortcuts() {
        val sm = getSystemService(ShortcutManager::class.java) ?: return
        val recents = prefs.recentDesktopIds
        val shortcuts = ArrayList<ShortcutInfo>()
        for (desktopId in recents) {
            val name = prefs.getCachedAppName(desktopId)
            val iconName = prefs.getCachedAppIcon(desktopId)
            val wmClass = prefs.getCachedStartupWmClass(desktopId)
            val bmp = SysBridgeClient.fetchAppIcon(desktopId, iconName, 192)
            shortcuts.add(buildShortcutInfo(desktopId, name, iconName, wmClass, bmp))
        }
        try {
            sm.dynamicShortcuts = shortcuts
        } catch (_: Exception) {
        }
    }

    private fun buildShortcutInfo(
        desktopId: String,
        label: String?,
        iconName: String?,
        startupWmClass: String?,
        bmp: Bitmap?,
    ): ShortcutInfo {
        val launchIntent = Intent(ShortcutLaunchActivity.ACTION_LAUNCH_APP).apply {
            setClass(this@LinuxAppsActivity, ShortcutLaunchActivity::class.java)
            putExtra(ShortcutLaunchActivity.EXTRA_APP_ID, desktopId)
            putExtra(ShortcutLaunchActivity.EXTRA_APP_NAME, label)
            putExtra(ShortcutLaunchActivity.EXTRA_APP_ICON, iconName)
            putExtra(ShortcutLaunchActivity.EXTRA_STARTUP_WM_CLASS, startupWmClass)
        }
        val icon = if (bmp != null) {
            Icon.createWithBitmap(bmp)
        } else {
            Icon.createWithResource(this, R.drawable.ic_linux_app_default)
        }
        val safeLabel = if (TextUtils.isEmpty(label)) desktopId else label!!
        return ShortcutInfo.Builder(this, "linux_app_$desktopId")
            .setShortLabel(safeLabel)
            .setLongLabel(safeLabel)
            .setIcon(icon)
            .setIntent(launchIntent)
            .build()
    }
}

@Composable
private fun LinuxAppsScreen(
    apps: List<SysBridgeClient.LinuxAppInfo>,
    icons: Map<String, Bitmap>,
    isLoading: Boolean,
    spanCount: Int,
    canOpenInWindow: Boolean,
    iconShape: Shape,
    onRequestIcon: (SysBridgeClient.LinuxAppInfo) -> Unit,
    onLaunchApp: (SysBridgeClient.LinuxAppInfo) -> Unit,
    onOpenInWindow: (SysBridgeClient.LinuxAppInfo) -> Unit,
    onPinApp: (SysBridgeClient.LinuxAppInfo) -> Unit,
    onOpenGlobalSettings: () -> Unit,
    onOpenAppSettings: (SysBridgeClient.LinuxAppInfo) -> Unit,
) {
    var query by remember { mutableStateOf("") }

    val filteredApps = remember(apps, query) {
        val q = query.trim().lowercase(Locale.getDefault())
        if (q.isEmpty()) {
            apps
        } else {
            apps.filter { app ->
                app.name.lowercase(Locale.getDefault()).contains(q) ||
                    app.id.lowercase(Locale.ROOT).contains(q)
            }
        }
    }

    val topSafePadding = WindowInsets.statusBars
        .union(WindowInsets.captionBar)
        .union(WindowInsets.displayCutout)
        .asPaddingValues()
    val navBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = topSafePadding.calculateTopPadding()),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp, end = 12.dp, top = 12.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onOpenGlobalSettings) {
                    Icon(
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = stringResource(R.string.action_global_settings),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 12.dp)
                    .height(48.dp),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 16.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (query.isEmpty()) {
                            Text(
                                text = stringResource(R.string.search_hint),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (query.isNotEmpty()) {
                        IconButton(
                            onClick = { query = "" },
                            modifier = Modifier.size(40.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.clear_search),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                when {
                    isLoading && apps.isEmpty() -> {
                        CircularProgressIndicator(
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                    filteredApps.isEmpty() -> {
                        Text(
                            text = stringResource(R.string.empty_apps),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(24.dp),
                        )
                    }
                    else -> {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(spanCount),
                            contentPadding = PaddingValues(
                                start = 12.dp,
                                end = 12.dp,
                                top = 4.dp,
                                bottom = navBottomPadding + 24.dp,
                            ),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            items(filteredApps, key = { it.id }) { app ->
                                LaunchedEffect(app.id) {
                                    onRequestIcon(app)
                                }
                                LinuxAppGridItem(
                                    app = app,
                                    icon = icons[app.id],
                                    iconShape = iconShape,
                                    canOpenInWindow = canOpenInWindow,
                                    onClick = { onLaunchApp(app) },
                                    onOpenInWindow = { onOpenInWindow(app) },
                                    onPinToHome = { onPinApp(app) },
                                    onOpenSettings = { onOpenAppSettings(app) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LinuxAppGridItem(
    app: SysBridgeClient.LinuxAppInfo,
    icon: Bitmap?,
    iconShape: Shape,
    canOpenInWindow: Boolean,
    onClick: () -> Unit,
    onOpenInWindow: () -> Unit,
    onPinToHome: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Box {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = { menuExpanded = true },
                )
                .padding(horizontal = 6.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            LauncherAlignedAppIcon(
                bitmap = icon,
                shape = iconShape,
                size = 60.dp,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = app.name,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
        ) {
            if (canOpenInWindow) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.action_open_in_window)) },
                    onClick = {
                        menuExpanded = false
                        onOpenInWindow()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.action_pin_to_home)) },
                onClick = {
                    menuExpanded = false
                    onPinToHome()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.action_app_settings)) },
                onClick = {
                    menuExpanded = false
                    onOpenSettings()
                },
            )
        }
    }
}
