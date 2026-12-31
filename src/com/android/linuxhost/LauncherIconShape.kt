/*
 * Copyright (C) 2026 Mainline Linux Android Bridge Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.linuxhost

import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.drawable.AdaptiveIconDrawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.PathParser
import kotlin.math.abs
import kotlin.math.max

/**
 * Resolves the active Android Launcher adaptive icon mask (`config_icon_mask`)
 * so Linux app icons in the launcher grid match the exact shape on the Home screen.
 */
object LauncherIconShape {
    fun loadSystemIconShape(context: Context): Shape {
        val rawPath = loadSystemMaskPath(context)
        if (rawPath != null && !rawPath.isEmpty) {
            return GenericShape { size, _ ->
                val matrix = Matrix().apply {
                    setScale(size.width / 100f, size.height / 100f)
                }
                val scaled = Path()
                rawPath.transform(matrix, scaled)
                addPath(scaled.asComposePath())
            }
        }
        return CircleShape
    }

    private fun loadSystemMaskPath(context: Context): Path? {
        try {
            val resId = Resources.getSystem().getIdentifier(
                "config_icon_mask", "string", "android"
            )
            if (resId != 0) {
                val pathData = context.resources.getString(resId)
                if (!pathData.isNullOrBlank()) {
                    val parsed = PathParser.createPathFromPathData(pathData)
                    if (!parsed.isEmpty) {
                        return parsed
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return try {
            AdaptiveIconDrawable(null, null).apply {
                setBounds(0, 0, 100, 100)
            }.iconMask
        } catch (_: Throwable) {
            null
        }
    }

    fun isFullBleedOpaque(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 8 || h < 8) return false
        if (abs(w - h) > max(w, h) * 0.1f) return false
        if (!bitmap.hasAlpha()) return true
        val inset = max(1, minOf(w, h) / 16)
        val corners = arrayOf(
            intArrayOf(inset, inset),
            intArrayOf(w - 1 - inset, inset),
            intArrayOf(inset, h - 1 - inset),
            intArrayOf(w - 1 - inset, h - 1 - inset),
        )
        for (pt in corners) {
            if (((bitmap.getPixel(pt[0], pt[1]) ushr 24) and 0xFF) < 240) {
                return false
            }
        }
        return true
    }
}

/**
 * Renders a Linux app icon inside the Android Launcher's adaptive icon shape,
 * matching BaseIconFactory's legacy adaptive wrapper for non-full-bleed icons.
 */
@Composable
fun LauncherAlignedAppIcon(
    bitmap: Bitmap?,
    shape: Shape,
    size: Dp = 60.dp,
    modifier: Modifier = Modifier,
) {
    if (bitmap == null) {
        Box(
            modifier = modifier
                .size(size)
                .clip(shape)
                .background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_linux_app_default),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(size * 0.56f),
            )
        }
        return
    }

    val fullBleed = remember(bitmap) { LauncherIconShape.isFullBleedOpaque(bitmap) }
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }

    if (fullBleed) {
        Box(
            modifier = modifier
                .size(size)
                .clip(shape),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                bitmap = imageBitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    } else {
        Box(
            modifier = modifier
                .size(size)
                .clip(shape)
                .background(Color.White),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                bitmap = imageBitmap,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(size * 0.14f),
            )
        }
    }
}
