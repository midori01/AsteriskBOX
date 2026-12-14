// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.FabPosition
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import ui.DialogSystemBarAppearance
import ui.theme.AsteriskMotion
import ui.theme.asteriskSurfaceStyle

internal val LocalTopBarContent = compositionLocalOf { false }
private val LocalTopBarOverlaps = compositionLocalOf<MutableList<() -> Boolean>?> { null }

@Composable
internal fun TrackTopBarScroll(overlapped: () -> Boolean) {
    val overlaps = LocalTopBarOverlaps.current ?: return
    DisposableEffect(overlaps, overlapped) {
        overlaps.add(overlapped)
        onDispose { overlaps.remove(overlapped) }
    }
}

@Composable
internal fun AsteriskScaffold(
    modifier: Modifier = Modifier,
    topBar: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    floatingActionButtonPosition: FabPosition = FabPosition.End,
    containerColor: Color = if (LocalView.current.parent is DialogWindowProvider) {
        MaterialTheme.colorScheme.background
    } else Color.Transparent,
    contentColor: Color = contentColorFor(MaterialTheme.colorScheme.background),
    contentWindowInsets: WindowInsets = ScaffoldDefaults.contentWindowInsets,
    content: @Composable (PaddingValues) -> Unit,
) {
    DialogSystemBarAppearance()
    val overlaps = remember { mutableStateListOf<() -> Boolean>() }
    Scaffold(
        modifier = modifier,
        topBar = {
            val style = asteriskSurfaceStyle()
            Box(Modifier.fillMaxWidth().drawBehind {
                if (overlaps.isEmpty() || overlaps.any { it() }) {
                    drawRect(style.chromeContainer)
                }
            }) {
                CompositionLocalProvider(LocalTopBarContent provides true) {
                    topBar()
                }
            }
        },
        bottomBar = bottomBar,
        snackbarHost = snackbarHost,
        floatingActionButton = floatingActionButton,
        floatingActionButtonPosition = floatingActionButtonPosition,
        containerColor = containerColor,
        contentColor = contentColor,
        contentWindowInsets = contentWindowInsets,
    ) { padding ->
        Box(Modifier.fillMaxSize()) {
            CompositionLocalProvider(LocalTopBarOverlaps provides overlaps) {
                content(padding)
            }
        }
    }
}

@Composable
internal fun AsteriskTopAppBar(
    title: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    scrollBehavior: TopAppBarScrollBehavior? = null,
    centerTitle: Boolean = false,
) {
    val colors = TopAppBarDefaults.topAppBarColors(
        containerColor = Color.Transparent,
        scrolledContainerColor = Color.Transparent,
    )
    if (centerTitle) {
        CenterAlignedTopAppBar(
            title = title,
            modifier = modifier,
            navigationIcon = navigationIcon,
            actions = actions,
            scrollBehavior = scrollBehavior,
            colors = colors,
        )
    } else {
        TopAppBar(
            title = title,
            modifier = modifier,
            navigationIcon = navigationIcon,
            actions = actions,
            scrollBehavior = scrollBehavior,
            colors = colors,
        )
    }
}

@Composable
internal fun Modifier.floatingChrome(shape: Shape = CircleShape): Modifier {
    val style = asteriskSurfaceStyle()
    val fill = shadow(style.chromeElevation, shape).clip(shape).background(style.chromeContainer)
    return style.chromeBorder()?.let { fill.border(it, shape) } ?: fill
}

/** Apply behind action content so its icon and progress remain sharp. */
@Composable
internal fun Modifier.floatingActionChrome(
    selected: Boolean,
    shape: Shape = CircleShape,
    selectedContainerColor: Color? = null,
): Modifier {
    val style = asteriskSurfaceStyle()
    val selection by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = AsteriskMotion.effects(),
        label = "floating-action-container-color",
    )
    val containerColor = lerp(style.chromeContainer, selectedContainerColor ?: MaterialTheme.colorScheme.primary, selection)
    val fill = shadow(style.chromeElevation, shape).clip(shape).background(containerColor)
    return style.chromeBorder(selection)?.let { fill.border(it, shape) } ?: fill
}

@Composable
internal fun floatingActionContentColor(
    selected: Boolean,
    selectedContentColor: Color? = null,
): Color {
    val color by animateColorAsState(
        targetValue = if (selected) (selectedContentColor ?: MaterialTheme.colorScheme.onPrimary) else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = AsteriskMotion.effects(),
        label = "floating-action-content-color",
    )
    return color
}

@Composable
private fun floatingNavigationContentColor(selected: Boolean): Color {
    val color by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = AsteriskMotion.fastEffects(),
        label = "navigation-item-color",
    )
    return color
}

@Composable
internal fun AsteriskFloatingNavigationAction(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selectedContainerColor: Color? = null,
    selectedContentColor: Color? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val contentColor = floatingActionContentColor(selected, selectedContentColor)
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .size(64.dp)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.matchParentSize().floatingActionChrome(selected, selectedContainerColor = selectedContainerColor),
        )
        Box(
            Modifier
                .matchParentSize()
                .clip(CircleShape)
                .asteriskNavigationSelection(selected)
                .indication(interactionSource, ripple()),
        )
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center, content = content)
        }
    }
}

@Composable
internal fun AsteriskFloatingNavigationBar(
    modifier: Modifier = Modifier,
    trailingAction: (@Composable () -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                Box(Modifier.matchParentSize().floatingChrome())
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(6.dp)
                        .selectableGroup(),
                    verticalAlignment = Alignment.CenterVertically,
                    content = content,
                )
            }
            trailingAction?.invoke()
        }
    }
}

@Composable
internal fun RowScope.AsteriskFloatingNavigationItem(
    selected: Boolean,
    onClick: () -> Unit,
    icon: ImageVector,
    label: String,
) {
    val contentColor = floatingNavigationContentColor(selected)
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .weight(1f)
            .asteriskNavigationSelection(selected)
            .selectable(
                selected = selected,
                role = Role.Tab,
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            ),
    ) {
        // Clip only the pressed feedback; large labels must not be cut by the pill curve.
        Box(
            Modifier
                .matchParentSize()
                .clip(CircleShape)
                .indication(interactionSource, ripple()),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = contentColor,
            )
            Text(
                text = label,
                color = contentColor,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

internal val TopBarBottomSpacing = 4.dp
