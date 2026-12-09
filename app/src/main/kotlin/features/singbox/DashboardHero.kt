// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.singbox

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.HomeServiceControl
import app.LocalAppServices
import app.R
import app.modes.RunModeEbpf
import app.modes.RunModeTun
import engine.singbox.normalizedEbpfLocalDataPlane
import features.home.HomeCompactValue
import features.home.HomeMonitoringOverviewState
import features.home.HomeProxyCountryFlow
import features.home.HomeServiceOperation
import features.home.HomeSparklineMinScale
import features.home.HomeSystemVpnMode
import features.home.HomeUnavailableValue
import features.home.HomeUptimeParts
import features.home.homeServiceUptimeParts
import features.home.nextHomeSparklineScale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import ui.icons.AsteriskIcons as Icons
import ui.isInDarkTheme
import ui.theme.AsteriskMotion
import ui.theme.LocalReduceMotion
import ui.theme.AsteriskShapeTokens
import utils.toReadableBytes
import java.util.Locale
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.milliseconds

@Composable
internal fun HomeHeroBackground(
    running: Boolean,
    systemVpnMode: HomeSystemVpnMode = HomeSystemVpnMode.None,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val darkTheme = isInDarkTheme()

    val reduceMotion = LocalReduceMotion.current
    val stoppedFraction by animateFloatAsState(
        targetValue = if (running) 0f else 1f,
        animationSpec = if (reduceMotion) snap() else tween(HeroStateTransitionMillis, easing = FastOutSlowInEasing),
        label = "heroStoppedFraction",
    )
    val vpnTintColor by animateColorAsState(
        targetValue = when {
            !running || systemVpnMode == HomeSystemVpnMode.None -> Color.Transparent
            systemVpnMode == HomeSystemVpnMode.EndpointBypass ->
                if (!darkTheme) Color(0xFF0E9F8E) else Color(0xFF14B8A6)
            systemVpnMode == HomeSystemVpnMode.VpnExit ->
                if (!darkTheme) Color(0xFF2563EB) else Color(0xFF3B82F6)
            else ->
                if (!darkTheme) Color(0xFF7C3AED) else Color(0xFF8B5CF6)
        },
        animationSpec = if (reduceMotion) snap() else tween(HeroStateTransitionMillis, easing = FastOutSlowInEasing),
        label = "heroVpnTintColor",
    )

    Spacer(
        modifier = modifier.drawWithCache {
            val width = size.width
            val height = size.height

            // Stay within the primary hue: mixing in tertiary (often a distant hue such as green next to purple)
            // turns the gradient muddy grey. The text-bearing top stays around tone 40-50 (light) / 30 (dark).
            val rawStops = if (!darkTheme) {
                arrayOf(
                    colorScheme.primary,
                    lerp(colorScheme.primary, colorScheme.inversePrimary, 0.25f),
                    lerp(colorScheme.primaryContainer, colorScheme.surfaceContainerLow, 0.35f),
                    colorScheme.surfaceContainerLow,
                )
            } else {
                arrayOf(
                    colorScheme.primaryContainer,
                    lerp(colorScheme.primaryContainer, colorScheme.primary, 0.12f),
                    lerp(colorScheme.primaryContainer, colorScheme.surfaceContainer, 0.6f),
                    colorScheme.surface,
                )
            }

            fun applyVpnAtmosphere(base: Color, strength: Float): Color {
                val alpha = vpnTintColor.alpha
                if (alpha <= 0.001f) return base
                val opaqueTint = vpnTintColor.copy(alpha = 1f)
                return lerp(base, opaqueTint, strength * alpha)
            }

            val c0 = desaturate(applyVpnAtmosphere(rawStops[0], if (darkTheme) 0.24f else 0.22f), stoppedFraction)
            val c1 = desaturate(applyVpnAtmosphere(rawStops[1], if (darkTheme) 0.18f else 0.16f), stoppedFraction)
            val c2 = desaturate(applyVpnAtmosphere(rawStops[2], 0.08f), stoppedFraction)
            val c3 = desaturate(rawStops[3], stoppedFraction)

            val verticalBrush = Brush.verticalGradient(
                0.00f to c0,
                0.38f to c1,
                0.70f to c2,
                1.00f to c3,
                startY = 0f,
                endY = height,
            )

            val rawHighlight = if (!darkTheme) {
                colorScheme.inversePrimary.copy(alpha = 0.30f)
            } else {
                colorScheme.primary.copy(alpha = 0.16f)
            }
            val tintedHighlight = applyVpnAtmosphere(rawHighlight.copy(alpha = 1f), 0.28f)
                .copy(alpha = rawHighlight.alpha)
            val highlightColor = desaturate(tintedHighlight, stoppedFraction)
            val radialCenter = Offset(width * 0.84f, height * 0.09f)
            val radialRadius = (width * 0.90f).coerceAtLeast(1f)
            val radialBrush = Brush.radialGradient(
                colors = listOf(highlightColor, Color.Transparent),
                center = radialCenter,
                radius = radialRadius,
            )

            // Secondary organic aurora light pool sweeping behind the mid-hero for atmospheric depth.
            val rawAurora = if (!darkTheme) {
                lerp(colorScheme.primary, colorScheme.inversePrimary, 0.55f).copy(alpha = 0.24f)
            } else {
                lerp(colorScheme.primary, colorScheme.inversePrimary, 0.25f).copy(alpha = 0.17f)
            }
            val tintedAurora = applyVpnAtmosphere(rawAurora.copy(alpha = 1f), 0.30f)
                .copy(alpha = rawAurora.alpha)
            val auroraColor = desaturate(tintedAurora, stoppedFraction)
            val auroraCenter = Offset(width * 0.88f, height * 0.40f)
            val auroraRadius = (width * 0.88f).coerceAtLeast(1f)
            val auroraBrush = Brush.radialGradient(
                colors = listOf(auroraColor, auroraColor.copy(alpha = auroraColor.alpha * 0.35f), Color.Transparent),
                center = auroraCenter,
                radius = auroraRadius,
            )

            val vignetteBrush = if (darkTheme) {
                Brush.radialGradient(
                    colors = listOf(Color.Black.copy(alpha = 0.24f), Color.Transparent),
                    center = Offset(width * 0.08f, height * 0.04f),
                    radius = (width * 0.72f).coerceAtLeast(1f),
                )
            } else {
                null
            }

            onDrawBehind {
                drawRect(brush = verticalBrush)
                drawRect(brush = radialBrush)
                drawRect(brush = auroraBrush)
                if (vignetteBrush != null) drawRect(brush = vignetteBrush)
            }
        },
    )
}

private fun grayOf(c: Color): Color {
    val lum = 0.2126f * c.red + 0.7152f * c.green + 0.0722f * c.blue
    return Color(red = lum, green = lum, blue = lum, alpha = c.alpha)
}

private fun desaturate(c: Color, fraction: Float): Color {
    return lerp(c, grayOf(c), fraction * 0.85f)
}

internal data class HomeRadarFlowLocations(
    val proxyFlows: List<HomeProxyCountryFlow>,
    val exitLatitude: Double?,
    val exitLongitude: Double?,
)

@Composable
internal fun HomePowerHero(
    running: Boolean,
    serviceControl: HomeServiceControl,
    availableHeight: Dp,
    modifier: Modifier = Modifier,
    isWidePane: Boolean = false,
    throughputBytesPerSec: () -> Long,
    activeConnectionCount: () -> Int,
    flowLocations: () -> HomeRadarFlowLocations,
    systemVpnMode: HomeSystemVpnMode = HomeSystemVpnMode.None,
    selectedMode: Int = 0,
    modeOptions: List<HomeModeOption> = emptyList(),
    modeSwitchEnabled: Boolean = false,
    onSelectMode: (Int) -> Unit = {},
    onOpenFailure: () -> Unit,
    radarVisible: Boolean,
    onCapsuleWidth: (Float) -> Unit,
    onClockWidth: (Float) -> Unit,
    onRadarGeometryChange: (Offset, Float, Float) -> Unit = { _, _, _ -> },
    radarGestureModifier: Modifier = Modifier,
    radarHint: Int?,
    onHintBounds: (Rect) -> Unit,
    radarCamera: HomeRadarMapCameraController? = null,
    radarCenterVisible: Boolean = false,
    radarDimFraction: () -> Float = { 0f },
) {
    val colorScheme = MaterialTheme.colorScheme
    val darkTheme = isInDarkTheme()
    val reduceMotion = LocalReduceMotion.current
    val haptic = LocalHapticFeedback.current
    val latestOnRadarGeometryChange by rememberUpdatedState(onRadarGeometryChange)

    // Only a fresh failure vibrates; re-entering the page with a stale failure flag stays silent.
    LaunchedEffect(serviceControl) {
        snapshotFlow { serviceControl.lastOperationFailed }
            .drop(1)
            .collect { failed ->
                if (failed) haptic.performHapticFeedback(HapticFeedbackType.Reject)
            }
    }

    val hintText = stringResource(
        when (serviceControl.operation) {
            HomeServiceOperation.Starting -> R.string.home_service_starting
            HomeServiceOperation.Stopping -> R.string.home_service_stopping
            HomeServiceOperation.Applying -> R.string.home_service_applying
            HomeServiceOperation.Idle -> when {
                serviceControl.lastOperationFailed && !running -> R.string.home_hero_start_failed
                running && systemVpnMode == HomeSystemVpnMode.EndpointBypass -> R.string.home_hero_endpoint_bypass
                running && systemVpnMode == HomeSystemVpnMode.VpnExit -> R.string.home_hero_vpn_exit
                running && systemVpnMode == HomeSystemVpnMode.VpnUpstream -> R.string.home_hero_vpn_upstream
                running -> R.string.home_hero_running
                else -> R.string.home_hero_not_running
            }
        },
    )

    // Anchor the status pill and clock cleanly near the top of the hero slot so there is no dead void at the top,
    // while giving the power core a sleek jewel proportion and letting the concentric light field radiate freely
    // behind both the upper HUD and the lower glass controls.
    val textBlockHeight = heroTextBlockHeight()
    val heroTopInset = if (isWidePane) {
        ((availableHeight - 250.dp) * 0.06f).coerceIn(2.dp, 12.dp)
    } else {
        0.dp
    }
    val stageBottomBias = ((availableHeight - 280.dp) * 0.08f).coerceIn(0.dp, 16.dp)
    val stageHeight = (availableHeight - heroTopInset - textBlockHeight - stageBottomBias)
        .coerceAtLeast(HeroMinButtonDiameter + 16.dp)
    val buttonDiameter = (stageHeight / 2.25f).coerceIn(HeroMinButtonDiameter, HeroMaxButtonDiameter)
    val buttonRadius = buttonDiameter / 2

    val busy = serviceControl.serviceOperationInProgress
    val activeGlow by animateFloatAsState(
        targetValue = if (running) 1f else if (busy) 0.72f else 0f,
        animationSpec = if (reduceMotion) snap() else tween(HeroStateTransitionMillis, easing = FastOutSlowInEasing),
        label = "heroActiveGlow",
    )
    val endpointBypassActive = systemVpnMode == HomeSystemVpnMode.EndpointBypass
    val targetAmp = if (reduceMotion) 0f else if (busy) 1.35f else if (running && endpointBypassActive) 0.78f else if (running) 1f else 0f
    val amp by animateFloatAsState(
        targetValue = targetAmp,
        animationSpec = if (reduceMotion) snap() else tween(HeroStateTransitionMillis, easing = FastOutSlowInEasing),
        label = "ringAmp",
    )

    var phase by rememberSaveable { mutableFloatStateOf(0f) }
    var zoneCenter by remember { mutableStateOf(Offset.Unspecified) }
    var trafficIntensity by rememberSaveable { mutableFloatStateOf(0f) }
    var speed by rememberSaveable {
        val idleCycleSeconds = if (endpointBypassActive) 4.4f else 3.4f
        mutableFloatStateOf(if (busy) 1f else 1f / idleCycleSeconds)
    }
    val flowBlips = remember { mutableMapOf<Pair<String, String?>, HeroRadarFlowBlip>() }
    val fixedBlipVisibility = remember { FloatArray(HeroRadarBlipAngles.size) }
    val currentRunning by rememberUpdatedState(running)
    val currentReduceMotion by rememberUpdatedState(reduceMotion)
    val currentBusy by rememberUpdatedState(busy)
    val currentEndpointBypassActive by rememberUpdatedState(endpointBypassActive)
    val currentThroughput by rememberUpdatedState(throughputBytesPerSec)
    val currentConnectionCount by rememberUpdatedState(activeConnectionCount)
    val currentFlowLocations by rememberUpdatedState(flowLocations)
    val currentRadarDimFraction by rememberUpdatedState(radarDimFraction)
    val animating by remember {
        derivedStateOf { !currentReduceMotion && (currentRunning || currentBusy || amp > 0.001f) }
    }

    LaunchedEffect(animating, radarVisible) {
        if (!radarVisible) return@LaunchedEffect
        if (!animating) {
            if (!currentRunning && !currentBusy) {
                flowBlips.clear()
                fixedBlipVisibility.fill(0f)
                trafficIntensity = 0f
            }
            return@LaunchedEffect
        }
        var lastNanos = System.nanoTime()
        var lastLocations: HomeRadarFlowLocations? = null
        var lastWorldMap: HomeWorldMapData? = null
        while (true) {
            withFrameNanos { frameTimeNanos ->
                if (frameTimeNanos > lastNanos) {
                    val dt = ((frameTimeNanos - lastNanos) / 1_000_000_000f).coerceAtMost(0.05f)
                    lastNanos = frameTimeNanos
                    val throughput = currentThroughput()
                    val targetTrafficIntensity = if (currentRunning && !currentEndpointBypassActive && throughput > 0L) {
                        (log10(1.0 + throughput.toDouble() / 1024.0) / 4.2).toFloat().coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    trafficIntensity += (targetTrafficIntensity - trafficIntensity) * (1f - exp(-dt / 0.5f))
                    val idleCycleSeconds = if (currentEndpointBypassActive) 4.4f else 3.4f - 1.2f * trafficIntensity
                    val targetSpeed = if (currentBusy) 1f else 1f / idleCycleSeconds
                    speed += (targetSpeed - speed) * (1f - exp(-dt / 0.23f))

                    val locations = currentFlowLocations()
                    val worldMap = HomeWorldMapRepository.peekCached()
                    if (locations !== lastLocations || worldMap !== lastWorldMap) {
                        lastLocations = locations
                        lastWorldMap = worldMap
                        for (blip in flowBlips.values) blip.present = false
                        val exitLatitude = locations.exitLatitude
                        val exitLongitude = locations.exitLongitude
                        if (exitLatitude != null && exitLongitude != null) {
                            val radiansPerDegree = PI / 180.0
                            val originLat = exitLatitude * radiansPerDegree
                            val originSin = sin(originLat)
                            val originCos = cos(originLat)
                            var count = 0
                            for (flow in locations.proxyFlows) {
                                val key = flow.countryCode to flow.city
                                val previous = flowBlips[key]
                                if (previous?.present == true) continue
                                val country = worldMap?.byIso?.get(flow.countryCode)
                                val latitude = flow.latitude ?: country?.centerLat ?: continue
                                val longitude = flow.longitude ?: country?.centerLon ?: continue
                                val destLat = latitude * radiansPerDegree
                                val deltaLon = (longitude - exitLongitude) * radiansPerDegree
                                val destSin = sin(destLat)
                                val destCos = cos(destLat)
                                val east = sin(deltaLon) * destCos
                                val north = originCos * destSin - originSin * destCos * cos(deltaLon)
                                val dot = originSin * destSin + originCos * destCos * cos(deltaLon)
                                val angularDistance = atan2(hypot(east, north), dot)
                                flowBlips[key] = HeroRadarFlowBlip(
                                    degrees = (atan2(east, north) / radiansPerDegree).toFloat() - 90f,
                                    fraction = (0.30f + 0.62f * sqrt(angularDistance / PI).toFloat()).coerceIn(0.52f, 0.82f),
                                    haloStrength = 0.78f + 0.22f * flow.weight,
                                    visibility = previous?.visibility ?: 0f,
                                )
                                if (++count == 8) break
                            }
                        }
                    }
                    val fadeStep = dt / 0.4f
                    var hasPresentFlow = false
                    val blips = flowBlips.values.iterator()
                    while (blips.hasNext()) {
                        val blip = blips.next()
                        if (blip.present) {
                            hasPresentFlow = true
                            blip.visibility = (blip.visibility + fadeStep).coerceAtMost(1f)
                        } else {
                            blip.visibility -= fadeStep
                            if (blip.visibility <= 0f) blips.remove()
                        }
                    }
                    val blipCount = if (currentRunning && !hasPresentFlow) {
                        val connectionCount = currentConnectionCount()
                        when {
                            connectionCount <= 0 -> 0
                            connectionCount <= 2 -> 1
                            connectionCount <= 6 -> 2
                            connectionCount <= 16 -> 3
                            connectionCount <= 35 -> 4
                            else -> HeroRadarBlipAngles.size
                        }
                    } else {
                        0
                    }
                    for (b in fixedBlipVisibility.indices) {
                        val visibility = fixedBlipVisibility[b]
                        fixedBlipVisibility[b] = if (b < blipCount) {
                            (visibility + fadeStep).coerceAtMost(1f)
                        } else {
                            (visibility - fadeStep).coerceAtLeast(0f)
                        }
                    }
                    phase = (phase + dt * speed) % 1f
                }
            }
        }
    }

    val burst = remember { Animatable(0f) }
    val tapWave = remember { Animatable(1f) }
    // Launch a subtle lock-in expansion pulse when the service transitions from stopped to running.
    var previousRunning by remember { mutableStateOf(running) }
    LaunchedEffect(running, reduceMotion) {
        if (!running || reduceMotion) {
            burst.snapTo(0f)
            tapWave.snapTo(1f)
        } else if (!previousRunning) {
            launch {
                burst.snapTo(0.85f)
                burst.animateTo(0f, spring(dampingRatio = 0.48f, stiffness = 320f))
            }
            launch {
                tapWave.snapTo(0f)
                tapWave.animateTo(1f, tween(760, easing = FastOutSlowInEasing))
            }
        }
        previousRunning = running
    }

    // Monumental, unboxed radar field combining expansive Surge-like concentric rings with precision radar scanner
    // sweep, reactive 24-tick orbital compass dial, counter-rotating tracking arcs, and outward sonar waves.
    val radar = Modifier.drawWithCache {
        val centerOffset = zoneCenter
        if (centerOffset.isUnspecified) return@drawWithCache onDrawBehind {}
        val buttonRadiusPx = buttonRadius.toPx()

        // Expansive, unboxed radii rising gracefully behind the top HUD and dipping behind the lower glass bar;
        // in wide split-pane mode the outer horizon feathers out cleanly within the 24 dp column gutter.
        val outerRadius = if (isWidePane) {
            minOf(buttonRadiusPx * 4.70f, size.width * 0.54f + 22.dp.toPx())
        } else {
            minOf(buttonRadiusPx * 4.90f, size.width * 0.63f)
        }.coerceAtLeast(buttonRadiusPx * 2.4f)
        val midRadius = minOf(buttonRadiusPx * 2.88f, outerRadius * 0.63f)
            .coerceAtLeast(buttonRadiusPx * 1.72f)
        val innerRadius = minOf(buttonRadiusPx * 1.56f, midRadius * 0.68f)
            .coerceAtLeast(buttonRadiusPx * 1.25f)
        val coreStartRadius = 12.dp.toPx()
        val trackRadius = outerRadius * 0.85f
        val bloomRadius = outerRadius * 1.04f
        val bloomAlpha = if (!darkTheme) 0.18f else 0.12f
        val bloomBrush = Brush.radialGradient(
            0.00f to Color.White.copy(alpha = bloomAlpha),
            0.48f to Color.White.copy(alpha = bloomAlpha * 0.34f),
            1.00f to Color.Transparent,
            center = centerOffset,
            radius = bloomRadius,
        )
        val outerEdgeAlpha = if (!darkTheme) 0.165f else 0.100f
        val outerBrush = Brush.radialGradient(
            0.00f to Color.White.copy(alpha = if (!darkTheme) 0.060f else 0.036f),
            0.60f to Color.White.copy(alpha = outerEdgeAlpha * 0.65f),
            0.88f to Color.White.copy(alpha = outerEdgeAlpha),
            0.96f to Color.White.copy(alpha = outerEdgeAlpha * 0.35f),
            1.00f to Color.Transparent,
            center = centerOffset,
            radius = outerRadius,
        )
        val midEdgeAlpha = if (!darkTheme) 0.195f else 0.118f
        val midBrush = Brush.radialGradient(
            0.00f to Color.White.copy(alpha = if (!darkTheme) 0.078f else 0.048f),
            0.65f to Color.White.copy(alpha = midEdgeAlpha * 0.72f),
            0.97f to Color.White.copy(alpha = midEdgeAlpha),
            1.00f to Color.Transparent,
            center = centerOffset,
            radius = midRadius,
        )
        val innerEdgeAlpha = if (!darkTheme) 0.235f else 0.150f
        val innerBrush = Brush.radialGradient(
            0.00f to Color.White.copy(alpha = (if (!darkTheme) 0.105f else 0.068f) * 0.74f),
            0.68f to Color.White.copy(alpha = innerEdgeAlpha * 0.72f),
            0.96f to Color.White.copy(alpha = innerEdgeAlpha),
            1.00f to Color.Transparent,
            center = centerOffset,
            radius = innerRadius,
        )
        val trafficGain = 0.18f
        val maxTrafficBoost = 1f + trafficGain
        val sweepPeakAlpha = (if (!darkTheme) 0.19f else 0.13f) * maxTrafficBoost
        val sweepBrush = Brush.sweepGradient(
            0.000f to Color.Transparent,
            0.770f to Color.Transparent,
            0.880f to Color.White.copy(alpha = sweepPeakAlpha * 0.28f),
            0.965f to Color.White.copy(alpha = sweepPeakAlpha * 0.72f),
            0.986f to Color.White.copy(alpha = sweepPeakAlpha),
            1.000f to Color.Transparent,
            center = centerOffset,
        )
        val trackBaseAlpha = if (!darkTheme) 0.17f else 0.11f
        val trackBrush = Brush.sweepGradient(
            0.00f to Color.White.copy(alpha = trackBaseAlpha),
            0.65f to Color.White.copy(alpha = trackBaseAlpha),
            0.75f to Color.White.copy(alpha = trackBaseAlpha * 0.22f),
            0.85f to Color.White.copy(alpha = trackBaseAlpha),
            1.00f to Color.White.copy(alpha = trackBaseAlpha),
            center = centerOffset,
        )
        val blipTint = when (systemVpnMode) {
            HomeSystemVpnMode.EndpointBypass -> if (!darkTheme) Color(0xFFCCFBF1) else Color(0xFF7CE8E6)
            HomeSystemVpnMode.VpnExit -> if (!darkTheme) Color(0xFFDBEAFE) else Color(0xFF93C5FD)
            HomeSystemVpnMode.VpnUpstream -> if (!darkTheme) Color(0xFFEDE9FE) else Color(0xFFC4B5FD)
            HomeSystemVpnMode.None -> if (!darkTheme) Color(0xFFD8FFF0) else Color(0xFF9DF7D2)
        }
        val blipHaloRadius = 7.5.dp.toPx()
        val blipCoreRadius = 2.2.dp.toPx()
        val blipHaloBrush = Brush.radialGradient(
            0.0f to blipTint.copy(alpha = if (!darkTheme) 0.42f else 0.34f),
            1.0f to Color.Transparent,
            center = Offset.Zero,
            radius = blipHaloRadius,
        )

        onDrawBehind {
            val dim = 1f - currentRadarDimFraction() * 0.62f
            val glowPresence = (0.48f + 0.52f * activeGlow) * dim
            val radarPresence = minOf(1f, amp) * dim

            // 1. Soft atmospheric ambient bloom behind the radar core.
            val bloomAlphaMul = (0.30f + 0.70f * activeGlow) * dim
            if (bloomAlpha * bloomAlphaMul > 0.002f) {
                drawCircle(brush = bloomBrush, radius = bloomRadius, center = centerOffset, alpha = bloomAlphaMul)
            }

            // 2. Three distinct yet silky concentric breathing radar shells (outer -> mid -> inner).
            val wOuter = 0.5f - 0.5f * cos(2.0 * PI * (phase - 0.30f)).toFloat()
            val outerScale = 1f + amp * 0.028f * wOuter + burst.value * 0.014f
            val outerAlphaMul = (1f - amp * 0.18f * wOuter).coerceIn(0f, 1f) * glowPresence
            if (outerRadius > 0f && outerEdgeAlpha * outerAlphaMul > 0.001f) {
                scale(outerScale, pivot = centerOffset) {
                    drawCircle(brush = outerBrush, radius = outerRadius, center = centerOffset, alpha = outerAlphaMul)
                }
            }

            val wMid = 0.5f - 0.5f * cos(2.0 * PI * (phase - 0.15f)).toFloat()
            val midScale = 1f + amp * 0.024f * wMid + burst.value * 0.024f
            val rMid = midRadius * midScale
            val midAlphaMul = (1f - amp * 0.20f * wMid).coerceIn(0f, 1f) * glowPresence
            if (rMid > 0f && midEdgeAlpha * midAlphaMul > 0.001f) {
                scale(midScale, pivot = centerOffset) {
                    drawCircle(brush = midBrush, radius = midRadius, center = centerOffset, alpha = midAlphaMul)
                }
            }

            val wInner = 0.5f - 0.5f * cos(2.0 * PI * phase).toFloat()
            val innerScale = 1f + amp * 0.018f * wInner + burst.value * 0.032f
            val innerAlphaMul = (1f - amp * 0.18f * wInner).coerceIn(0f, 1f) * glowPresence
            if (innerRadius > 0f && innerEdgeAlpha * innerAlphaMul > 0.001f) {
                scale(innerScale, pivot = centerOffset) {
                    drawCircle(brush = innerBrush, radius = innerRadius, center = centerOffset, alpha = innerAlphaMul)
                }
            }

            // 3. Conical radar scanner sweep inside the outer track, paired with a HUD-yielding orbital track
            // that softly parts behind the 12 o'clock status pill and uptime clock.
            val beamDegrees = phase * 360f - 90f
            val trafficBoost = 1f + trafficGain * trafficIntensity
            if (radarPresence > 0.005f) {
                rotate(degrees = beamDegrees, pivot = centerOffset) {
                    drawCircle(
                        brush = sweepBrush,
                        radius = trackRadius,
                        center = centerOffset,
                        alpha = radarPresence * (trafficBoost / maxTrafficBoost),
                    )
                    val beamAlpha = radarPresence * trafficBoost * heroHudClearanceFactor(beamDegrees)
                    val start = centerOffset + Offset(coreStartRadius, 0f)
                    val end = centerOffset + Offset(trackRadius, 0f)
                    drawLine(
                        color = Color.White.copy(alpha = 0.10f * beamAlpha),
                        start = start,
                        end = end,
                        strokeWidth = 5.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = Color.White.copy(alpha = (if (!darkTheme) 0.55f else 0.45f) * beamAlpha),
                        start = start,
                        end = end,
                        strokeWidth = 1.2.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
            }
            drawCircle(
                brush = trackBrush,
                radius = trackRadius,
                center = centerOffset,
                alpha = glowPresence,
                style = Stroke(width = 1.dp.toPx()),
            )

            // 4. Precision 24-tick orbital compass dial around the middle ring: softly dims at 12 o'clock behind
            // the uptime digits and lights up dynamically as the radar sweep passes over each tick.
            val dialRadius = rMid
            val leadDeg = ((beamDegrees % 360f) + 360f) % 360f
            if (dialRadius > buttonRadiusPx * 1.25f) {
                val tickStroke = 1.1.dp.toPx()
                val majorStroke = 1.6.dp.toPx()
                val majorLen = 6.dp.toPx()
                val minorLen = 3.2.dp.toPx()
                val baseTickAlpha = (if (!darkTheme) 0.22f else 0.14f) * glowPresence +
                    (if (!darkTheme) 0.12f else 0.08f) * radarPresence
                for (t in 0 until 24) {
                    val tickDeg = t * 15.0
                    val rad = tickDeg * (PI / 180.0)
                    val ca = cos(rad).toFloat()
                    val sa = sin(rad).toFloat()
                    val isMajor = t % 6 == 0
                    val len = if (isMajor) majorLen else minorLen
                    val behind = (((leadDeg - tickDeg.toFloat()) % 360f) + 360f) % 360f
                    val sweepBoost = if (radarPresence > 0.005f && behind < 84f) {
                        val u = 1f - behind / 84f
                        (if (!darkTheme) 0.44f else 0.34f) * u * u * radarPresence
                    } else {
                        0f
                    }
                    val hudYield = heroHudClearanceFactor(tickDeg.toFloat())
                    val tickAlpha = ((baseTickAlpha * (if (isMajor) 1.55f else 1.0f) + sweepBoost) * hudYield)
                        .coerceIn(0f, 0.95f)
                    val r0 = dialRadius - len * 0.5f
                    val r1 = dialRadius + len * 0.5f
                    drawLine(
                        color = Color.White.copy(alpha = tickAlpha),
                        start = Offset(centerOffset.x + ca * r0, centerOffset.y + sa * r0),
                        end = Offset(centerOffset.x + ca * r1, centerOffset.y + sa * r1),
                        strokeWidth = if (isMajor) majorStroke else tickStroke,
                        cap = StrokeCap.Round,
                    )
                }
            }

            // 5. Phosphor radar echo blips mapped to active connections, illuminating softly as the beam passes.
            if (radarPresence > 0.01f) {
                fun drawBlip(deg: Float, fraction: Float, visibility: Float, haloStrength: Float) {
                    val behind = (((leadDeg - deg) % 360f) + 360f) % 360f
                    val attack = (behind / 10f).coerceIn(0f, 1f)
                    val decay = if (behind < 200f) (1f - behind / 200f).toDouble().pow(2.1).toFloat() else 0f
                    // Phosphor afterglow keeps every echo faintly visible between sweeps.
                    val blipIntensity = maxOf(attack * decay, HeroRadarBlipAfterglow) * radarPresence
                    if (blipIntensity > 0.015f) {
                        val rad = deg * (PI / 180.0)
                        val dist = coreStartRadius + fraction * (trackRadius - coreStartRadius)
                        val pos = Offset(
                            centerOffset.x + cos(rad).toFloat() * dist,
                            centerOffset.y + sin(rad).toFloat() * dist,
                        )
                        val hudClearance = 0.55f + 0.45f * ((heroHudClearanceFactor(deg) - 0.28f) / 0.72f)
                        val alpha = blipIntensity * visibility * hudClearance
                        translate(pos.x, pos.y) {
                            drawCircle(
                                brush = blipHaloBrush,
                                radius = blipHaloRadius,
                                center = Offset.Zero,
                                alpha = alpha * haloStrength,
                            )
                        }
                        drawCircle(
                            color = Color.White.copy(alpha = (if (!darkTheme) 0.88f else 0.80f) * alpha),
                            radius = blipCoreRadius,
                            center = pos,
                        )
                    }
                }
                for (b in fixedBlipVisibility.indices) {
                    val visibility = fixedBlipVisibility[b]
                    if (visibility > 0f) {
                        drawBlip(HeroRadarBlipAngles[b], HeroRadarBlipFractions[b], visibility, 1f)
                    }
                }
                for (blip in flowBlips.values) {
                    drawBlip(blip.degrees, blip.fraction, blip.visibility, blip.haloStrength)
                }
            }

            // 6. Dual counter-rotating tracking arcs gliding along the outer track, softening as they pass 12 o'clock.
            val orbitBaseAlpha = (if (!darkTheme) 0.48f else 0.32f) * radarPresence
            if (orbitBaseAlpha > 0.005f) {
                val orbitTopLeft = Offset(centerOffset.x - trackRadius, centerOffset.y - trackRadius)
                val orbitSize = Size(trackRadius * 2f, trackRadius * 2f)
                val arcStroke = Stroke(width = 2.0.dp.toPx(), cap = StrokeCap.Round)
                val baseAngle = -phase * 180f - 90f
                val alphaA = orbitBaseAlpha * heroHudClearanceFactor(baseAngle + 26f)
                val alphaB = orbitBaseAlpha * heroHudClearanceFactor(baseAngle + 206f)
                drawArc(
                    color = Color.White.copy(alpha = alphaA),
                    startAngle = baseAngle,
                    sweepAngle = 52f,
                    useCenter = false,
                    topLeft = orbitTopLeft,
                    size = orbitSize,
                    style = arcStroke,
                )
                drawArc(
                    color = Color.White.copy(alpha = alphaB),
                    startAngle = baseAngle + 180f,
                    sweepAngle = 52f,
                    useCenter = false,
                    topLeft = orbitTopLeft,
                    size = orbitSize,
                    style = arcStroke,
                )
            }

            // 7. Dual outward sonar radar waves dissolving softly before the outer horizon.
            if (radarPresence > 0.005f) {
                val rippleBaseColor = if (!darkTheme) Color.White.copy(alpha = 0.68f) else Color.White.copy(alpha = 0.42f)
                val rippleEnd = trackRadius * 1.04f
                val rippleStroke = Stroke(width = 1.5.dp.toPx())
                for (k in 0..1) {
                    val q = (phase + k * 0.5f) % 1f
                    val easeOut = 1f - (1f - q) * (1f - q) * (1f - q)
                    val rippleRadius = coreStartRadius + easeOut * (rippleEnd - coreStartRadius)
                    val fadeIn = (q / 0.14f).coerceIn(0f, 1f).let { t -> t * t * (3f - 2f * t) }
                    val rippleAlpha = (radarPresence * 0.56f * trafficBoost * fadeIn * (1f - q).toDouble().pow(1.4).toFloat())
                        .coerceIn(0f, 1f)
                    if (rippleAlpha > 0.002f && rippleRadius > 0f) {
                        drawCircle(
                            color = rippleBaseColor.copy(alpha = rippleBaseColor.alpha * rippleAlpha),
                            radius = rippleRadius,
                            center = centerOffset,
                            style = rippleStroke,
                        )
                    }
                }
            }

            // 8. Translucent radar crosshair framing the centered exit beacon.
            val crossInner = 12.dp.toPx()
            val crossOuter = (innerRadius * 0.48f).coerceAtLeast(crossInner + 8.dp.toPx())
            val crossAlpha = (if (currentRunning) 0.24f else 0.13f) * glowPresence
            for (a in 0 until 4) {
                val rad = a * (PI / 2.0)
                val ca = cos(rad).toFloat()
                val sa = sin(rad).toFloat()
                drawLine(
                    color = Color.White.copy(alpha = crossAlpha),
                    start = Offset(centerOffset.x + ca * crossInner, centerOffset.y + sa * crossInner),
                    end = Offset(centerOffset.x + ca * crossOuter, centerOffset.y + sa * crossOuter),
                    strokeWidth = 0.9.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }

            // 9. Tactile one-shot radar pulse launched when tapping or locking into running state.
            val tapProgress = tapWave.value
            if (tapProgress < 0.999f) {
                val tapRadius = coreStartRadius + tapProgress * (trackRadius * 0.92f - coreStartRadius)
                val tapAlpha = (if (!darkTheme) 0.58f else 0.40f) * (1f - tapProgress) * (1f - tapProgress)
                if (tapAlpha > 0.002f && tapRadius > 0f) {
                    drawCircle(
                        color = Color.White.copy(alpha = tapAlpha),
                        radius = tapRadius,
                        center = centerOffset,
                        style = Stroke(width = (2.2f - 1.2f * tapProgress).dp.toPx()),
                    )
                }
            }
        }
    }
    Column(
        modifier = modifier.then(radar),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (heroTopInset > 0.dp) Spacer(Modifier.height(heroTopInset))
        val statusStyle = when {
            serviceControl.lastOperationFailed && !running && !busy -> HeroStatusStyle.Failed
            busy -> HeroStatusStyle.Busy
            running && systemVpnMode == HomeSystemVpnMode.EndpointBypass -> HeroStatusStyle.EndpointBypass
            running && systemVpnMode == HomeSystemVpnMode.VpnExit -> HeroStatusStyle.VpnExit
            running && systemVpnMode == HomeSystemVpnMode.VpnUpstream -> HeroStatusStyle.VpnUpstream
            running -> HeroStatusStyle.Running
            else -> HeroStatusStyle.Stopped
        }
        val selectedModeLabel = modeOptions.firstOrNull { it.mode == selectedMode }?.label
        val canOpenModeMenu = modeSwitchEnabled && modeOptions.isNotEmpty() && statusStyle != HeroStatusStyle.Busy
        var modeMenuExpanded by remember { mutableStateOf(false) }
        val capsuleText = when (statusStyle) {
            HeroStatusStyle.Running,
            HeroStatusStyle.VpnExit,
            HeroStatusStyle.VpnUpstream,
            HeroStatusStyle.Stopped,
            -> if (!selectedModeLabel.isNullOrBlank()) "$hintText · $selectedModeLabel" else hintText
            HeroStatusStyle.EndpointBypass, HeroStatusStyle.Busy, HeroStatusStyle.Failed -> hintText
        }
        val pillAction = when {
            statusStyle == HeroStatusStyle.Failed -> Modifier.clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.settings_logcat),
                onClick = onOpenFailure,
            )
            canOpenModeMenu -> Modifier.clickable(role = Role.DropdownList) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                modeMenuExpanded = true
            }
            else -> Modifier
        }
        Box(contentAlignment = Alignment.Center) {
            Crossfade(
                targetState = capsuleText to statusStyle,
                animationSpec = AsteriskMotion.effects(),
                modifier = Modifier
                    .clip(CircleShape)
                    .then(pillAction)
                    .padding(horizontal = 8.dp)
                    .onSizeChanged { onCapsuleWidth(it.width.toFloat()) }
                    .animateContentSize(animationSpec = AsteriskMotion.contentSize()),
                label = "heroHint",
            ) { (text, style) ->
                when (style) {
                    HeroStatusStyle.Failed -> {
                        // A start failure must not read like an ordinary hint.
                        Text(
                            text = text,
                            style = MaterialTheme.typography.labelLarge,
                            color = colorScheme.onErrorContainer,
                            maxLines = 1,
                            modifier = Modifier
                                .background(colorScheme.errorContainer, CircleShape)
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                    }

                    HeroStatusStyle.Running,
                    HeroStatusStyle.EndpointBypass,
                    HeroStatusStyle.VpnExit,
                    HeroStatusStyle.VpnUpstream,
                    HeroStatusStyle.Busy,
                    -> {
                        val dotColor = when (style) {
                            HeroStatusStyle.EndpointBypass -> if (!darkTheme) Color(0xFF5EEAD4) else Color(0xFF5CE1E6)
                            HeroStatusStyle.VpnExit -> if (!darkTheme) Color(0xFF60A5FA) else Color(0xFF93C5FD)
                            HeroStatusStyle.VpnUpstream -> if (!darkTheme) Color(0xFFA78BFA) else Color(0xFFC4B5FD)
                            HeroStatusStyle.Running -> if (!darkTheme) Color(0xFF7CF29C) else Color(0xFF6BD58A)
                            else -> Color.White.copy(alpha = 0.85f)
                        }
                        val pillFill = when (style) {
                            HeroStatusStyle.EndpointBypass -> Color(0xFF5CE1E6).copy(alpha = 0.16f)
                            HeroStatusStyle.VpnExit -> Color(0xFF60A5FA).copy(alpha = 0.16f)
                            HeroStatusStyle.VpnUpstream -> Color(0xFFA78BFA).copy(alpha = 0.16f)
                            else -> Color.White.copy(alpha = 0.14f)
                        }
                        val pillBorder = when (style) {
                            HeroStatusStyle.EndpointBypass -> Color(0xFF5CE1E6).copy(alpha = 0.30f)
                            HeroStatusStyle.VpnExit -> Color(0xFF60A5FA).copy(alpha = 0.30f)
                            HeroStatusStyle.VpnUpstream -> Color(0xFFA78BFA).copy(alpha = 0.30f)
                            else -> Color.White.copy(alpha = 0.18f)
                        }
                        val showChevron = style != HeroStatusStyle.Busy && modeOptions.isNotEmpty()
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .background(pillFill, CircleShape)
                                .border(0.8.dp, pillBorder, CircleShape)
                                .padding(
                                    start = 12.dp,
                                    end = if (showChevron) 8.dp else 12.dp,
                                    top = 4.dp,
                                    bottom = 4.dp,
                                ),
                        ) {
                            if (style == HeroStatusStyle.Busy) {
                                Canvas(Modifier.size(12.dp)) {
                                    drawArc(
                                        color = dotColor,
                                        startAngle = if (reduceMotion) -90f else phase * 360f,
                                        sweepAngle = 260f,
                                        useCenter = false,
                                        style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round),
                                    )
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .graphicsLayer {
                                            val pulse = if (reduceMotion) 1f else 0.65f + 0.35f * (0.5f - 0.5f * cos(2.0 * PI * phase).toFloat())
                                            alpha = pulse
                                        }
                                        .background(dotColor, CircleShape),
                                )
                            }
                            Text(
                                text = text,
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White.copy(alpha = 0.92f),
                                maxLines = 1,
                            )
                            if (showChevron) {
                                Icon(
                                    imageVector = Icons.Rounded.ExpandMore,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.72f),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }

                    HeroStatusStyle.Stopped -> {
                        val showChevron = modeOptions.isNotEmpty()
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .background(Color.White.copy(alpha = 0.11f), CircleShape)
                                .border(0.8.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                                .padding(
                                    start = 12.dp,
                                    end = if (showChevron) 8.dp else 12.dp,
                                    top = 4.dp,
                                    bottom = 4.dp,
                                ),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .background(Color.White.copy(alpha = 0.45f), CircleShape),
                            )
                            Text(
                                text = text,
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White.copy(alpha = 0.86f),
                                maxLines = 1,
                            )
                            if (showChevron) {
                                Icon(
                                    imageVector = Icons.Rounded.ExpandMore,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.66f),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
            DropdownMenu(
                expanded = modeMenuExpanded,
                onDismissRequest = { modeMenuExpanded = false },
                shape = RoundedCornerShape(16.dp),
            ) {
                modeOptions.forEach { option ->
                    val isSelected = option.mode == selectedMode
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = option.label,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isSelected) colorScheme.primary else colorScheme.onSurface,
                            )
                        },
                        trailingIcon = if (isSelected) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        } else {
                            null
                        },
                        onClick = {
                            modeMenuExpanded = false
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectMode(option.mode)
                        },
                    )
                }
            }
        }

        Spacer(Modifier.height(4.dp))

        HomeHeroClock(running, busy, radarVisible, onClockWidth)

        Spacer(Modifier.height(8.dp))

        val density = LocalDensity.current
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .then(radarGestureModifier)
                .onPlaced { coordinates ->
                    zoneCenter = coordinates.positionInParent() +
                        Offset(coordinates.size.width / 2f, coordinates.size.height * 0.48f)
                }
                .onGloballyPositioned { coordinates ->
                    val centerInRoot = coordinates.positionInRoot() +
                        Offset(coordinates.size.width / 2f, coordinates.size.height * 0.48f)
                    val buttonRadiusPx = with(density) { buttonRadius.toPx() }
                    val gutterPx = with(density) { 22.dp.toPx() }
                    val computedOuter = if (isWidePane) {
                        minOf(buttonRadiusPx * 4.70f, coordinates.size.width * 0.54f + gutterPx)
                    } else {
                        minOf(buttonRadiusPx * 4.90f, coordinates.size.width * 0.63f)
                    }.coerceAtLeast(buttonRadiusPx * 2.4f)
                    // The clock sits right above this stage, separated by the 8 dp spacer.
                    val hudBottomInRoot = coordinates.positionInRoot().y - with(density) { 8.dp.toPx() }
                    latestOnRadarGeometryChange(centerInRoot, computedOuter, hudBottomInRoot)
                },
        ) {
            val opacity = remember { Animatable(0f) }
            var displayedHint by remember { mutableStateOf<Int?>(null) }
            LaunchedEffect(radarHint, reduceMotion) {
                if (radarHint != null) {
                    displayedHint = radarHint
                    opacity.animateTo(1f, if (reduceMotion) snap() else tween(200))
                    delay(1500L)
                }
                if (displayedHint != null) {
                    opacity.animateTo(0f, if (reduceMotion) snap() else tween(if (radarHint == null) 150 else 400))
                    displayedHint = null
                }
            }
            if (displayedHint != null || radarCamera != null) {
                DisposableEffect(Unit) {
                    onDispose { onHintBounds(Rect.Zero) }
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 8.dp)
                        .onGloballyPositioned { onHintBounds(it.boundsInRoot()) },
                ) {
                    displayedHint?.let { hint ->
                        Text(
                            text = stringResource(hint),
                            fontSize = 12.sp,
                            color = Color.White.copy(alpha = 0.60f),
                            modifier = Modifier
                                .graphicsLayer { alpha = opacity.value }
                                .background(Color.Black.copy(alpha = 0.24f), CircleShape)
                                .padding(horizontal = 12.dp, vertical = 5.dp),
                        )
                    }
                    radarCamera?.let { HomeRadarCenterReadout(it, radarCenterVisible && radarVisible, reduceMotion) }
                }
            }
        }
        if (stageBottomBias > 0.dp) Spacer(Modifier.height(stageBottomBias))
    }
}

@Composable
private fun HomeRadarCenterReadout(camera: HomeRadarMapCameraController, visible: Boolean, reduceMotion: Boolean) {
    val text by remember(camera) {
        derivedStateOf {
            if (camera.useDragCenter) {
                formatRadarCenter(camera.dragLat, camera.dragLon)
            } else {
                camera.animatedCenterProvider().let { (lat, lon) -> formatRadarCenter(lat, lon) }
            }
        }
    }
    val active = camera.isDragging || camera.exploring
    // Brightens at once while the map is handled and dims only after the recentering spring has mostly settled.
    val readoutAlpha by animateFloatAsState(
        targetValue = when {
            !visible -> 0f
            active -> 0.92f
            else -> 0.50f
        },
        animationSpec = when {
            reduceMotion -> snap()
            active -> tween(150)
            visible -> tween(400, delayMillis = 600)
            else -> tween(300)
        },
        label = "radarCenterReadoutAlpha",
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        modifier = Modifier.graphicsLayer { alpha = readoutAlpha },
    ) {
        Canvas(Modifier.size(11.dp)) {
            val unit = size.width / 12f
            drawCircle(Color.White, radius = 3.2f * unit, style = Stroke(1.2f * unit))
            repeat(4) { quarter ->
                rotate(90f * quarter) {
                    drawLine(Color.White, Offset(center.x, 0.5f * unit), Offset(center.x, 2.5f * unit), 1.2f * unit)
                }
            }
        }
        Text(
            text = text,
            color = Color.White,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.4.sp,
            maxLines = 1,
            style = LocalTextStyle.current.copy(
                fontFeatureSettings = "tnum",
                shadow = Shadow(Color.Black.copy(alpha = 0.45f), Offset(0f, 1f), blurRadius = 6f),
            ),
        )
    }
}

internal const val HeroStateTransitionMillis = 800
private val HeroClockFontSize = 46.sp
private val HeroMinButtonDiameter = 72.dp
private val HeroMaxButtonDiameter = 112.dp
private val HeroVerticalMargin = 16.dp

private class HeroRadarFlowBlip(
    val degrees: Float,
    val fraction: Float,
    val haloStrength: Float,
    var visibility: Float,
    var present: Boolean = true,
)

// Curated open-sky radar echo slots (degrees, 0 = 3 o'clock clockwise) avoiding the 12 o'clock HUD cone.
private val HeroRadarBlipAngles = floatArrayOf(322f, 146f, 214f, 36f, 190f)
private val HeroRadarBlipFractions = floatArrayOf(0.72f, 0.64f, 0.78f, 0.58f, 0.52f)
private const val HeroRadarBlipAfterglow = 0.24f

// Smooth 0.28..1.00 dimming curve centered at 12 o'clock (-90 deg / 270 deg) so bright radar strokes yield
// cleanly behind the status pill and uptime clock.
private fun heroHudClearanceFactor(deg: Float): Float {
    val norm = ((deg + 90f) % 360f + 360f) % 360f
    val dist = minOf(norm, 360f - norm)
    val t = (dist / 44f).coerceIn(0f, 1f)
    val smooth = t * t * (3f - 2f * t)
    return 0.28f + 0.72f * smooth
}

@Composable
private fun heroHintHeight(): Dp = with(LocalDensity.current) { 20.sp.toDp() } + 8.dp

// Hint (label line + capsule padding), gap, fixed-height clock, gap: everything above the button zone.
@Composable
private fun heroTextBlockHeight(): Dp = heroHintHeight() + with(LocalDensity.current) {
    (HeroClockFontSize * 1.25f).toDp()
} + 4.dp + 8.dp

/** The smallest hero that still shows the hint, the clock, and a minimum-size power button. */
@Composable
internal fun homeHeroMinHeight(): Dp = heroTextBlockHeight() + HeroMinButtonDiameter + 16.dp + HeroVerticalMargin

private enum class HeroStatusStyle { Failed, Busy, Running, EndpointBypass, VpnExit, VpnUpstream, Stopped }

/**
 * Measures [controls] first at their natural height and gives [hero] exactly the viewport height left above them,
 * so the page fills one screen without clipping. Only when even a minimum-size hero does not fit does the content
 * grow taller than the viewport, and the enclosing scroll container takes over.
 */
@Composable
internal fun HomeHeroAboveControls(
    viewportHeight: Dp,
    modifier: Modifier = Modifier,
    hero: @Composable () -> Unit,
    controls: @Composable () -> Unit,
) {
    val minHeroHeight = homeHeroMinHeight()
    Layout(contents = listOf(hero, controls), modifier = modifier) { (heroMeasurables, controlMeasurables), constraints ->
        val width = constraints.maxWidth
        val controlConstraints = constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)
        val controlPlaceables = controlMeasurables.map { measurable -> measurable.measure(controlConstraints) }
        val controlsHeight = controlPlaceables.sumOf { placeable -> placeable.height }
        val heroHeight = maxOf(viewportHeight.roundToPx() - controlsHeight, minHeroHeight.roundToPx())
        val heroPlaceables = heroMeasurables.map { measurable -> measurable.measure(Constraints.fixed(width, heroHeight)) }
        layout(width, heroHeight + controlsHeight) {
            heroPlaceables.forEach { placeable -> placeable.place(0, 0) }
            var y = heroHeight
            controlPlaceables.forEach { placeable ->
                placeable.place((width - placeable.width) / 2, y)
                y += placeable.height
            }
        }
    }
}

@Composable
private fun HomeHeroClock(running: Boolean, busy: Boolean, visible: Boolean, onClockWidth: (Float) -> Unit) {
    val services = LocalAppServices.current
    val serviceStartedAtMillis by remember(services.singBoxRuntime) {
        services.singBoxRuntime.state
            .map { it.serviceStartedAtMillis }
            .distinctUntilChanged()
    }.collectAsState(initial = services.singBoxRuntime.state.value.serviceStartedAtMillis)
    val uptimeMillis by produceState(
        initialValue = if (running && serviceStartedAtMillis > 0L) {
            (System.currentTimeMillis() - serviceStartedAtMillis).coerceAtLeast(0L)
        } else {
            null
        },
        running,
        serviceStartedAtMillis,
        visible,
    ) {
        if (!visible) return@produceState
        if (!running || serviceStartedAtMillis <= 0L) {
            value = null
            return@produceState
        }
        while (true) {
            val elapsed = (System.currentTimeMillis() - serviceStartedAtMillis).coerceAtLeast(0L)
            value = elapsed
            val nextTickDelay = 1_000L - (elapsed % 1_000L)
            delay(nextTickDelay.coerceAtLeast(50L).milliseconds)
        }
    }

    // Fixed height (scaled with the font size) so swapping the uptime and "Not running" never moves the button.
    val clockHeight = with(LocalDensity.current) { (HeroClockFontSize * 1.25f).toDp() }
    val clockState = when {
        running -> HeroClockState.Running
        busy -> HeroClockState.Pending
        else -> HeroClockState.Stopped
    }
    Crossfade(
        targetState = clockState,
        animationSpec = if (LocalReduceMotion.current) snap() else tween(HeroStateTransitionMillis / 2),
        modifier = Modifier.height(clockHeight).onSizeChanged { onClockWidth(it.width.toFloat()) },
        label = "heroClock",
    ) { state ->
        Box(modifier = Modifier.height(clockHeight), contentAlignment = Alignment.Center) {
            if (state == HeroClockState.Running) {
                // Until the runtime reports a start timestamp, show the unavailable mark rather than a made-up 00:00:00.
                val parts = homeServiceUptimeParts(uptimeMillis) ?: HomeUptimeParts(0L, HomeUnavailableValue)
                val daysText = if (parts.days > 0L) {
                    pluralStringResource(R.plurals.home_uptime_days, parts.days.toInt(), parts.days.toInt())
                } else {
                    null
                }
                val uptimeSemantics = stringResource(
                    R.string.home_service_uptime,
                    if (daysText != null) "$daysText ${parts.clock}" else parts.clock,
                )
                BoxWithConstraints {
                    val stackDays = daysText != null && maxWidth < with(LocalDensity.current) { 280.sp.toDp() }
                    BasicText(
                        text = buildAnnotatedString {
                            if (daysText != null) {
                                withStyle(SpanStyle(fontSize = 20.sp, color = Color.White.copy(alpha = 0.85f))) {
                                    append(daysText)
                                    append(if (stackDays) "\n" else "  ")
                                }
                            }
                            val offset = length
                            append(parts.clock)
                            parts.clock.forEachIndexed { index, char ->
                                if (char == ':') {
                                    addStyle(SpanStyle(color = Color.White.copy(alpha = 0.64f)), offset + index, offset + index + 1)
                                }
                            }
                        },
                        style = heroClockStyle(Color.White).copy(textAlign = TextAlign.Center),
                        autoSize = TextAutoSize.StepBased(minFontSize = 18.sp, maxFontSize = HeroClockFontSize),
                        maxLines = if (stackDays) 2 else 1,
                        modifier = Modifier.clearAndSetSemantics { contentDescription = uptimeSemantics },
                    )
                }
            } else {
                // Starting or stopped: dimmed zero clock while the capsule carries status.
                BasicText(
                    text = "00:00:00",
                    autoSize = TextAutoSize.StepBased(minFontSize = 18.sp, maxFontSize = HeroClockFontSize),
                    style = heroClockStyle(Color.White.copy(alpha = if (state == HeroClockState.Pending) 0.55f else 0.42f)),
                    maxLines = 1,
                )
            }
        }
    }
}

private enum class HeroClockState { Running, Pending, Stopped }

// Proportional face with tabular figures and slightly tightened tracking: digits stay put without the wide gaps a
// monospace font leaves around the colons.
private fun heroClockStyle(color: Color) = TextStyle(
    color = color,
    fontSize = HeroClockFontSize,
    fontFeatureSettings = "tnum",
    fontWeight = FontWeight.SemiBold,
    letterSpacing = (-1.0).sp,
)
private const val HomeSparklineWindow = 40

internal data class HomeGlassCardColors(
    val container: Color,
    val border: Brush,
)

@Composable
internal fun homeGlassCardColors(): HomeGlassCardColors {
    val colorScheme = MaterialTheme.colorScheme
    val darkTheme = isInDarkTheme()
    return HomeGlassCardColors(
        container = if (!darkTheme) {
            colorScheme.surfaceContainerLowest.copy(alpha = 0.72f)
        } else {
            colorScheme.surfaceContainerHigh.copy(alpha = 0.60f)
        },
        border = Brush.verticalGradient(
            if (!darkTheme) {
                listOf(Color.White.copy(alpha = 0.9f), Color.White.copy(alpha = 0.35f))
            } else {
                listOf(Color.White.copy(alpha = 0.14f), Color.White.copy(alpha = 0.04f))
            },
        ),
    )
}

@Composable
private fun Modifier.homeCardPress(source: MutableInteractionSource): Modifier {
    if (LocalReduceMotion.current) return this
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.98f else 1f,
        animationSpec = AsteriskMotion.fastSpatial(),
        label = "homeCardPress",
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

@Composable
internal fun HomeStatCard(
    title: String,
    icon: ImageVector,
    badgeColor: Color,
    value: String?,
    unit: String? = null,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    sparkline: (@Composable BoxScope.() -> Unit)? = null,
    footer: (@Composable BoxScope.() -> Unit)? = null,
) {
    val colorScheme = MaterialTheme.colorScheme
    val shape = AsteriskShapeTokens.PageCard
    val hasBottomSlot = sparkline != null || footer != null
    val unitFade = AsteriskMotion.fastEffects<Float>()
    val footerHeight = with(LocalDensity.current) {
        MaterialTheme.typography.labelSmall.lineHeight.toDp() * homeStatFooterLines()
    } + 18.dp
    val glass = homeGlassCardColors()

    val interaction = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        modifier = modifier
            .homeCardPress(interaction)
            .border(width = 1.dp, brush = glass.border, shape = shape)
            .semantics { role = Role.Button },
        shape = shape,
        color = glass.container,
    ) {
        // Fill the whole card so the sparkline or footer always sits on the bottom edge of equal-height cards.
        Box(modifier = Modifier.fillMaxSize()) {
            // Without a bottom slot the value sinks to the bottom of the equal-height card (title top, number bottom)
            // instead of hugging the title and leaving the lower half empty.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (!hasBottomSlot) Modifier.fillMaxHeight() else Modifier)
                    .padding(
                        start = 16.dp,
                        top = 16.dp,
                        end = 16.dp,
                        bottom = when {
                            sparkline != null -> 42.dp
                            footer != null -> footerHeight
                            else -> 16.dp
                        },
                    ),
                verticalArrangement = if (!hasBottomSlot) Arrangement.SpaceBetween else Arrangement.Top,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        modifier = Modifier.size(22.dp),
                        shape = RoundedCornerShape(7.dp),
                        color = badgeColor.copy(alpha = 0.15f),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = badgeColor,
                            )
                        }
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelLarge,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(Modifier.height(8.dp))

                AnimatedContent(
                    targetState = value to unit,
                    contentKey = { it.second },
                    transitionSpec = AsteriskMotion.fadeThrough(unitFade),
                    modifier = Modifier.heightIn(min = with(LocalDensity.current) { 34.sp.toDp() }),
                    contentAlignment = Alignment.CenterStart,
                    label = "homeStatUnit",
                ) { (number, suffix) ->
                    BasicText(
                        text = buildAnnotatedString {
                            append(number ?: HomeUnavailableValue)
                            if (!suffix.isNullOrEmpty()) {
                                withStyle(
                                    SpanStyle(
                                        fontSize = 0.55.em,
                                        fontWeight = FontWeight.Medium,
                                        color = colorScheme.onSurfaceVariant,
                                    ),
                                ) { append(" $suffix") }
                            }
                        },
                        autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = 28.sp, stepSize = 2.sp),
                        maxLines = 1,
                        style = TextStyle(
                            color = if (number == null) colorScheme.onSurfaceVariant.copy(alpha = 0.60f) else colorScheme.onSurface,
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
            }

            sparkline?.invoke(this)
            footer?.invoke(this)
        }
    }
}

@Composable
private fun homeStatFooterLines(): Int = if (LocalDensity.current.fontScale > 1.15f) 2 else 1

@Composable
internal fun HomeStatCardFooter(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (text == HomeUnavailableValue) 0.60f else 1f),
        maxLines = homeStatFooterLines(),
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
    )
}

@Composable
internal fun HomeStatCard(
    title: String,
    icon: ImageVector,
    badgeColor: Color,
    compactValue: HomeCompactValue?,
    unitSuffix: String? = null,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    sparkline: (@Composable BoxScope.() -> Unit)? = null,
    footer: (@Composable BoxScope.() -> Unit)? = null,
) {
    HomeStatCard(
        title = title,
        icon = icon,
        badgeColor = badgeColor,
        value = compactValue?.number,
        unit = compactValue?.unit?.let { if (unitSuffix != null) "$it$unitSuffix" else it },
        enabled = enabled,
        onClick = onClick,
        modifier = modifier,
        sparkline = sparkline,
        footer = footer,
    )
}

@Composable
internal fun HomeSparkline(
    samples: List<Long>,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = LocalReduceMotion.current
    val bufferSize = HomeSparklineWindow + 1
    val visibleSamples = remember(samples) {
        val tail = samples.takeLast(bufferSize)
        if (tail.isEmpty() || tail.size >= bufferSize) {
            tail
        } else {
            List(bufferSize - tail.size) { 0L } + tail
        }
    }
    val windowMax = remember(visibleSamples) { visibleSamples.maxOrNull() ?: 0L }

    val scaleState = remember { mutableLongStateOf(maxOf(HomeSparklineMinScale, windowMax)) }
    // Glide continuously at constant speed across the measured sample cadence so the curve
    // flows smoothly instead of accelerating, braking, and pausing on every 1s tick.
    val slide = remember { Animatable(0f) }
    var hasInitialSamples by remember { mutableStateOf(false) }
    var lastSampleElapsedMillis by remember { mutableLongStateOf(0L) }
    var expanding by remember { mutableStateOf(false) }
    LaunchedEffect(samples, reduceMotion) {
        expanding = windowMax > scaleState.longValue
        scaleState.longValue = nextHomeSparklineScale(scaleState.longValue, windowMax)
        val now = SystemClock.elapsedRealtime()
        val measuredDuration = if (lastSampleElapsedMillis > 0L) {
            (now - lastSampleElapsedMillis).toInt().coerceIn(850, 1150)
        } else {
            1000
        }
        lastSampleElapsedMillis = now
        if (!hasInitialSamples) {
            hasInitialSamples = true
            return@LaunchedEffect
        }
        if (reduceMotion || visibleSamples.size < 2 || windowMax == 0L) {
            slide.snapTo(0f)
        } else {
            slide.snapTo(1f)
            slide.animateTo(0f, tween(measuredDuration, easing = LinearEasing))
        }
    }

    val animatedScale by animateFloatAsState(
        targetValue = scaleState.longValue.toFloat(),
        animationSpec = if (reduceMotion) snap() else tween(if (expanding) 180 else 850, easing = FastOutSlowInEasing),
        label = "sparklineScale",
    )

    val strokePath = remember { Path() }
    val fillPath = remember { Path() }
    val xs = remember { FloatArray(bufferSize) }
    val ys = remember { FloatArray(bufferSize) }
    val secants = remember { FloatArray(bufferSize) }
    val tangents = remember { FloatArray(bufferSize) }

    val fill = remember(color) {
        Brush.verticalGradient(
            0f to color.copy(alpha = 0.26f),
            0.6f to color.copy(alpha = 0.09f),
            1f to Color.Transparent,
        )
    }
    Canvas(modifier = modifier) {
        val top = 6.dp.toPx()
        // Keep the end dot clear of the card's bottom border and its 24dp rounded corner.
        val base = size.height - 11.dp.toPx()
        val xStart = 12.dp.toPx()
        val xEnd = size.width - 20.dp.toPx()

        val count = visibleSamples.size.coerceAtMost(bufferSize)
        if (windowMax == 0L || count < 2 || xEnd <= xStart) {
            drawLine(
                color = color.copy(alpha = 0.35f),
                start = Offset(xStart, base),
                end = Offset(xEnd, base),
                strokeWidth = 2.2.dp.toPx(),
                cap = StrokeCap.Round,
            )
            return@Canvas
        }

        val currentScale = animatedScale.coerceAtLeast(1f)
        val stepX = (xEnd - xStart) / (HomeSparklineWindow - 1)
        val slideProgress = slide.value.coerceIn(0f, 1f)
        val shift = slideProgress * stepX
        val lastIndex = count - 1
        val spanY = base - top

        for (i in 0 until count) {
            val fraction = (visibleSamples[i].toFloat() / currentScale).coerceIn(0f, 1f)
            xs[i] = xEnd - (lastIndex - i) * stepX + shift
            ys[i] = base - fraction * spanY
        }

        // Fritsch-Carlson monotone cubic Hermite tangents prevent overshoot below the baseline
        // while removing the staircase kinks of horizontal-tangent S-curves.
        for (i in 0 until lastIndex) {
            secants[i] = (ys[i + 1] - ys[i]) / stepX
        }
        tangents[0] = secants[0]
        tangents[lastIndex] = secants[lastIndex - 1]
        for (i in 1 until lastIndex) {
            val dPrev = secants[i - 1]
            val dNext = secants[i]
            tangents[i] = if (dPrev * dNext <= 0f) {
                0f
            } else {
                2f / (1f / dPrev + 1f / dNext)
            }
        }
        for (i in 0 until lastIndex) {
            val d = secants[i]
            if (d == 0f) {
                tangents[i] = 0f
                tangents[i + 1] = 0f
            } else {
                val a = tangents[i] / d
                val b = tangents[i + 1] / d
                val normSq = a * a + b * b
                if (normSq > 9f) {
                    val scale = 3f / kotlin.math.sqrt(normSq)
                    tangents[i] = scale * a * d
                    tangents[i + 1] = scale * b * d
                }
            }
        }

        val thirdStep = stepX / 3f
        strokePath.reset()
        strokePath.moveTo(xs[0], ys[0])
        for (i in 0 until lastIndex) {
            strokePath.cubicTo(
                xs[i] + thirdStep,
                ys[i] + tangents[i] * thirdStep,
                xs[i + 1] - thirdStep,
                ys[i + 1] - tangents[i + 1] * thirdStep,
                xs[i + 1],
                ys[i + 1],
            )
        }

        fillPath.reset()
        fillPath.addPath(strokePath)
        fillPath.lineTo(xs[lastIndex], size.height)
        fillPath.lineTo(xs[0], size.height)
        fillPath.close()

        clipRect(left = xStart, top = 0f, right = xEnd, bottom = size.height) {
            // Fade the area fill towards the card edge so it does not end in a hard block.
            drawPath(
                path = fillPath,
                brush = fill,
            )
            drawPath(
                path = strokePath,
                color = color,
                style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round),
            )
        }

        // Anchor the glowing endpoint dot horizontally at xEnd and evaluate the exact cubic
        // Hermite height at t = 1 - slideProgress so the dot rides the curve without twitching.
        val t = 1f - slideProgress
        val t2 = t * t
        val t3 = t2 * t
        val h00 = 2f * t3 - 3f * t2 + 1f
        val h10 = t3 - 2f * t2 + t
        val h01 = -2f * t3 + 3f * t2
        val h11 = t3 - t2
        val dotY = (
            h00 * ys[lastIndex - 1] +
                h10 * stepX * tangents[lastIndex - 1] +
                h01 * ys[lastIndex] +
                h11 * stepX * tangents[lastIndex]
            ).coerceIn(top, base)
        val anchorPoint = Offset(xEnd, dotY)
        drawCircle(
            color = color.copy(alpha = 0.20f),
            radius = 5.dp.toPx(),
            center = anchorPoint,
        )
        drawCircle(
            color = color,
            radius = 3.dp.toPx(),
            center = anchorPoint,
        )
    }
}

@Composable
internal fun HomeActiveOutboundCard(
    label: String,
    protocolLabel: String?,
    exitLocationLabel: String?,
    exitCountryCode: String?,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    running: Boolean = true,
    systemVpnMode: HomeSystemVpnMode = HomeSystemVpnMode.None,
    systemVpnInterface: String? = null,
) {
    val colorScheme = MaterialTheme.colorScheme
    val darkTheme = isInDarkTheme()
    val shape = AsteriskShapeTokens.PageCard
    val glass = homeGlassCardColors()
    val badgeColor by animateColorAsState(
        targetValue = when {
            !running -> colorScheme.onSurfaceVariant.copy(alpha = if (darkTheme) 0.16f else 0.12f)
            systemVpnMode == HomeSystemVpnMode.EndpointBypass -> if (!darkTheme) Color(0xFF0E9F8E) else Color(0xFF4FD1C5)
            systemVpnMode == HomeSystemVpnMode.VpnExit -> if (!darkTheme) Color(0xFF2563EB) else Color(0xFF60A5FA)
            systemVpnMode == HomeSystemVpnMode.VpnUpstream -> if (!darkTheme) Color(0xFF7C3AED) else Color(0xFFA78BFA)
            else -> if (!darkTheme) colorScheme.primary else colorScheme.primary.copy(alpha = 0.88f)
        },
        animationSpec = AsteriskMotion.effects(),
        label = "activeOutboundBadgeColor",
    )
    val badgeIconTint by animateColorAsState(
        targetValue = when {
            !running -> colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
            systemVpnMode == HomeSystemVpnMode.EndpointBypass -> if (!darkTheme) Color.White else Color(0xFF042F2E)
            systemVpnMode == HomeSystemVpnMode.VpnExit -> if (!darkTheme) Color.White else Color(0xFF0F172A)
            systemVpnMode == HomeSystemVpnMode.VpnUpstream -> if (!darkTheme) Color.White else Color(0xFF1E1B4B)
            else -> if (!darkTheme) Color.White else colorScheme.onPrimary
        },
        animationSpec = AsteriskMotion.effects(),
        label = "activeOutboundBadgeIconTint",
    )
    val primaryTitle = when (systemVpnMode) {
        HomeSystemVpnMode.EndpointBypass -> if (!systemVpnInterface.isNullOrBlank()) {
            stringResource(R.string.home_vpn_bypass_with_interface, systemVpnInterface)
        } else {
            stringResource(R.string.home_vpn_bypass)
        }
        HomeSystemVpnMode.VpnExit -> if (!systemVpnInterface.isNullOrBlank()) {
            stringResource(R.string.home_vpn_exit_with_interface, systemVpnInterface)
        } else {
            stringResource(R.string.home_vpn_exit)
        }
        HomeSystemVpnMode.VpnUpstream, HomeSystemVpnMode.None -> label
    }
    val baseHeader = stringResource(R.string.home_active_outbound)
    val subtitleText = when (systemVpnMode) {
        HomeSystemVpnMode.EndpointBypass -> if (label != HomeUnavailableValue) {
            "$baseHeader · ${stringResource(R.string.home_vpn_bypass_standby, label)}"
        } else {
            stringResource(R.string.home_active_outbound_bypassed)
        }
        HomeSystemVpnMode.VpnExit -> if (label != HomeUnavailableValue) {
            "$baseHeader · ${stringResource(R.string.home_vpn_exit_via, label)}"
        } else {
            stringResource(R.string.home_active_outbound_vpn_exit)
        }
        HomeSystemVpnMode.VpnUpstream -> {
            val upstreamTag = systemVpnInterface?.takeIf { it.isNotBlank() }?.let {
                stringResource(R.string.home_vpn_upstream_tag, it)
            }
            listOfNotNull(
                baseHeader,
                upstreamTag,
                protocolLabel?.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
        }
        HomeSystemVpnMode.None -> if (!protocolLabel.isNullOrBlank()) {
            "$baseHeader · $protocolLabel"
        } else {
            baseHeader
        }
    }

    val interaction = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        modifier = modifier
            .homeCardPress(interaction)
            .border(width = 1.dp, brush = glass.border, shape = shape)
            .semantics { role = Role.Button },
        shape = shape,
        color = glass.container,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 50.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                modifier = Modifier.size(26.dp),
                shape = RoundedCornerShape(8.dp),
                color = badgeColor,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (systemVpnMode != HomeSystemVpnMode.None) Icons.Rounded.VpnLock else Icons.Rounded.Public,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = badgeIconTint,
                    )
                }
            }
            BoxWithConstraints(modifier = Modifier.weight(1f)) {
                val titleStyle = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                val subtitleStyle = MaterialTheme.typography.labelSmall
                val locationStyle = MaterialTheme.typography.labelMedium
                val measurer = rememberTextMeasurer()
                val locationLimit = maxWidth * 0.4f
                val density = LocalDensity.current
                val location = exitLocationLabel?.let { full ->
                    val country = exitCountryCode?.takeIf { it.isNotBlank() && it != full } ?: return@let full
                    val textWidth = maxOf(
                        measurer.measure(primaryTitle, titleStyle).size.width,
                        measurer.measure(subtitleText, subtitleStyle).size.width,
                    )
                    val locationWidth = measurer.measure(full, locationStyle).size.width
                    val available = with(density) {
                        minOf(locationLimit.roundToPx(), constraints.maxWidth - textWidth - 12.dp.roundToPx())
                    }
                    if (locationWidth <= available) full else country
                }
                Crossfade(
                    targetState = Triple(subtitleText, primaryTitle, location),
                    animationSpec = AsteriskMotion.effects(),
                    label = "activeOutbound",
                ) { (subtitle, title, place) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = subtitle,
                                style = subtitleStyle,
                                color = colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = title,
                                style = titleStyle,
                                color = colorScheme.onSurface.copy(alpha = if (running) 1f else 0.78f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (place != null) {
                            Text(
                                text = place,
                                style = locationStyle,
                                color = colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .widthIn(max = locationLimit)
                                    .clearAndSetSemantics { contentDescription = exitLocationLabel ?: place },
                            )
                        }
                    }
                }
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = colorScheme.onSurfaceVariant.copy(alpha = if (darkTheme) 0.62f else 0.54f),
            )
        }
    }
}

@Composable
internal fun HomeInfoStrip(
    resourceText: String,
    runModeText: String,
    runModeDetail: String?,
    enabled: Boolean,
    onResourceClick: () -> Unit,
    onRunModeClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val darkTheme = isInDarkTheme()
    val shape = AsteriskShapeTokens.PageCard
    val glass = homeGlassCardColors()

    Surface(
        modifier = modifier
            .border(width = 1.dp, brush = glass.border, shape = shape),
        shape = shape,
        color = glass.container,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val resourceInteraction = remember { MutableInteractionSource() }
            val resourceLabel = stringResource(R.string.home_monitor_resource)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .homeCardPress(resourceInteraction)
                    .clickable(
                        interactionSource = resourceInteraction,
                        indication = LocalIndication.current,
                        enabled = enabled,
                        role = Role.Button,
                        onClick = onResourceClick,
                    )
                    .defaultMinSize(minHeight = 48.dp)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = resourceLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = resourceText,
                            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.Medium,
                            color = if (resourceText == HomeUnavailableValue) colorScheme.onSurfaceVariant else colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = colorScheme.onSurfaceVariant.copy(alpha = if (darkTheme) 0.62f else 0.54f),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .padding(vertical = 8.dp)
                    .background(colorScheme.outlineVariant.copy(alpha = if (darkTheme) 0.65f else 0.55f)),
            )

            val runModeInteraction = remember { MutableInteractionSource() }
            val runModeTitle = stringResource(R.string.settings_run_mode)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .homeCardPress(runModeInteraction)
                    .clickable(
                        interactionSource = runModeInteraction,
                        indication = LocalIndication.current,
                        enabled = enabled,
                        role = Role.Button,
                        onClick = onRunModeClick,
                    )
                    .defaultMinSize(minHeight = 48.dp)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = runModeTitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val runModeDetailStyle = MaterialTheme.typography.labelMedium
                        Text(
                            // The eBPF local data_plane trails the mode in a smaller, muted span and wraps onto the
                            // second line on narrow cells or large font scales.
                            text = buildAnnotatedString {
                                append(runModeText)
                                if (runModeDetail != null) {
                                    withStyle(
                                        SpanStyle(
                                            fontSize = runModeDetailStyle.fontSize,
                                            fontWeight = FontWeight.Normal,
                                            color = colorScheme.onSurfaceVariant,
                                        ),
                                    ) {
                                        append(" · ")
                                        append(runModeDetail)
                                    }
                                }
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = colorScheme.onSurfaceVariant.copy(alpha = if (darkTheme) 0.62f else 0.54f),
                    )
                }
            }
        }
    }
}

@Composable
internal fun homeResourceSummary(monitoringState: HomeMonitoringOverviewState): String {
    if (!monitoringState.serviceRunning) return stringResource(R.string.home_value_unavailable)
    val cpu = monitoringState.resourceCpuPercent
        ?.let { value -> String.format(Locale.ROOT, "%.1f%%", value) }
        ?: stringResource(R.string.home_value_unavailable)
    val memory = monitoringState.resourceMemoryBytes
        ?.toReadableBytes()
        ?: stringResource(R.string.home_value_unavailable)
    return stringResource(R.string.home_resource_summary, cpu, memory)
}

@Composable
internal fun runModeLabel(runMode: Int): String {
    return stringResource(
        when (runMode) {
            RunModeTun -> R.string.settings_run_mode_tun
            RunModeEbpf -> R.string.settings_run_mode_ebpf
            else -> R.string.settings_run_mode_ebpf
        },
    )
}

internal fun runModeDataPlane(runMode: Int, ebpfLocalDataPlane: String): String? =
    if (runMode == RunModeTun) null else ebpfLocalDataPlane.normalizedEbpfLocalDataPlane()
