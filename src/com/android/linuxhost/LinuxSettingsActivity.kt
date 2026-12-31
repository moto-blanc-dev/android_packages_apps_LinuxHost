/*
 * Copyright (C) 2026 Mainline Linux Android Bridge Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.linuxhost

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.text.TextUtils
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

/**
 * Dedicated Jetpack Compose Settings Activity for global Linux app settings
 * and optional per-app overrides (inheriting global settings when unset).
 */
class LinuxSettingsActivity : ComponentActivity() {
    companion object {
        const val EXTRA_APP_ID = "com.android.linuxhost.EXTRA_SETTINGS_APP_ID"
        const val EXTRA_APP_NAME = "com.android.linuxhost.EXTRA_SETTINGS_APP_NAME"
        const val EXTRA_STARTUP_WM_CLASS = "com.android.linuxhost.EXTRA_SETTINGS_WM_CLASS"

        @JvmStatic
        fun createGlobalIntent(context: Context): Intent {
            return Intent(context, LinuxSettingsActivity::class.java)
        }

        @JvmStatic
        fun createAppIntent(
            context: Context,
            appId: String,
            appName: String?,
            startupWmClass: String?,
        ): Intent {
            return Intent(context, LinuxSettingsActivity::class.java).apply {
                putExtra(EXTRA_APP_ID, appId)
                if (!TextUtils.isEmpty(appName)) {
                    putExtra(EXTRA_APP_NAME, appName)
                }
                if (!TextUtils.isEmpty(startupWmClass)) {
                    putExtra(EXTRA_STARTUP_WM_CLASS, startupWmClass)
                }
            }
        }
    }

    private lateinit var prefs: AppPreferences
    private var isDarkTheme by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        updateDarkTheme(resources.configuration)
        applySystemBarsStyle(isDarkTheme)
        prefs = AppPreferences(this)

        val appId = intent?.getStringExtra(EXTRA_APP_ID)?.takeIf { it.isNotBlank() }
        val appName = intent?.getStringExtra(EXTRA_APP_NAME)?.takeIf { it.isNotBlank() }
        val startupWmClass = intent?.getStringExtra(EXTRA_STARTUP_WM_CLASS)?.takeIf { it.isNotBlank() }

        setContent {
            val context = LocalContext.current
            val dark = isDarkTheme
            val colorScheme = if (dark) {
                dynamicDarkColorScheme(context)
            } else {
                dynamicLightColorScheme(context)
            }

            DisposableEffect(dark) {
                applySystemBarsStyle(dark)
                onDispose {}
            }

            MaterialTheme(colorScheme = colorScheme) {
                if (appId == null) {
                    GlobalSettingsScreen(
                        prefs = prefs,
                        onNavigateBack = { finish() },
                    )
                } else {
                    PerAppSettingsScreen(
                        appId = appId,
                        appName = appName ?: appId,
                        startupWmClass = startupWmClass,
                        prefs = prefs,
                        onNavigateBack = { finish() },
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        applySystemBarsStyle(isDarkTheme)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateDarkTheme(newConfig)
        applySystemBarsStyle(isDarkTheme)
    }

    private fun updateDarkTheme(config: Configuration) {
        isDarkTheme = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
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
}

@Composable
private fun EnvVarsEditorSection(
    value: String,
    onValueChange: (String) -> Unit,
) {
    val validationError = remember(value) { AppPreferences.validateEnvVars(value) }
    val errorMessage = when (validationError?.code) {
        AppPreferences.ENV_ERR_FORMAT -> stringResource(R.string.error_env_format)
        AppPreferences.ENV_ERR_INVALID_KEY -> stringResource(R.string.error_env_key, validationError.token)
        AppPreferences.ENV_ERR_RESERVED_KEY -> stringResource(R.string.error_env_reserved, validationError.token)
        else -> null
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = stringResource(R.string.setting_env_vars),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            minLines = 3,
            maxLines = 8,
            isError = errorMessage != null,
            shape = RoundedCornerShape(12.dp),
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = FontFamily.Monospace,
            ),
            placeholder = {
                Text(
                    text = stringResource(R.string.hint_env_vars),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                )
            },
            supportingText = if (errorMessage != null) {
                {
                    Text(
                        text = errorMessage,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            } else {
                null
            },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Text,
            ),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GlobalSettingsScreen(
    prefs: AppPreferences,
    onNavigateBack: () -> Unit,
) {
    val initial = remember { prefs.globalSettings }
    var pointerMode by remember { mutableStateOf(initial.pointerMode) }
    var allowXwayland by remember { mutableStateOf(initial.allowXwayland) }
    var backAction by remember { mutableStateOf(initial.backAction) }
    var tapResummonIme by remember { mutableStateOf(initial.tapResummonIme) }
    var extraEnv by remember { mutableStateOf(initial.extraEnv) }

    fun persist() {
        prefs.saveGlobalSettings(pointerMode, allowXwayland, backAction, tapResummonIme, extraEnv)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.action_global_settings),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                        )
                    }
                },
                windowInsets = WindowInsets.statusBars
                    .union(WindowInsets.captionBar)
                    .union(WindowInsets.displayCutout),
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                    navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.setting_touch_input),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = !pointerMode,
                        onClick = {
                            pointerMode = false
                            persist()
                        },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                        icon = {},
                    ) {
                        Text(
                            text = stringResource(R.string.mode_touch),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    SegmentedButton(
                        selected = pointerMode,
                        onClick = {
                            pointerMode = true
                            persist()
                        },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                        icon = {},
                    ) {
                        Text(
                            text = stringResource(R.string.mode_pointer),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.setting_back_key),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = backAction == AppPreferences.BACK_ACTION_NAV_BACK,
                        onClick = {
                            backAction = AppPreferences.BACK_ACTION_NAV_BACK
                            persist()
                        },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 3),
                        icon = {},
                    ) {
                        Text(
                            text = stringResource(R.string.back_action_nav_back),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    SegmentedButton(
                        selected = backAction == AppPreferences.BACK_ACTION_ESC,
                        onClick = {
                            backAction = AppPreferences.BACK_ACTION_ESC
                            persist()
                        },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 3),
                        icon = {},
                    ) {
                        Text(
                            text = stringResource(R.string.back_action_esc),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    SegmentedButton(
                        selected = backAction == AppPreferences.BACK_ACTION_ALT_LEFT,
                        onClick = {
                            backAction = AppPreferences.BACK_ACTION_ALT_LEFT
                            persist()
                        },
                        shape = SegmentedButtonDefaults.itemShape(index = 2, count = 3),
                        icon = {},
                    ) {
                        Text(
                            text = stringResource(R.string.back_action_alt_left),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.setting_tap_reopen_keyboard),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = tapResummonIme,
                    onCheckedChange = {
                        tapResummonIme = it
                        persist()
                    },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.setting_allow_xwayland),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = allowXwayland,
                    onCheckedChange = {
                        allowXwayland = it
                        persist()
                    },
                )
            }

            EnvVarsEditorSection(
                value = extraEnv,
                onValueChange = {
                    extraEnv = it
                    persist()
                },
            )

            Spacer(Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PerAppSettingsScreen(
    appId: String,
    appName: String,
    startupWmClass: String?,
    prefs: AppPreferences,
    onNavigateBack: () -> Unit,
) {
    val initial = remember(appId) { prefs.getAppOverrides(appId) }
    var pointerChoice by remember(appId) { mutableStateOf(initial.pointerMode) }
    var allowXwaylandChoice by remember(appId) { mutableStateOf(initial.allowXwayland) }
    var backChoice by remember(appId) { mutableStateOf(initial.backAction) }
    var tapResummonChoice by remember(appId) { mutableStateOf(initial.tapResummonIme) }
    var extraArgs by remember(appId) { mutableStateOf(initial.extraArgs) }
    var extraEnv by remember(appId) { mutableStateOf(initial.extraEnv) }

    fun persist() {
        prefs.saveAppOverrides(
            appId,
            pointerChoice,
            allowXwaylandChoice,
            backChoice,
            tapResummonChoice,
            extraArgs,
            extraEnv,
        )
        if (!startupWmClass.isNullOrBlank()) {
            prefs.saveAppOverrides(
                startupWmClass,
                pointerChoice,
                allowXwaylandChoice,
                backChoice,
                tapResummonChoice,
                extraArgs,
                extraEnv,
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = appName,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                        )
                    }
                },
                windowInsets = WindowInsets.statusBars
                    .union(WindowInsets.captionBar)
                    .union(WindowInsets.displayCutout),
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                    navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.setting_touch_input),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = pointerChoice == null,
                        onClick = {
                            pointerChoice = null
                            persist()
                        },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 3),
                        icon = {},
                    ) {
                        Text(
                            text = stringResource(R.string.mode_follow_global),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    SegmentedButton(
                        selected = pointerChoice == false,
                        onClick = {
                            pointerChoice = false
                            persist()
                        },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 3),
                        icon = {},
                    ) {
                        Text(
                            text = stringResource(R.string.mode_touch),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    SegmentedButton(
                        selected = pointerChoice == true,
                        onClick = {
                            pointerChoice = true
                            persist()
                        },
                        shape = SegmentedButtonDefaults.itemShape(index = 2, count = 3),
                        icon = {},
                    ) {
                        Text(
                            text = stringResource(R.string.mode_pointer),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.setting_back_key),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = backChoice == null,
                        onClick = {
                            backChoice = null
                            persist()
                        },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 4),
                        icon = {},
                    ) {
                        Text(
                            text = stringResource(R.string.mode_follow_global),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    SegmentedButton(
                        selected = backChoice == AppPreferences.BACK_ACTION_NAV_BACK,
                        onClick = {
                            backChoice = AppPreferences.BACK_ACTION_NAV_BACK
                            persist()
                        },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 4),
                        icon = {},
                    ) {
                        Text(
                            text = stringResource(R.string.back_action_nav_back),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    SegmentedButton(
                        selected = backChoice == AppPreferences.BACK_ACTION_ESC,
                        onClick = {
                            backChoice = AppPreferences.BACK_ACTION_ESC
                            persist()
                        },
                        shape = SegmentedButtonDefaults.itemShape(index = 2, count = 4),
                        icon = {},
                    ) {
                        Text(
                            text = stringResource(R.string.back_action_esc),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    SegmentedButton(
                        selected = backChoice == AppPreferences.BACK_ACTION_ALT_LEFT,
                        onClick = {
                            backChoice = AppPreferences.BACK_ACTION_ALT_LEFT
                            persist()
                        },
                        shape = SegmentedButtonDefaults.itemShape(index = 3, count = 4),
                        icon = {},
                    ) {
                        Text(
                            text = stringResource(R.string.back_action_alt_left),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.setting_tap_reopen_keyboard),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = tapResummonChoice == null,
                        onClick = {
                            tapResummonChoice = null
                            persist()
                        },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 3),
                        icon = {},
                    ) {
                        Text(
                            text = stringResource(R.string.mode_follow_global),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    SegmentedButton(
                        selected = tapResummonChoice == false,
                        onClick = {
                            tapResummonChoice = false
                            persist()
                        },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 3),
                        icon = {},
                    ) {
                        Text(
                            text = stringResource(R.string.option_off),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    SegmentedButton(
                        selected = tapResummonChoice == true,
                        onClick = {
                            tapResummonChoice = true
                            persist()
                        },
                        shape = SegmentedButtonDefaults.itemShape(index = 2, count = 3),
                        icon = {},
                    ) {
                        Text(
                            text = stringResource(R.string.option_on),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.setting_allow_xwayland),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = allowXwaylandChoice == null,
                        onClick = {
                            allowXwaylandChoice = null
                            persist()
                        },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 3),
                        icon = {},
                    ) {
                        Text(
                            text = stringResource(R.string.mode_follow_global),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    SegmentedButton(
                        selected = allowXwaylandChoice == false,
                        onClick = {
                            allowXwaylandChoice = false
                            persist()
                        },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 3),
                        icon = {},
                    ) {
                        Text(
                            text = stringResource(R.string.option_off),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    SegmentedButton(
                        selected = allowXwaylandChoice == true,
                        onClick = {
                            allowXwaylandChoice = true
                            persist()
                        },
                        shape = SegmentedButtonDefaults.itemShape(index = 2, count = 3),
                        icon = {},
                    ) {
                        Text(
                            text = stringResource(R.string.option_on),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.setting_launch_args),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                OutlinedTextField(
                    value = extraArgs,
                    onValueChange = {
                        extraArgs = it
                        persist()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 1,
                    maxLines = 4,
                    shape = RoundedCornerShape(12.dp),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                    placeholder = {
                        Text(
                            text = stringResource(R.string.hint_launch_args),
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                        )
                    },
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Text,
                    ),
                )
            }

            EnvVarsEditorSection(
                value = extraEnv,
                onValueChange = {
                    extraEnv = it
                    persist()
                },
            )

            Spacer(Modifier.height(16.dp))
        }
    }
}
