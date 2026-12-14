// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package ui.theme

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import ui.isInDarkTheme

internal val LocalAsteriskSurfaceStyle = staticCompositionLocalOf<AsteriskSurfaceStyle> {
    error("No surface style provided")
}

@Composable
internal fun asteriskSurfaceStyle(): AsteriskSurfaceStyle =
    if (LocalView.current.parent is DialogWindowProvider) LocalAsteriskSurfaceStyle.current.opaque
    else LocalAsteriskSurfaceStyle.current

@Composable
internal fun rememberAsteriskSurfaceStyle(glass: Boolean): AsteriskSurfaceStyle {
    val colors = MaterialTheme.colorScheme
    val dark = isInDarkTheme()
    val progress = animateFloatAsState(
        targetValue = if (glass) 1f else 0f,
        animationSpec = if (LocalReduceMotion.current) snap() else tween(200),
        label = "glassEffect",
    )
    return remember(colors, dark) { AsteriskSurfaceStyle(colors, dark, progress) }
}

internal class AsteriskSurfaceStyle(
    private val colors: ColorScheme,
    private val dark: Boolean,
    private val progress: State<Float>? = null,
) {
    val opaque: AsteriskSurfaceStyle = if (progress == null) this else AsteriskSurfaceStyle(colors, dark)
    private val fraction get() = progress?.value ?: 0f
    private val fill = if (dark) colors.surfaceContainerHigh else colors.surfaceContainerLowest
    private val opacity = if (dark) 0.60f else 0.72f

    val rootBackground = background(colors.surface)
    val pageBackground = background(colors.background)

    private fun background(material: Color) = Modifier.drawWithCache {
        val start = if (layoutDirection == LayoutDirection.Ltr) 0f else size.width
        val radius = size.maxDimension * 0.85f
        val primary = Brush.radialGradient(
            listOf(colors.primary.copy(alpha = if (dark) 0.14f else 0.10f), Color.Transparent),
            Offset(start, 0f), radius,
        )
        val tertiary = Brush.radialGradient(
            listOf(colors.tertiary.copy(alpha = if (dark) 0.12f else 0.08f), Color.Transparent),
            Offset(size.width - start, size.height), radius,
        )
        onDrawBehind {
            val alpha = fraction
            drawRect(lerp(material, colors.background, alpha))
            if (alpha > 0f) {
                drawRect(primary, alpha = alpha)
                drawRect(tertiary, alpha = alpha)
            }
        }
    }

    val card get() = lerp(colors.surfaceContainerHigh, fill.copy(alpha = opacity), fraction)
    val nestedCard get() = if (dark) lerp(colors.surfaceContainer, colors.surfaceContainerLowest, fraction) else colors.surfaceContainer
    val cardSelected get() = cardColor(true, colors.surfaceContainerHighest)

    // Keeps the caller's tone so tonal levels, drag states and accented selections survive in glass mode.
    fun cardColor(selected: Boolean, material: Color): Color {
        val target = when {
            selected -> material.copy(alpha = 0.90f)
            !dark && material.chroma <= neutralChromaLimit -> lerp(material, fill, 0.75f).copy(alpha = opacity)
            else -> material.copy(alpha = opacity)
        }
        return lerp(material, target, fraction)
    }

    private val Color.chroma get() = maxOf(red, green, blue) - minOf(red, green, blue)

    private val neutralChromaLimit = listOf(
        colors.surface, colors.surfaceContainerLowest, colors.surfaceContainerLow,
        colors.surfaceContainer, colors.surfaceContainerHigh, colors.surfaceContainerHighest,
    ).maxOf { it.chroma } + 0.03f

    val cardBorder by derivedStateOf {
        if (fraction == 0f) null else BorderStroke(
            1.dp,
            Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = (if (dark) 0.14f else 0.85f) * fraction),
                    if (dark) Color.White.copy(alpha = 0.04f * fraction) else colors.outlineVariant.copy(alpha = 0.45f * fraction),
                ),
            ),
        )
    }
    val chromeContainer get() = lerp(colors.surfaceContainer, colors.surface.copy(alpha = if (dark) 0.82f else 0.88f), fraction)
    val chromeElevation get() = if (fraction == 0f) 6.dp else 0.dp

    fun chromeBorder(selection: Float = 0f): BorderStroke? {
        val alpha = 0.5f * fraction * (1f - selection)
        return if (alpha == 0f) null else BorderStroke(0.5.dp, colors.outlineVariant.copy(alpha = alpha))
    }
}
