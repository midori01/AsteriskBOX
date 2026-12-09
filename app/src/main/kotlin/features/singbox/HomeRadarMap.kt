// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.singbox

import android.content.Context
import android.graphics.Bitmap
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.animation.animateColor
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.LocalHomeRadarCache
import app.R
import features.home.HomeProxyCountryFlow
import features.home.HomeSystemVpnMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ui.isInDarkTheme
import ui.theme.LocalReduceMotion
import java.io.BufferedInputStream
import java.io.DataInputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

internal class HomeCountryVector(
    val iso: String,
    val centerLat: Float,
    val centerLon: Float,
    val preferredZoom: Float,
    val rings: Array<HomeMapRing>,
)

internal class HomeMapRing(val xyz: FloatArray) {
    val centerX: Float
    val centerY: Float
    val centerZ: Float
    val radius: Float

    init {
        var x = 0f
        var y = 0f
        var z = 0f
        for (i in xyz.indices step 3) {
            x += xyz[i]
            y += xyz[i + 1]
            z += xyz[i + 2]
        }
        val length = sqrt(x * x + y * y + z * z).coerceAtLeast(1e-6f)
        centerX = x / length
        centerY = y / length
        centerZ = z / length
        var minDot = 1f
        for (i in xyz.indices step 3) {
            minDot = minOf(minDot, centerX * xyz[i] + centerY * xyz[i + 1] + centerZ * xyz[i + 2])
        }
        radius = acos(minDot.coerceAtLeast(-1f))
    }
}

internal class HomeWorldMapData(
    val countries: List<HomeCountryVector>,
    val byIso: Map<String, HomeCountryVector>,
) {
    // For unit vectors, atan2(hypot(x, y), z) = acos(z). Clipped points use regionalScale.
    val unitScale = FloatArray((0.99 * ScaleResolution).toInt() + 1) { i ->
        val z = i.toDouble() / ScaleResolution
        (acos(z) / (PI / 2) / sqrt(1.0 - z * z)).toFloat()
    }

    // Inverse of regionalScale on a fixed, camera-relative grid. The fourth value feathers the limb.
    val illuminationGrid = FloatArray(TwilightSize * TwilightSize * 4).apply {
        for (i in 0 until TwilightSize * TwilightSize) {
            val x = (2f * (i % TwilightSize) + 1f) / TwilightSize - 1f
            val y = (2f * (i / TwilightSize) + 1f) / TwilightSize - 1f
            val radius = hypot(x, y)
            val angle = radius * HALF_PI_F
            val z = cos(angle)
            if (z <= 0.16f) continue
            val xy = sin(angle) * if (z > 0.99f) 0.99f / z else 1f
            val radial = xy / radius
            this[i * 4] = x * radial
            this[i * 4 + 1] = y * radial
            this[i * 4 + 2] = sqrt(1f - xy * xy)
            val edge = ((z - 0.16f) / 0.22f).coerceIn(0f, 1f)
            this[i * 4 + 3] = edge * edge * (3f - 2f * edge)
        }
    }
}

internal object HomeWorldMapRepository {
    private val loader = Dispatchers.IO.limitedParallelism(1)

    @Volatile
    private var cached: HomeWorldMapData? = null

    fun peekCached(): HomeWorldMapData? = cached

    suspend fun load(context: Context): HomeWorldMapData {
        cached?.let { return it }
        val appContext = context.applicationContext
        return withContext(loader) {
            cached?.let { return@withContext it }
            DataInputStream(BufferedInputStream(appContext.resources.openRawResource(R.raw.world_map))).use { input ->
                val count = input.readShort().toInt()
                val countries = ArrayList<HomeCountryVector>(count)
                val byIso = HashMap<String, HomeCountryVector>(count * 2)
                val isoBytes = ByteArray(2)
                repeat(count) {
                    input.readFully(isoBytes)
                    val iso = String(isoBytes, Charsets.US_ASCII)
                    val centerLat = input.readShort() / 100f
                    val centerLon = input.readShort() / 100f
                    val preferredZoom = input.readShort() / 100f
                    val ringCount = input.readShort().toInt()
                    val rings = Array(ringCount) {
                        val ptCount = input.readShort().toInt()
                        val xyz = FloatArray(ptCount * 3)
                        for (i in 0 until ptCount) {
                            val lat = input.readShort() / 100f * DEG_TO_RAD
                            val lon = input.readShort() / 100f * DEG_TO_RAD
                            val cosLat = cos(lat)
                            xyz[i * 3] = cosLat * cos(lon)
                            xyz[i * 3 + 1] = cosLat * sin(lon)
                            xyz[i * 3 + 2] = sin(lat)
                        }
                        HomeMapRing(xyz)
                    }
                    val entry = HomeCountryVector(
                        iso = iso,
                        centerLat = centerLat,
                        centerLon = centerLon,
                        preferredZoom = preferredZoom,
                        rings = rings,
                    )
                    countries += entry
                    byIso[iso] = entry
                }
                HomeWorldMapData(countries, byIso).also { cached = it }
            }
        }
    }
}

@Composable
internal fun rememberHomeWorldMapData(context: Context): HomeWorldMapData? =
    produceState<HomeWorldMapData?>(
        initialValue = HomeWorldMapRepository.peekCached(),
        key1 = context.applicationContext,
    ) {
        if (value == null) {
            value = HomeWorldMapRepository.load(context)
        }
    }.value

internal data class RadarDestination(val country: String, val city: String?) {
    fun matches(flow: HomeProxyCountryFlow) =
        country == flow.countryCode && (city == null || city == flow.city)
}

/**
 * Interactive drag controller for [HomeRadarMapBackdrop]. Dragging pans the azimuthal
 * projection across the globe while gently zooming out so trans-continental flow arcs
 * come into view; releasing springs smoothly back to the active exit location.
 */
internal class HomeRadarMapCameraController {
    var exploring by mutableStateOf(false)
        private set
    var exploreZoom by mutableFloatStateOf(1.18f)
        private set
    var selected by mutableStateOf<RadarDestination?>(null)
    var destinationAt: (Offset) -> RadarDestination? = { null }

    companion object {
        val Saver = listSaver<HomeRadarMapCameraController, Any?>(
            save = {
                listOf(it.exploring, it.dragLat, it.dragLon, it.exploreZoom, it.selected?.country, it.selected?.city)
            },
            restore = { values ->
                HomeRadarMapCameraController().apply {
                    if (values[0] as Boolean) {
                        exploring = true
                        isDragging = true
                        useDragCenter = true
                        dragLat = values[1] as Float
                        dragLon = values[2] as Float
                        exploreZoom = values[3] as Float
                    }
                    selected = (values[4] as String?)?.let { RadarDestination(it, values[5] as String?) }
                }
            },
        )
    }

    fun toggleExplore() {
        if (exploring) {
            exploring = false
            endDrag()
        } else {
            startDrag()
            exploring = isDragging
            exploreZoom = 1.18f
        }
    }

    fun zoomBy(factor: Float) {
        exploreZoom = (exploreZoom * factor).coerceIn(1f, 6f)
    }

    var isDragging by mutableStateOf(false)
        private set
    var dragLat by mutableFloatStateOf(0f)
        private set
    var dragLon by mutableFloatStateOf(0f)
        private set
    var useDragCenter by mutableStateOf(false)
        internal set
    internal var currentZoomProvider: () -> Float = { 2.5f }
    internal var animatedCenterProvider: () -> Pair<Float, Float> = { 0f to 0f }
    internal var mapRadiusPx = 0f
    internal var releaseVelocity = Offset.Zero
        private set
    private val degreesPerPx get() = 90f / (currentZoomProvider() * mapRadiusPx)

    fun startDrag() {
        if (mapRadiusPx <= 0f) return
        if (!useDragCenter) {
            val (lat, lon) = animatedCenterProvider()
            dragLat = lat
            dragLon = lon
        }
        releaseVelocity = Offset.Zero
        useDragCenter = true
        isDragging = true
    }

    fun dragBy(dxPx: Float, dyPx: Float) {
        if (!isDragging) return
        val scale = degreesPerPx
        val cosLat = cos(dragLat * DEG_TO_RAD).coerceAtLeast(0.32f)
        dragLon = wrapLongitude(dragLon - dxPx * scale / cosLat)
        dragLat = (dragLat + dyPx * scale).coerceIn(-72f, 72f)
    }

    fun endDrag(velocity: Offset = Offset.Zero) {
        if (!isDragging) return
        val scale = degreesPerPx
        val cosLat = cos(dragLat * DEG_TO_RAD).coerceAtLeast(0.32f)
        val latVelocity = (velocity.y * scale).coerceIn(-360f, 360f)
        releaseVelocity = Offset(
            (-velocity.x * scale / cosLat).coerceIn(-360f, 360f),
            if ((dragLat <= -72f && latVelocity < 0f) || (dragLat >= 72f && latVelocity > 0f)) 0f else latVelocity,
        )
        isDragging = false
    }
}

@Composable
internal fun rememberHomeRadarMapCameraController(): HomeRadarMapCameraController =
    rememberSaveable(saver = HomeRadarMapCameraController.Saver) { HomeRadarMapCameraController() }

private fun wrapLongitude(lon: Float): Float = ((lon + 180f) % 360f + 360f) % 360f - 180f

internal fun formatRadarCenter(lat: Float, lon: Float): String {
    val latCenti = (lat * 100f).roundToInt()
    val lonCenti = (wrapLongitude(lon) * 100f).roundToInt().let { if (it == -18000) 18000 else it }
    return "${centiDegrees(latCenti)}${if (latCenti >= 0) 'N' else 'S'}   " +
        "${centiDegrees(lonCenti)}${if (lonCenti >= 0) 'E' else 'W'}"
}

private fun centiDegrees(value: Int): String =
    abs(value).let { "${it / 100}.${(it % 100).toString().padStart(2, '0')}°" }

/**
 * Full-bleed vector map backdrop drawn directly over [HomeHeroBackground] so coastlines extend
 * seamlessly behind the transparent status bar without any circular edge cut-off.
 * Also renders animated directional geodesic flow arcs for active proxied connections.
 */
@Composable
internal fun HomeRadarMapBackdrop(
    worldMapData: HomeWorldMapData?,
    centerOffset: () -> Offset,
    outerRadiusPx: () -> Float,
    visible: Boolean,
    exploreFraction: () -> Float,
    hintBounds: () -> Rect,
    hudWidth: () -> Float,
    hudBottomY: () -> Float = { Float.NaN },
    requestsPaneEdge: Float,
    running: Boolean,
    systemVpnMode: HomeSystemVpnMode,
    exitCountryCode: String?,
    exitLatitude: Double?,
    exitLongitude: Double?,
    proxyFlows: List<HomeProxyCountryFlow> = emptyList(),
    cameraController: HomeRadarMapCameraController? = null,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val darkTheme = isInDarkTheme()
    val reduceMotion = LocalReduceMotion.current
    val activeCountryVector = remember(worldMapData, exitCountryCode) {
        exitCountryCode?.let { code -> worldMapData?.byIso?.get(code) }
    }
    val target = remember(activeCountryVector, exitLatitude, exitLongitude) {
        activeCountryVector?.let {
            RadarFlowOrigin(it.iso, exitLatitude?.toFloat() ?: it.centerLat, exitLongitude?.toFloat() ?: it.centerLon)
        }
    }
    val visibleFlows = remember(running, proxyFlows, exitCountryCode, worldMapData) {
        if (!running || worldMapData == null || exitCountryCode == null || proxyFlows.isEmpty()) {
            emptyList()
        } else {
            proxyFlows.filter { flow -> worldMapData.byIso[flow.countryCode] != null }
        }
    }
    val mapCache = LocalHomeRadarCache.current
    val mapAlpha by animateFloatAsState(
        targetValue = if (activeCountryVector != null) 1f else 0f,
        animationSpec = if (reduceMotion) snap() else tween(700, easing = FastOutSlowInEasing),
        label = "heroMapAlpha",
    )
    var renderTarget by remember { mutableStateOf(target) }
    LaunchedEffect(target) {
        if (target == null) snapshotFlow { mapAlpha }.first { it == 0f }
        renderTarget = target
    }
    val mapVisible by remember { derivedStateOf { mapAlpha > 0.05f } }
    val runningFraction by animateFloatAsState(
        targetValue = if (running) 1f else 0f,
        animationSpec = if (reduceMotion) snap() else tween(HeroStateTransitionMillis, easing = FastOutSlowInEasing),
        label = "heroMapRunning",
    )
    val strokeBase = if (darkTheme) Color.White else lerp(Color.White, colorScheme.primary, 0.42f)
    val vpnColors = updateTransition(systemVpnMode, label = "heroMapVpnColors")
    val vpnColorSpec = if (reduceMotion) {
        snap<Color>()
    } else {
        tween<Color>(HeroStateTransitionMillis, easing = FastOutSlowInEasing)
    }
    val stoppedFill by vpnColors.animateColor(
        transitionSpec = { vpnColorSpec },
    ) { it.radarTint(strokeBase).copy(alpha = 0.11f) }
    val runningFill by vpnColors.animateColor(
        transitionSpec = { vpnColorSpec },
    ) {
        when {
            it != HomeSystemVpnMode.None -> it.radarTint(strokeBase).copy(alpha = 0.22f)
            darkTheme -> Color(0xFFDCC8FF).copy(alpha = 0.23f)
            else -> lerp(Color.White, colorScheme.primary, 0.16f).copy(alpha = 0.24f)
        }
    }
    val stoppedStroke by vpnColors.animateColor(
        transitionSpec = { vpnColorSpec },
    ) { it.radarStroke(strokeBase.copy(alpha = 0.30f), 0.34f) }
    val runningStroke by vpnColors.animateColor(
        transitionSpec = { vpnColorSpec },
    ) { it.radarStroke(strokeBase.copy(alpha = if (darkTheme) 0.64f else 0.58f), 0.68f) }
    val stoppedPin by vpnColors.animateColor(
        transitionSpec = { vpnColorSpec },
    ) { it.radarTint(Color.White) }
    val runningPin by vpnColors.animateColor(
        transitionSpec = { vpnColorSpec },
    ) { it.radarTint(if (darkTheme) Color(0xFF7CF29C) else colorScheme.primary) }
    val isDragging = cameraController?.isDragging == true
    val exploring = cameraController?.exploring == true
    val targetLat = target?.lat ?: exitLatitude?.toFloat()
    val targetLon = target?.lon ?: exitLongitude?.toFloat()
    val targetZoom = activeCountryVector?.preferredZoom ?: 3.2f
    val camLatAnim = remember { Animatable(targetLat ?: 0f) }
    val camLonAnim = remember { Animatable(targetLon ?: 0f) }
    val camZoomAnim = remember { Animatable(targetZoom) }
    var hasMapTarget by remember { mutableStateOf(targetLat != null && targetLon != null) }

    if (cameraController != null) {
        cameraController.destinationAt = mapCache::destinationAt
        cameraController.currentZoomProvider = {
            if (cameraController.exploring) cameraController.exploreZoom else camZoomAnim.value
        }
        cameraController.animatedCenterProvider = { camLatAnim.value.coerceIn(-90f, 90f) to camLonAnim.value }
    }

    LaunchedEffect(isDragging, exploring, activeCountryVector, targetLat, targetLon, reduceMotion, cameraController) {
        if (cameraController != null && exploring) {
            snapshotFlow { cameraController.exploreZoom }.collect { camZoomAnim.snapTo(it) }
            return@LaunchedEffect
        }
        if (isDragging) {
            if (reduceMotion) camZoomAnim.snapTo(1.18f)
            else camZoomAnim.animateTo(1.18f, tween(320, easing = FastOutSlowInEasing))
            return@LaunchedEffect
        }
        val releaseVelocity = if (cameraController?.useDragCenter == true) {
            camLatAnim.snapTo(cameraController.dragLat)
            camLonAnim.snapTo(cameraController.dragLon)
            if (cameraController.isDragging) return@LaunchedEffect
            cameraController.useDragCenter = false
            cameraController.releaseVelocity
        } else {
            Offset.Zero
        }
        val lat = targetLat ?: return@LaunchedEffect
        val lon = targetLon ?: return@LaunchedEffect
        val zoom = activeCountryVector?.preferredZoom ?: return@LaunchedEffect
        if (!hasMapTarget || reduceMotion) {
            hasMapTarget = true
            camLatAnim.snapTo(lat)
            camLonAnim.snapTo(lon)
            camZoomAnim.snapTo(zoom)
            return@LaunchedEffect
        }
        val destLon = camLonAnim.value + wrapLongitude(lon - camLonAnim.value)
        val springSpec = spring<Float>(dampingRatio = 0.80f, stiffness = 175f)
        coroutineScope {
            launch { camLatAnim.animateTo(lat, springSpec, initialVelocity = releaseVelocity.y) }
            launch { camLonAnim.animateTo(destLon, springSpec, initialVelocity = releaseVelocity.x) }
            launch { camZoomAnim.animateTo(zoom, springSpec) }
        }
        camLonAnim.snapTo(wrapLongitude(camLonAnim.value))
    }

    var trackedFlows by remember {
        val cached = mapCache.cachedProxyFlows
        mutableStateOf(if (cached.matches(visibleFlows)) cached else cached.filter { it.present && it.flow in visibleFlows })
    }
    var flowOrigin by remember { mutableStateOf(target) }
    LaunchedEffect(running, visibleFlows, mapVisible, reduceMotion, target) {
        if (!running) {
            snapshotFlow { runningFraction <= 0f }.first { it }
            trackedFlows = emptyList()
            flowOrigin = null
        } else {
            if (target != null) flowOrigin = target
            val fades = mapVisible && !reduceMotion
            if (trackedFlows.matches(visibleFlows) && (fades || trackedFlows.all { it.visibility == 1f })) return@LaunchedEffect
            val pending = visibleFlows.associateByTo(LinkedHashMap()) { flow ->
                when {
                    !flow.city.isNullOrBlank() -> "${flow.countryCode}:${flow.city}"
                    flow.latitude != null && flow.longitude != null ->
                        "${flow.countryCode}:${(flow.latitude * 2f).toInt()},${(flow.longitude * 2f).toInt()}"
                    else -> flow.countryCode
                }
            }
            trackedFlows = buildList {
                for (previous in trackedFlows) {
                    val current = pending.remove(previous.key)
                    if (current == previous.flow && previous.present && (fades || previous.visibility == 1f)) {
                        add(previous)
                    } else if (current != null) {
                        add(RadarFlow(previous.key, current, true, if (fades) previous.visibility else 1f))
                    } else if (fades && previous.visibility > 0f) {
                        add(RadarFlow(previous.key, previous.flow, false, previous.visibility))
                    }
                }
                for ((key, flow) in pending) {
                    add(RadarFlow(key, flow, true, if (fades) 0f else 1f))
                }
            }
        }
    }
    var solarMinute by remember { mutableLongStateOf(System.currentTimeMillis() / 60_000L) }
    LaunchedEffect(visible, mapVisible) {
        while (visible && mapVisible) {
            val now = System.currentTimeMillis()
            solarMinute = now / 60_000L
            delay(60_000L - now % 60_000L)
        }
    }
    var flowClockNanos by rememberSaveable { mutableLongStateOf(0L) }
    val animateFlows = visible && running && mapVisible && !reduceMotion && trackedFlows.isNotEmpty()
    LaunchedEffect(animateFlows, trackedFlows, mapCache.hasMovingArcs) {
        if (!animateFlows) return@LaunchedEffect
        if (!mapCache.hasMovingArcs && trackedFlows.all { it.present && it.visibility == 1f }) return@LaunchedEffect
        var lastNanos = System.nanoTime()
        do {
            withFrameNanos { nowNanos ->
                val elapsed = (nowNanos - lastNanos).coerceIn(0L, 50_000_000L)
                lastNanos = nowNanos
                val fadeStep = elapsed / 400_000_000f
                var needsPruning = false
                for (flow in trackedFlows) {
                    flow.visibility = if (flow.present) (flow.visibility + fadeStep).coerceAtMost(1f)
                    else (flow.visibility - fadeStep).coerceAtLeast(0f)
                    if (!flow.present && flow.visibility == 0f) needsPruning = true
                }
                if (needsPruning) trackedFlows = trackedFlows.filter { it.present || it.visibility > 0f }
                flowClockNanos += elapsed
            }
        } while (mapCache.hasMovingArcs || trackedFlows.any { !it.present || it.visibility < 1f })
    }

    val fadeWidth = with(LocalDensity.current) { 64.dp.toPx() }
    val direction = LocalLayoutDirection.current
    val paneFade = remember(requestsPaneEdge, fadeWidth, direction) {
        if (requestsPaneEdge.isNaN()) null else Brush.horizontalGradient(
            colors = listOf(Color.Black, Color.Transparent),
            startX = requestsPaneEdge + if (direction == LayoutDirection.Ltr) -fadeWidth else fadeWidth,
            endX = requestsPaneEdge,
        )
    }
    Spacer(
        modifier = modifier.drawBehind {
            val center = centerOffset()
            val radius = outerRadiusPx()
            if (center.isUnspecified || radius <= 0f) return@drawBehind
            val mapRadius = radius * 0.85f * 1.18f
            cameraController?.mapRadiusPx = mapRadius
            val world = worldMapData ?: return@drawBehind
            val active = target ?: renderTarget ?: return@drawBehind
            val draggingCamera = cameraController?.takeIf { it.useDragCenter }
            val runningAmount = runningFraction
            val beaconOffset = mapCache.draw(
                scope = this,
                world = world,
                solarMinute = solarMinute,
                activeIso = active.country,
                camLat = draggingCamera?.dragLat ?: camLatAnim.value.coerceIn(-90f, 90f),
                camLon = draggingCamera?.dragLon ?: camLonAnim.value,
                zoom = camZoomAnim.value,
                exitLat = active.lat,
                exitLon = active.lon,
                centerOffset = center,
                outerRadius = radius,
                mapRadius = mapRadius,
                hudBottomY = hudBottomY(),
                paneFade = paneFade,
                hintBounds = hintBounds(),
                hudWidth = hudWidth(),
                mapAlpha = mapAlpha,
                runningFraction = runningAmount,
                darkTheme = darkTheme,
                strokeBase = strokeBase,
                activeFill = lerp(stoppedFill, runningFill, runningAmount),
                activeStroke = lerp(stoppedStroke, runningStroke, runningAmount),
                primaryColor = colorScheme.primary,
                proxyFlows = trackedFlows,
                flowOrigin = flowOrigin,
                flowClockMillis = flowClockNanos / 1_000_000L,
                dragExploreFraction = exploreFraction(),
                selected = cameraController?.selected,
                reduceMotion = reduceMotion,
            )
            if (beaconOffset != null && mapAlpha > 0.05f) {
                val pinColor = lerp(stoppedPin, runningPin, runningAmount)
                drawCircle(
                    color = pinColor.copy(alpha = (0.26f + 0.30f * runningAmount) * mapAlpha),
                    radius = 10.dp.toPx(),
                    center = beaconOffset,
                    style = Stroke(width = 1.2.dp.toPx()),
                )
                drawCircle(
                    color = Color.White.copy(alpha = (0.58f + 0.34f * runningAmount) * mapAlpha),
                    radius = 3.dp.toPx(),
                    center = beaconOffset,
                )
            }
        },
    )
}

private fun HomeSystemVpnMode.radarTint(default: Color): Color = when (this) {
    HomeSystemVpnMode.EndpointBypass -> Color(0xFF5EEAD4)
    HomeSystemVpnMode.VpnExit -> Color(0xFF60A5FA)
    HomeSystemVpnMode.VpnUpstream -> Color(0xFFA78BFA)
    HomeSystemVpnMode.None -> default
}

private fun HomeSystemVpnMode.radarStroke(default: Color, alpha: Float): Color = when (this) {
    HomeSystemVpnMode.EndpointBypass -> Color(0xFF99F6E4).copy(alpha = alpha)
    HomeSystemVpnMode.VpnExit -> Color(0xFF93C5FD).copy(alpha = alpha)
    HomeSystemVpnMode.VpnUpstream -> Color(0xFFC4B5FD).copy(alpha = alpha)
    HomeSystemVpnMode.None -> default
}

internal data class RadarFlowOrigin(val country: String, val lat: Float, val lon: Float)

internal class RadarFlow(
    val key: String,
    val flow: HomeProxyCountryFlow,
    val present: Boolean,
    var visibility: Float,
) {
    val seed = key.hashCode().toLong() and 0xffffffffL
}

private fun List<RadarFlow>.matches(flows: List<HomeProxyCountryFlow>): Boolean =
    size == flows.size && all { it.present && it.flow in flows }

private class CachedFlowArc(
    val state: RadarFlow,
    val hotColor: Color,
    val cityLabel: RadarLabel?,
    val local: Boolean,
) {
    val path = Path()
    val xyz = FloatArray((FlowArcSampleSteps + 1) * 3)
    val xs = FloatArray(FlowArcSampleSteps + 1)
    val ys = FloatArray(FlowArcSampleSteps + 1)
    val ts = FloatArray(FlowArcSampleSteps + 1)
    var pointCount = 0
    var endOffset: Offset? = null
    var brushes: FlowArcBrushes? = null
    var moving = false
    lateinit var label: RadarLabel
    val labelMembers = ArrayList<RadarFlow>()
    var labelStrength = 0f
    val labelAlpha: Float
        get() {
            var visibility = state.visibility
            for (i in labelMembers.indices) visibility = maxOf(visibility, labelMembers[i].visibility)
            return visibility * labelStrength
        }
    val flow = state.flow
    val cycleMillis = 2150L + (state.seed % 4L) * 400L
    val phaseMillis = (state.seed / 4L) % cycleMillis

    fun pointAt(t: Float, segment: Int): Offset {
        val fraction = (t - ts[segment]) / (ts[segment + 1] - ts[segment])
        return Offset(
            xs[segment] + (xs[segment + 1] - xs[segment]) * fraction,
            ys[segment] + (ys[segment + 1] - ys[segment]) * fraction,
        )
    }
}

private class FlowArcBrushes(baseColor: Color, hotColor: Color) {
    val baseShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(
            hotColor.copy(alpha = 0.44f).toArgb(),
            baseColor.copy(alpha = 0.34f).toArgb(),
            baseColor.copy(alpha = 0.14f).toArgb(),
        ),
        floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
    )
    val base = ShaderBrush(baseShader)

    val cometShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(
            hotColor.copy(alpha = 0f).toArgb(),
            hotColor.copy(alpha = 0.74f).toArgb(),
            Color.White.copy(alpha = 0.96f).toArgb(),
        ),
        floatArrayOf(0f, 0.72f, 1f), Shader.TileMode.CLAMP,
    )
    val comet = ShaderBrush(cometShader)
    val headShader = RadialGradient(
        0f, 0f, 1f,
        intArrayOf(
            Color.White.copy(alpha = 0.92f).toArgb(),
            hotColor.copy(alpha = 0.46f).toArgb(),
            Color.Transparent.toArgb(),
        ),
        floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP,
    )
    val head = ShaderBrush(headShader)
}

private class RadarLabel(val text: String, paint: TextPaint) {
    val width = paint.measureText(text)
    private val separator = text.lastIndexOf(" · ")
    private val nameWidth = if (separator < 0) width else paint.measureText(text, 0, separator)

    fun draw(canvas: android.graphics.Canvas, x: Float, y: Float, paint: TextPaint, alpha: Float) {
        paint.color = Color.White.copy(alpha = alpha).toArgb()
        if (separator < 0) {
            canvas.drawText(text, x, y, paint)
        } else {
            canvas.drawText(text, 0, separator, x, y, paint)
            paint.color = Color.White.copy(alpha = alpha * 0.86f).toArgb()
            canvas.drawText(text, separator, text.length, x + nameWidth, y, paint)
        }
    }
}

private class PlacedFlowLabel {
    val rect = RectF()
    lateinit var arc: CachedFlowArc
    val label get() = arc.label
    var anchor = Offset.Zero
    val mergedLabels = ArrayList<CachedFlowArc>(4)
    var stackedLines = 0
    var suffix: RadarLabel? = null

    fun mergedAlpha(start: Int): Float {
        var alpha = 0f
        for (i in start until mergedLabels.size) alpha = maxOf(alpha, mergedLabels[i].labelAlpha)
        return alpha
    }
}

private const val MaxStackedFlowLabelLines = 4

/**
 * Reuses projected Compose [Path] geometry across 60fps radar sweep and flow comet frames
 * with independent invalidation for the map and flows.
 */
internal class HomeRadarMapCache {
    var hasMovingArcs by mutableStateOf(false)
        private set
    private val twilight = RadarTwilight()
    private val graticulePath = Path()
    private val neighborPath = Path()
    private val countryPaths = HashMap<String, Path>()
    private val cometPath = Path()
    private val shaderMatrix = Matrix()
    private val layerPaint = Paint()
    private val labelTextPaint = TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        fontFeatureSettings = "tnum"
    }
    private val placedLabels = ArrayList<PlacedFlowLabel>(10)
    private var hitRadius = 0f
    private var hasLabels = false

    fun destinationAt(relative: Offset): RadarDestination? {
        if (!hasLabels) return null
        val point = relative + labelCenter
        var best: CachedFlowArc? = null
        var distance = Float.POSITIVE_INFINITY
        for (i in 0 until placedCount) {
            val placed = placedLabels[i]
            val rect = placed.rect
            val dx = abs(point.x - rect.centerX())
            val dy = abs(point.y - rect.centerY())
            if (dx > maxOf(hitRadius, rect.width() / 2) || dy > maxOf(hitRadius, rect.height() / 2)) continue
            val d = if (rect.contains(point.x, point.y)) 0f else dx * dx + dy * dy
            if (d >= distance) continue
            val line = ((point.y - rect.top) / rect.height() * (placed.stackedLines + 1)).toInt()
                .coerceIn(0, placed.stackedLines)
            if (line == MaxStackedFlowLabelLines - 1 && placed.mergedLabels.size >= MaxStackedFlowLabelLines) continue
            val arc = if (line == 0) placed.arc else placed.mergedLabels[line - 1]
            if (arc.labelAlpha <= 0f) continue
            best = arc
            distance = d
        }
        val arc = best ?: return null
        return RadarDestination(arc.flow.countryCode, arc.flow.city.takeIf { arc.labelMembers.isEmpty() })
    }

    private var placedCount = 0
    private var labelCenter = Offset.Unspecified
    private var labelSize = Size.Zero
    private var labelRadius = 0f
    private var labelExplore = 0f
    private var labelDensity = 0f
    private var labelCities = false
    private val labelRect = RectF()
    private var hintReservation = Rect.Zero
    private val hudReservation = RectF()
    private val usedCountryLabels = HashSet<String>()
    private val cityPlacements = HashMap<String, Offset>()
    private val countryPlacements = HashMap<String, Offset>()
    private val shortenedLabels = HashMap<RadarLabel, RadarLabel>()
    private var cachedTextLimit = 0f
    private val cityLabels = HashMap<String, RadarLabel>()
    private val countryLabels = HashMap<String, MutableMap<Int, RadarLabel>>()
    private val suffixLabels = HashMap<Int, RadarLabel>()
    private val fontMetrics = android.graphics.Paint.FontMetrics()

    private var cachedLatQ = Int.MIN_VALUE
    private var cachedLonQ = Int.MIN_VALUE
    private var cachedZoomQ = Int.MIN_VALUE
    private var cachedRadQ = Int.MIN_VALUE
    private var landScale = 0f
    private var landCoverage = 0f
    private var cachedWorld: HomeWorldMapData? = null
    private var cachedActiveIso: String? = null
    private var cachedCityLatQ = Int.MIN_VALUE
    private var cachedCityLonQ = Int.MIN_VALUE
    private var cachedTextSizePx = Float.NaN
    private var cachedFlowOrigin: RadarFlowOrigin? = null
    var cachedProxyFlows: List<RadarFlow> = emptyList()
        private set
    private var cachedArcBaseColor = Color.Unspecified
    private var cachedInboundColor = Color.Unspecified
    private var cachedBeaconOffset: Offset? = null
    private var cachedDestinations = emptyMap<String, List<RadarFlow>>()
    private val flowSamples = HashMap<RadarFlow, CachedFlowArc>()
    private val cachedArcs = ArrayList<CachedFlowArc>()

    private var clipBufA = FloatArray(512 * 3)
    private var clipBufB = FloatArray(512 * 3)

    fun draw(
        scope: DrawScope,
        world: HomeWorldMapData,
        solarMinute: Long,
        activeIso: String,
        camLat: Float,
        camLon: Float,
        zoom: Float,
        exitLat: Float,
        exitLon: Float,
        centerOffset: Offset,
        outerRadius: Float,
        mapRadius: Float,
        hudBottomY: Float,
        paneFade: Brush?,
        hintBounds: Rect,
        hudWidth: Float,
        mapAlpha: Float,
        runningFraction: Float,
        darkTheme: Boolean,
        strokeBase: Color,
        activeFill: Color,
        activeStroke: Color,
        primaryColor: Color,
        proxyFlows: List<RadarFlow>,
        flowOrigin: RadarFlowOrigin?,
        flowClockMillis: Long,
        dragExploreFraction: Float,
        selected: RadarDestination?,
        reduceMotion: Boolean,
    ): Offset? {
        hasLabels = false
        if (mapAlpha <= 0.005f) return null
        val arcBaseColor = if (darkTheme) Color(0xFFA78BFA) else primaryColor
        val inboundHotColor = if (darkTheme) Color(0xFF7CF29C) else Color(0xFF38BDF8)
        val outboundHotColor = if (darkTheme) Color(0xFFFBBF24) else Color(0xFFF97316)
        val latQ = (camLat * 50f).roundToInt()
        val lonQ = (wrapLongitude(camLon) * 50f).roundToInt()
        val zoomQ = (zoom * 100f).roundToInt()
        val radQ = mapRadius.roundToInt()
        val viewRadius = hypot(
            maxOf(centerOffset.x, scope.size.width - centerOffset.x),
            maxOf(centerOffset.y, scope.size.height - centerOffset.y),
        )
        val viewportQ = ceil((viewRadius + 4f) / 32f).toInt()
        val cityLatQ = (exitLat * 50f).roundToInt()
        val cityLonQ = (exitLon * 50f).roundToInt()
        val flowsChanged = proxyFlows !== cachedProxyFlows
        val centerChanged = latQ != cachedLatQ || lonQ != cachedLonQ || world !== cachedWorld
        val cameraChanged = centerChanged || zoomQ != cachedZoomQ || radQ != cachedRadQ
        val countryChanged = activeIso != cachedActiveIso
        val projectionZoom = zoomQ / 100f
        val projectionRadius = radQ.toFloat()
        val clatRad = latQ / 50f * DEG_TO_RAD
        val clonRad = lonQ / 50f * DEG_TO_RAD
        val sinClat = sin(clatRad)
        val cosClat = cos(clatRad)
        val projectionScale = projectionZoom * projectionRadius
        val coverage = minOf(acos(0.16f), viewportQ * 32f / projectionScale * HALF_PI_F)
        twilight.update(world.illuminationGrid, solarMinute, centerChanged, sinClat, cosClat, clonRad)
        if (centerChanged || countryChanged || coverage > landCoverage) {
            landScale = projectionScale
            landCoverage = minOf(acos(0.16f), ceil(coverage * 16f) / 16f)
            rebuildMapPaths(
                world, activeIso, sinClat, cosClat, clonRad, projectionZoom, projectionRadius, landCoverage,
            )
        }
        val landRatio = projectionScale / landScale
        val exitChanged = cityLatQ != cachedCityLatQ || cityLonQ != cachedCityLonQ
        if (cameraChanged || exitChanged) {
            cachedBeaconOffset = projectSinglePoint(
                cityLatQ / 50f, cityLonQ / 50f, sinClat, cosClat, clonRad, projectionZoom,
                0f, 0f, projectionRadius, minZ = 0.08f,
            )
        }
        val textSizePx = with(scope) { 10.5.sp.toPx() }
        val textChanged = textSizePx != cachedTextSizePx
        if (textChanged) {
            cachedTextSizePx = textSizePx
            labelTextPaint.textSize = textSizePx
            labelTextPaint.getFontMetrics(fontMetrics)
            suffixLabels.clear()
        }
        val samplesChanged = flowOrigin != cachedFlowOrigin || world !== cachedWorld || textChanged ||
            arcBaseColor != cachedArcBaseColor || inboundHotColor != cachedInboundColor
        if (samplesChanged) flowSamples.clear()
        else if (flowsChanged) flowSamples.keys.retainAll(proxyFlows)
        if (flowsChanged || textChanged) {
            shortenedLabels.clear()
            cityLabels.clear()
            countryLabels.clear()
            for (state in proxyFlows) {
                val flow = state.flow
                if (!flow.city.isNullOrBlank()) {
                    cityLabels[state.key] = flowSamples[state]?.cityLabel
                        ?: RadarLabel("${flow.city} · ${flow.connectionCount}", labelTextPaint)
                }
            }
            cachedDestinations = proxyFlows.groupBy { it.flow.countryCode }
            cityPlacements.keys.retainAll(cityLabels.keys + cachedDestinations.keys)
            countryPlacements.keys.retainAll(cachedDestinations.keys)
        }
        if (cameraChanged || samplesChanged || flowsChanged) {
            labelCenter = Offset.Unspecified
            cachedArcs.clear()
            if (flowOrigin != null && proxyFlows.isNotEmpty()) {
                buildFlowArcs(
                    world, proxyFlows, flowOrigin.country, flowOrigin.lat, flowOrigin.lon, sinClat, cosClat, clonRad,
                    projectionZoom, 0f, 0f, projectionRadius, arcBaseColor, inboundHotColor, outboundHotColor,
                )
            }
            hasMovingArcs = cachedArcs.any { it.moving }
        }
        cachedWorld = world
        cachedLatQ = latQ
        cachedLonQ = lonQ
        cachedZoomQ = zoomQ
        cachedRadQ = radQ
        cachedActiveIso = activeIso
        cachedCityLatQ = cityLatQ
        cachedCityLonQ = cityLonQ
        cachedFlowOrigin = flowOrigin
        cachedProxyFlows = proxyFlows
        cachedArcBaseColor = arcBaseColor
        cachedInboundColor = inboundHotColor

        val activityPresence = (0.50f + 0.50f * runningFraction) * mapAlpha
        val gridAlpha = 0.055f * activityPresence
        val neighborFillColor = Color.White.copy(alpha = (if (darkTheme) 0.068f else 0.105f) * activityPresence)
        val neighborStrokeColor = strokeBase.copy(alpha = (if (darkTheme) 0.130f else 0.150f) * activityPresence)
        val flowAlpha = mapAlpha * runningFraction
        with(scope) {
            val restFadeBottom = (centerOffset.y + outerRadius * 1.25f).coerceAtMost(size.height)
            val fadeBottomY = restFadeBottom + (size.height - restFadeBottom) * dragExploreFraction
            val layerBounds = Rect(0f, 0f, size.width, fadeBottomY)
            drawIntoCanvas { canvas ->
                canvas.saveLayer(layerBounds, layerPaint)
                translate(centerOffset.x, centerOffset.y) {
                    canvas.save()
                    canvas.scale(landRatio, landRatio)
                    drawPath(
                        path = graticulePath,
                        color = strokeBase.copy(alpha = gridAlpha),
                        style = Stroke(width = 0.8.dp.toPx() / landRatio),
                    )
                    drawPath(path = neighborPath, color = neighborFillColor, style = Fill)
                    drawPath(
                        path = neighborPath,
                        color = neighborStrokeColor,
                        style = Stroke(width = 0.9.dp.toPx() / landRatio),
                    )
                    twilight.draw(canvas.nativeCanvas, landScale, activityPresence * if (darkTheme) 0.35f else 0.30f)
                    for ((country, flows) in cachedDestinations) {
                        if (country == activeIso) continue
                        val path = countryPaths[country] ?: continue
                        var alpha = 0f
                        var inbound = false
                        var outbound = false
                        for (flow in flows) {
                            alpha = maxOf(alpha, flow.visibility)
                            if (flow.flow.outboundDominant) outbound = true else inbound = true
                        }
                        val outline = when {
                            inbound && outbound -> strokeBase
                            outbound -> outboundHotColor
                            else -> inboundHotColor
                        }
                        alpha *= flowAlpha
                        if (alpha <= 0f) continue
                        drawPath(
                            path = path,
                            color = arcBaseColor.copy(alpha = (0.13f + 0.09f * dragExploreFraction) * alpha),
                            style = Fill,
                        )
                        drawPath(
                            path = path,
                            color = outline.copy(alpha = (0.32f + 0.24f * dragExploreFraction) * alpha),
                            style = Stroke(width = 1.0.dp.toPx() / landRatio),
                        )
                    }
                    countryPaths[activeIso]?.let { path ->
                        drawPath(path = path, color = activeFill.copy(alpha = activeFill.alpha * mapAlpha))
                        drawPath(
                            path = path,
                            color = activeStroke.copy(alpha = activeStroke.alpha * mapAlpha),
                            style = Stroke(width = 1.4.dp.toPx() / landRatio),
                        )
                    }
                    canvas.restore()
                    if (cachedArcs.isNotEmpty() && flowAlpha > 0f) {
                        val fadeHud = !hudBottomY.isNaN() && hudBottomY > 0f
                        if (fadeHud) canvas.saveLayer(layerBounds.translate(-centerOffset), layerPaint)
                        drawFlowArcs(
                            arcs = cachedArcs,
                            selected = selected,
                            arcBaseColor = arcBaseColor,
                            mapAlpha = flowAlpha,
                            flowClockMillis = flowClockMillis,
                            dragExploreFraction = dragExploreFraction,
                            reduceMotion = reduceMotion,
                        )
                        if (fadeHud) {
                            // Let the flow arcs yield behind the status capsule and uptime clock.
                            val fadeCenter = Offset(0f, hudBottomY * 0.56f - centerOffset.y)
                            val fadeRadius = 150.dp.toPx()
                            scale(scaleX = 1f, scaleY = hudBottomY * 0.66f / fadeRadius, pivot = fadeCenter) {
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        0.00f to Color.Black.copy(alpha = 0.80f * (1f - dragExploreFraction * 0.7f)),
                                        0.55f to Color.Black.copy(alpha = 0.62f * (1f - dragExploreFraction * 0.7f)),
                                        1.00f to Color.Transparent,
                                        center = fadeCenter,
                                        radius = fadeRadius,
                                    ),
                                    radius = fadeRadius,
                                    center = fadeCenter,
                                    blendMode = BlendMode.DstOut,
                                )
                            }
                            canvas.restore()
                        }
                    }
                }
                // Full-bleed vertical fade: softly blends behind the top status bar (y = 0)
                // and dissolves seamlessly behind the lower cards (opening up while dragging).
                val bottomHoldStop = 0.68f + 0.22f * dragExploreFraction
                drawRect(
                    brush = Brush.verticalGradient(
                        0.00f to Color.Black.copy(alpha = 0.16f),
                        0.18f to Color.Black,
                        bottomHoldStop to Color.Black,
                        1.00f to Color.Black.copy(alpha = 0.28f * dragExploreFraction),
                        startY = 0f,
                        endY = fadeBottomY,
                    ),
                    size = Size(size.width, fadeBottomY),
                    blendMode = BlendMode.DstIn,
                )
                if (paneFade != null) {
                    drawRect(paneFade, size = layerBounds.size, blendMode = BlendMode.DstIn)
                }
                canvas.restore()
            }

            // Draw crisp flow pills OUTSIDE the DstIn mask so text stays sharp.
            if (cachedArcs.isNotEmpty() && flowAlpha > 0f) {
                hitRadius = 24.dp.toPx()
                hasLabels = true
                val halfWidth = hudWidth / 2f + 4.dp.toPx()
                val bottom = hudBottomY + 4.dp.toPx()
                if (hintReservation != hintBounds || hudReservation.left != centerOffset.x - halfWidth ||
                    hudReservation.bottom != bottom
                ) {
                    hintReservation = hintBounds
                    labelCenter = Offset.Unspecified
                }
                hudReservation.set(centerOffset.x - halfWidth, 0f, centerOffset.x + halfWidth, bottom)
                val cityMix = if (cityLabels.isEmpty()) 0f else dragExploreFraction
                if (cityMix < 1f) {
                    drawFlowLabels(cachedArcs, selected, centerOffset, outerRadius, flowAlpha * (1f - cityMix), dragExploreFraction, showCities = false)
                }
                if (cityMix > 0f) {
                    drawFlowLabels(cachedArcs, selected, centerOffset, outerRadius, flowAlpha * cityMix, dragExploreFraction, showCities = true)
                }
            }
        }
        return cachedBeaconOffset?.let { it + centerOffset }
    }

    private fun DrawScope.drawFlowArcs(
        selected: RadarDestination?,
        arcs: List<CachedFlowArc>,
        arcBaseColor: Color,
        mapAlpha: Float,
        flowClockMillis: Long,
        dragExploreFraction: Float,
        reduceMotion: Boolean,
    ) {
        val presence = (0.76f + 0.24f * dragExploreFraction) * mapAlpha
        val glowStroke = Stroke(width = 4.2.dp.toPx(), cap = StrokeCap.Round)
        val cometHeadRadius = 5.5.dp.toPx()

        for (arc in arcs) {
            val highlighted = selected?.matches(arc.flow) == true
            val visibility = presence * arc.state.visibility * (if (selected == null || highlighted) 1f else 0.32f)
            if (!arc.moving || visibility <= 0f) continue
            val brushes = arc.brushes ?: continue
            val hotColor = arc.hotColor
            drawPath(
                path = arc.path,
                color = if (highlighted) Color.White.copy(alpha = 0.45f * visibility) else arcBaseColor.copy(alpha = 0.10f * visibility),
                style = glowStroke,
            )
            drawPath(
                path = arc.path,
                brush = brushes.base,
                alpha = visibility,
                style = Stroke(width = (1.1f + arc.flow.weight * 0.65f).dp.toPx(), cap = StrokeCap.Round),
            )

            if (!reduceMotion) {
                val phase = ((flowClockMillis + arc.phaseMillis) % arc.cycleMillis).toFloat() / arc.cycleMillis
                val cometAlpha = visibility * (minOf(phase, 1f - phase) / 0.08f).coerceAtMost(1f)
                val outbound = arc.flow.outboundDominant
                val headT = if (outbound) phase else 1f - phase
                val tailT = if (outbound) phase - 0.24f else headT + 0.24f
                val last = arc.pointCount - 1
                val lowT = maxOf(minOf(tailT, headT), arc.ts[0])
                val highT = minOf(maxOf(tailT, headT), arc.ts[last])
                if (highT > lowT && cometAlpha > 0f) {
                    var lowSegment = 0
                    while (arc.ts[lowSegment + 1] < lowT) lowSegment++
                    var highSegment = lowSegment
                    while (arc.ts[highSegment + 1] < highT) highSegment++
                    val low = arc.pointAt(lowT, lowSegment)
                    val high = arc.pointAt(highT, highSegment)
                    val tail = if (outbound) low else high
                    val head = if (outbound) high else low
                    cometPath.rewind()
                    cometPath.moveTo(tail.x, tail.y)
                    if (outbound) {
                        for (i in lowSegment + 1..highSegment) cometPath.lineTo(arc.xs[i], arc.ys[i])
                    } else {
                        for (i in highSegment downTo lowSegment + 1) cometPath.lineTo(arc.xs[i], arc.ys[i])
                    }
                    cometPath.lineTo(head.x, head.y)
                    val delta = head - tail
                    val length = delta.getDistance()
                    if (length > 0f) {
                        shaderMatrix.setScale(length, length)
                        shaderMatrix.postRotate(atan2(delta.y, delta.x) / DEG_TO_RAD)
                        shaderMatrix.postTranslate(tail.x, tail.y)
                        brushes.cometShader.setLocalMatrix(shaderMatrix)
                        drawPath(
                            path = cometPath,
                            brush = brushes.comet,
                            alpha = cometAlpha,
                            style = Stroke(width = (1.8f + arc.flow.weight * 0.6f).dp.toPx(), cap = StrokeCap.Round),
                        )
                    }
                    if (headT in arc.ts[0]..arc.ts[last]) {
                        shaderMatrix.setScale(cometHeadRadius, cometHeadRadius)
                        shaderMatrix.postTranslate(head.x, head.y)
                        brushes.headShader.setLocalMatrix(shaderMatrix)
                        drawCircle(
                            brush = brushes.head,
                            radius = cometHeadRadius,
                            center = head,
                            alpha = cometAlpha,
                        )
                    }
                }
            }

            // 3. Destination pulsing ripple + crisp anchor dot
            val endPos = arc.endOffset
            if (endPos != null) {
                val elapsed = (flowClockMillis + arc.phaseMillis) % arc.cycleMillis
                if (!reduceMotion && elapsed < 650L) {
                    val pulse = elapsed / 650f
                    drawCircle(
                        color = hotColor.copy(alpha = (1f - pulse) * 0.52f * visibility),
                        radius = (3f + pulse * 8.5f).dp.toPx(),
                        center = endPos,
                        style = Stroke(width = 1.0.dp.toPx()),
                    )
                }
                drawCircle(
                    color = Color.White.copy(alpha = 0.92f * visibility),
                    radius = 2.6.dp.toPx(),
                    center = endPos,
                )
            }
        }
    }

    private fun DrawScope.layoutFlowLabels(
        arcs: List<CachedFlowArc>,
        centerOffset: Offset,
        outerRadius: Float,
        dragExploreFraction: Float,
        showCities: Boolean,
    ) {
        val padH = 6.dp.toPx()
        val padV = 3.dp.toPx()
        val minMarginX = 12.dp.toPx()
        val minTopY = (centerOffset.y - outerRadius * 0.88f).coerceAtLeast(108.dp.toPx())
        val maxBottomY = (centerOffset.y + outerRadius * (0.94f + 0.55f * dragExploreFraction))
            .coerceAtMost(size.height - 28.dp.toPx())
        val edgePinRadius = outerRadius * 0.84f
        val pillGap = 7.dp.toPx()
        val localPillGap = 16.dp.toPx()
        val textHeight = fontMetrics.descent - fontMetrics.ascent
        val pillH = textHeight + padV * 2f
        placedCount = 0
        usedCountryLabels.clear()
        val textLimit = size.width - 2f * (minMarginX + padH)
        if (textLimit <= 0f || minTopY + pillH > maxBottomY) return
        if (cachedTextLimit != textLimit) {
            shortenedLabels.clear()
            cachedTextLimit = textLimit
        }

        fun isEndInView(arc: CachedFlowArc): Boolean {
            val end = arc.endOffset ?: return false
            return end.x + centerOffset.x in minMarginX..(size.width - minMarginX) &&
                end.y + centerOffset.y in minTopY..maxBottomY
        }
        fun fits(rect: RectF, skipIndex: Int = -1): Boolean =
            rect.left >= minMarginX && rect.right <= size.width - minMarginX &&
                rect.top >= minTopY && rect.bottom <= maxBottomY &&
                !rect.intersects(hintReservation.left, hintReservation.top, hintReservation.right, hintReservation.bottom) &&
                !RectF.intersects(hudReservation, rect) && !overlapsPlacedLabel(rect, placedCount, skipIndex)

        for (arc in arcs) {
            val endPos = arc.endOffset?.let { it + centerOffset }
            val endInView = isEndInView(arc)
            val cityLabel = arc.cityLabel?.takeIf { showCities && endInView }
            val country = arc.flow.countryCode
            if (cityLabel == null && country in usedCountryLabels) continue

            val anchor: Offset
            val anchorIndex: Int
            if (endPos != null && endInView) {
                anchor = endPos
                anchorIndex = arc.pointCount - 1
            } else {
                anchorIndex = findArcEdgeAnchor(arc, centerOffset, edgePinRadius, minMarginX, size.width - minMarginX, minTopY, maxBottomY)
                    ?: continue
                anchor = Offset(arc.xs[anchorIndex], arc.ys[anchorIndex]) + centerOffset
            }

            arc.labelMembers.clear()
            val fullLabel = cityLabel ?: run {
                var count = 0
                var fadingCount = 0
                for (other in arcs) {
                    if (other.flow.countryCode != country || (showCities && other.cityLabel != null && isEndInView(other))) continue
                    if (other.state.present) count += other.flow.connectionCount
                    else fadingCount += other.flow.connectionCount
                    arc.labelMembers += other.state
                }
                val labelCount = if (count > 0) count else fadingCount
                countryLabels.getOrPut(country) { HashMap() }.getOrPut(labelCount) {
                    val text = "$country · $labelCount"
                    RadarLabel(text, labelTextPaint)
                }
            }
            val exploreBoost = if (endInView) 0.12f * dragExploreFraction else 0f
            arc.labelStrength = if (arc.local) 0.94f else 0.86f + exploreBoost
            val label = if (fullLabel.width <= textLimit) fullLabel else shortenedLabels.getOrPut(fullLabel) {
                val text = TextUtils.ellipsize(fullLabel.text, labelTextPaint, textLimit, TextUtils.TruncateAt.END).toString()
                RadarLabel(text, labelTextPaint)
            }
            if (label.text.isEmpty()) continue
            arc.label = label
            val placementKey = if (cityLabel != null) arc.state.key else country
            val placements = if (showCities) cityPlacements else countryPlacements
            val pillW = label.width + padH * 2f
            val maxLeft = size.width - minMarginX - pillW
            val anchorGap = if (arc.local) localPillGap else pillGap
            // Placement 0 is the preferred side, 1 the opposite side, 2 above and 3 below the anchor.
            fun setPillRect(point: Offset, placement: Int = 0) {
                val preferredLeft = if (placement <= 1) {
                    val offsetRight = point.x < size.width - pillW - minMarginX - 10.dp.toPx()
                    if (offsetRight == (placement == 0)) point.x + anchorGap else point.x - pillW - anchorGap
                } else {
                    point.x - pillW / 2f
                }
                val left = preferredLeft.coerceIn(minMarginX, maxLeft.coerceAtLeast(minMarginX))
                val centerY = when (placement) {
                    2 -> point.y - anchorGap - pillH / 2f
                    3 -> point.y + anchorGap + pillH / 2f
                    else -> point.y
                }
                val top = (centerY - pillH / 2f).coerceIn(minTopY, (maxBottomY - pillH).coerceAtLeast(minTopY))
                labelRect.set(left, top, left + pillW, top + pillH)
            }

            val previous = placements[placementKey]
            val stickyReach = pillW + anchorGap + pillH
            val keepPlacement = if (previous != null && abs(previous.x) <= stickyReach && abs(previous.y) <= stickyReach) {
                val left = anchor.x + previous.x
                val top = anchor.y + previous.y
                labelRect.set(left, top, left + pillW, top + pillH)
                left in minMarginX..maxLeft && top >= minTopY && labelRect.bottom <= maxBottomY && fits(labelRect)
            } else {
                false
            }
            if (!keepPlacement) {
                setPillRect(anchor)
                if (RectF.intersects(hudReservation, labelRect) && maxLeft >= minMarginX && minTopY + pillH <= size.height &&
                    !overlapsPlacedLabel(labelRect, placedCount)
                ) {
                    val gap = 4.dp.toPx()
                    val shiftedLeft = (if (anchor.x < centerOffset.x) hudReservation.left - gap - pillW else hudReservation.right + gap)
                        .coerceIn(minMarginX, maxLeft)
                    labelRect.set(shiftedLeft, labelRect.top, shiftedLeft + pillW, labelRect.bottom)
                    for (i in anchorIndex - 1 downTo 0) {
                        if (fits(labelRect)) break
                        setPillRect(Offset(arc.xs[i], arc.ys[i]) + centerOffset)
                    }
                }
                if (!fits(labelRect)) {
                    for (placement in 1..3) {
                        setPillRect(anchor, placement)
                        if (fits(labelRect)) break
                    }
                }
            }
            if (!fits(labelRect)) {
                var nearest: PlacedFlowLabel? = null
                var nearestDistance = Float.POSITIVE_INFINITY
                for (i in 0 until placedCount) {
                    val placed = placedLabels[i]
                    val delta = placed.anchor - anchor
                    val distance = delta.x * delta.x + delta.y * delta.y
                    if (distance < nearestDistance) {
                        nearest = placed
                        nearestDistance = distance
                    }
                }
                if (nearest != null) {
                    nearest.mergedLabels += arc
                    if (cityLabel == null) usedCountryLabels += country
                }
                continue
            }

            if (!keepPlacement) placements[placementKey] = Offset(labelRect.left, labelRect.top) - anchor
            if (cityLabel == null) usedCountryLabels += country
            if (placedCount == placedLabels.size) placedLabels += PlacedFlowLabel()
            val placed = placedLabels[placedCount++]
            placed.rect.set(labelRect)
            placed.arc = arc
            placed.anchor = anchor
            placed.mergedLabels.clear()
            placed.stackedLines = 0
            placed.suffix = null
        }

        for (i in 0 until placedCount) {
            val placed = placedLabels[i]
            val rect = placed.rect
            val merged = placed.mergedLabels
            fun stackedLine(index: Int): RadarLabel =
                if (merged.size >= MaxStackedFlowLabelLines && index == MaxStackedFlowLabelLines - 2) {
                    suffixLabel(merged.size - index)
                } else {
                    merged[index].label
                }
            if (merged.isNotEmpty()) {
                val lines = minOf(merged.size, MaxStackedFlowLabelLines - 1)
                var stackW = placed.label.width
                for (k in 0 until lines) stackW = maxOf(stackW, stackedLine(k).width)
                val pillW = stackW + padH * 2f
                val stackH = textHeight * (lines + 1) + padV * 2f
                val left = minOf(rect.left, size.width - minMarginX - pillW).coerceAtLeast(minMarginX)
                val top = minOf(rect.top, maxBottomY - stackH).coerceAtLeast(minTopY)
                labelRect.set(left, top, left + pillW, top + stackH)
                if (fits(labelRect, i)) {
                    rect.set(labelRect)
                    placed.stackedLines = lines
                } else {
                    val count = suffixLabel(merged.size)
                    val suffixW = placed.label.width + padH + count.width + padH * 2f
                    val maxLeft = size.width - minMarginX - suffixW
                    if (maxLeft >= minMarginX) {
                        val suffixLeft = minOf(rect.left, maxLeft)
                        labelRect.set(suffixLeft, rect.top, suffixLeft + suffixW, rect.bottom)
                        if (fits(labelRect, i)) {
                            rect.set(labelRect)
                            placed.suffix = count
                        }
                    }
                }
            }
        }
    }

    private fun DrawScope.drawFlowLabels(
        arcs: List<CachedFlowArc>,
        selected: RadarDestination?,
        centerOffset: Offset,
        outerRadius: Float,
        mapAlpha: Float,
        dragExploreFraction: Float,
        showCities: Boolean,
    ) {
        val padH = 6.dp.toPx()
        val padV = 3.dp.toPx()
        val cornerPx = 8.dp.toPx()
        val textHeight = fontMetrics.descent - fontMetrics.ascent
        if (labelCenter != centerOffset || labelSize != size || labelRadius != outerRadius ||
            labelExplore != dragExploreFraction || labelCities != showCities || labelDensity != density
        ) {
            layoutFlowLabels(arcs, centerOffset, outerRadius, dragExploreFraction, showCities)
            labelCenter = centerOffset
            labelSize = size
            labelRadius = outerRadius
            labelExplore = dragExploreFraction
            labelCities = showCities
            labelDensity = density
        }
        for (i in 0 until placedCount) {
            val placed = placedLabels[i]
            val rect = placed.rect
            val merged = placed.mergedLabels
            val suffix = placed.suffix
            val highlighted = selected != null &&
                (selected.matches(placed.arc.flow) || merged.indices.any { selected.matches(merged[it].flow) })
            val pillAlpha = placed.arc.labelAlpha * mapAlpha
            drawRoundRect(
                // Local labels sit on the bright radar core, so they get a denser backing.
                color = Color(0xFF12101C).copy(alpha = (if (placed.arc.local) 0.88f else 0.78f) * pillAlpha),
                topLeft = Offset(rect.left, rect.top),
                size = Size(rect.width(), rect.height()),
                cornerRadius = CornerRadius(cornerPx, cornerPx),
            )
            drawRoundRect(
                color = if (highlighted) Color.White.copy(alpha = pillAlpha) else placed.arc.hotColor.copy(alpha = 0.40f * pillAlpha),
                topLeft = Offset(rect.left, rect.top),
                size = Size(rect.width(), rect.height()),
                cornerRadius = CornerRadius(cornerPx, cornerPx),
                style = Stroke(width = 0.8.dp.toPx()),
            )
            val canvas = drawContext.canvas.nativeCanvas
            var textY = rect.top + padV - fontMetrics.ascent
            placed.label.draw(canvas, rect.left + padH, textY, labelTextPaint, pillAlpha)
            if (suffix != null) {
                val suffixAlpha = placed.mergedAlpha(0) * mapAlpha
                labelTextPaint.color = Color.White.copy(alpha = 0.82f * suffixAlpha).toArgb()
                canvas.drawText(suffix.text, rect.left + padH * 2f + placed.label.width, textY, labelTextPaint)
            }
            for (k in 0 until placed.stackedLines) {
                textY += textHeight
                val overflow = merged.size >= MaxStackedFlowLabelLines && k == MaxStackedFlowLabelLines - 2
                val alpha = if (overflow) placed.mergedAlpha(k) else merged[k].labelAlpha
                val line = if (overflow) suffixLabel(merged.size - k) else merged[k].label
                line.draw(canvas, rect.left + padH, textY, labelTextPaint, alpha * mapAlpha)
            }
        }
    }

    private fun suffixLabel(count: Int): RadarLabel = suffixLabels.getOrPut(count) {
        val text = "+$count"
        RadarLabel(text, labelTextPaint)
    }

    private fun overlapsPlacedLabel(rect: RectF, placedCount: Int, skipIndex: Int = -1): Boolean {
        for (i in 0 until placedCount) {
            if (i != skipIndex && RectF.intersects(placedLabels[i].rect, rect)) return true
        }
        return false
    }

    private fun findArcEdgeAnchor(
        arc: CachedFlowArc,
        center: Offset,
        edgeRadius: Float,
        minX: Float,
        maxX: Float,
        minY: Float,
        maxY: Float,
    ): Int? {
        var best: Int? = null
        for (i in 1 until arc.pointCount) {
            val px = arc.xs[i] + center.x
            val py = arc.ys[i] + center.y
            if (px !in minX..maxX || py !in minY..maxY) {
                if (best != null) break
                continue
            }
            val dist = hypot(px - center.x, py - center.y)
            best = i
            if (dist >= edgeRadius) break
        }
        return best
    }

    private fun appendGraticuleSegment(
        sinClat: Float,
        cosClat: Float,
        clonRad: Float,
        zoom: Float,
        cx: Float,
        cy: Float,
        mapRadius: Float,
        latStart: Int,
        latEnd: Int,
        latStep: Int,
        lonStart: Int,
        lonEnd: Int,
        lonStep: Int,
        outerIsLat: Boolean,
    ) {
        val minZGrat = 0.22f
        val outerRange = if (outerIsLat) latStart..latEnd step latStep else lonStart..lonEnd step lonStep
        val innerRange = if (outerIsLat) lonStart..lonEnd step lonStep else latStart..latEnd step latStep
        for (outer in outerRange) {
            var penDown = false
            for (inner in innerRange) {
                val latDeg = (if (outerIsLat) outer else inner) * DEG_TO_RAD
                val lonDeg = (if (outerIsLat) inner else outer) * DEG_TO_RAD
                val sinLat = sin(latDeg)
                val cosLat = cos(latDeg)
                val dlon = lonDeg - clonRad
                val cosDlon = cos(dlon)
                val z = sinClat * sinLat + cosClat * cosLat * cosDlon
                if (z > minZGrat) {
                    val x = cosLat * sin(dlon)
                    val y = -(cosClat * sinLat - sinClat * cosLat * cosDlon)
                    val scale = regionalScale(x, y, z, zoom, mapRadius)
                    val sx = cx + x * scale
                    val sy = cy + y * scale
                    if (!penDown) {
                        graticulePath.moveTo(sx, sy)
                        penDown = true
                    } else {
                        graticulePath.lineTo(sx, sy)
                    }
                } else {
                    penDown = false
                }
            }
        }
    }

    private fun regionalScale(x: Float, y: Float, z: Float, zoom: Float, mapRadius: Float): Float {
        val rxy = hypot(x, y)
        if (rxy < 1e-6f) return 0f
        val ang = atan2(rxy, z.coerceIn(-0.99f, 0.99f))
        return (ang / HALF_PI_F) * zoom * mapRadius / rxy
    }

    private fun projectSinglePoint(
        latDeg: Float,
        lonDeg: Float,
        sinClat: Float,
        cosClat: Float,
        clonRad: Float,
        zoom: Float,
        cx: Float,
        cy: Float,
        mapRadius: Float,
        minZ: Float,
    ): Offset? {
        val latRad = latDeg * DEG_TO_RAD
        val sinLat = sin(latRad)
        val cosLat = cos(latRad)
        val dlon = lonDeg * DEG_TO_RAD - clonRad
        val cosDlon = cos(dlon)
        val z = sinClat * sinLat + cosClat * cosLat * cosDlon
        if (z <= minZ) return null
        val x = cosLat * sin(dlon)
        val y = -(cosClat * sinLat - sinClat * cosLat * cosDlon)
        val scale = regionalScale(x, y, z, zoom, mapRadius)
        return Offset(cx + x * scale, cy + y * scale)
    }

    private fun rebuildMapPaths(
        world: HomeWorldMapData,
        activeIso: String,
        sinClat: Float,
        cosClat: Float,
        clonRad: Float,
        zoom: Float,
        mapRadius: Float,
        viewportAngle: Float,
    ) {
        val unitScale = world.unitScale
        graticulePath.rewind()
        neighborPath.rewind()
        if (world !== cachedWorld) countryPaths.clear()
        val minZ = 0.16f
        val sinClon = sin(clonRad)
        val cosClon = cos(clonRad)
        val cameraX = cosClat * cosClon
        val cameraY = cosClat * sinClon

        appendGraticuleSegment(
            sinClat, cosClat, clonRad, zoom, 0f, 0f, mapRadius,
            latStart = -60, latEnd = 60, latStep = 30,
            lonStart = -180, lonEnd = 180, lonStep = 6,
            outerIsLat = true,
        )
        appendGraticuleSegment(
            sinClat, cosClat, clonRad, zoom, 0f, 0f, mapRadius,
            latStart = -84, latEnd = 84, latStep = 6,
            lonStart = -180, lonEnd = 150, lonStep = 30,
            outerIsLat = false,
        )

        for (country in world.countries) {
            val path = countryPaths.getOrPut(country.iso) { Path() }
            path.rewind()
            for (ring in country.rings) {
                val centerDot = cameraX * ring.centerX + cameraY * ring.centerY + sinClat * ring.centerZ
                if (centerDot < cos((viewportAngle + ring.radius).coerceAtMost(PI.toFloat()))) continue
                val count = projectAndClipRing(ring.xyz, sinClat, cosClat, sinClon, cosClon, minZ)
                val points = if (count < 0) clipBufA else clipBufB
                if (abs(count) < 3) continue
                for (i in 0 until abs(count)) {
                    val x = points[i * 3]
                    val y = points[i * 3 + 1]
                    val z = points[i * 3 + 2]
                    val scale = if (z > minZ && z < 0.99f) {
                        val index = z * ScaleResolution
                        val lo = index.toInt().coerceAtMost(unitScale.lastIndex - 1)
                        (unitScale[lo] + (unitScale[lo + 1] - unitScale[lo]) * (index - lo)) * zoom * mapRadius
                    } else {
                        regionalScale(x, y, z, zoom, mapRadius)
                    }
                    val sx = x * scale
                    val sy = y * scale
                    if (i == 0) path.moveTo(sx, sy) else path.lineTo(sx, sy)
                }
                path.close()
            }
            if (country.iso != activeIso && !path.isEmpty) neighborPath.addPath(path)
        }
    }

    private fun buildFlowArcs(
        world: HomeWorldMapData,
        proxyFlows: List<RadarFlow>,
        activeIso: String,
        originLat: Float,
        originLon: Float,
        sinClat: Float,
        cosClat: Float,
        clonRad: Float,
        zoom: Float,
        cx: Float,
        cy: Float,
        mapRadius: Float,
        arcBaseColor: Color,
        inboundHotColor: Color,
        outboundHotColor: Color,
    ) {
        val oLatRad = originLat * DEG_TO_RAD
        val oLonRad = originLon * DEG_TO_RAD
        val oCosLat = cos(oLatRad)
        val ax = oCosLat * cos(oLonRad)
        val ay = oCosLat * sin(oLonRad)
        val az = sin(oLatRad)
        val startProj = projectSinglePoint(
            originLat, originLon, sinClat, cosClat, clonRad, zoom, cx, cy, mapRadius, minZ = 0.05f,
        )
        val steps = FlowArcSampleSteps
        val sinClon = sin(clonRad)
        val cosClon = cos(clonRad)

        for (state in proxyFlows) {
            val flow = state.flow
            val hotColor = if (flow.outboundDominant) outboundHotColor else inboundHotColor
            val cityLabel = cityLabels[state.key]
            val target = world.byIso[flow.countryCode] ?: continue
            val destLat = flow.latitude ?: target.centerLat
            val destLon = flow.longitude ?: target.centerLon
            val arc = flowSamples.getOrPut(state) {
                val local = flow.countryCode == activeIso &&
                    hypot(destLat - originLat, wrapLongitude(destLon - originLon)) < LocalFlowDegrees
                val cached = CachedFlowArc(state, hotColor, cityLabel, local)
                if (local) return@getOrPut cached
                val dLatRad = destLat * DEG_TO_RAD
                val dLonRad = destLon * DEG_TO_RAD
                val dCosLat = cos(dLatRad)
                val bx = dCosLat * cos(dLonRad)
                val by = dCosLat * sin(dLonRad)
                val bz = sin(dLatRad)

                val dot = (ax * bx + ay * by + az * bz).coerceIn(-1f, 1f)
                val omega = acos(dot)
                val sinO = sin(omega)
                for (s in 0..steps) {
                    val t = s.toFloat() / steps
                    val vx: Float
                    val vy: Float
                    val vz: Float
                    if (sinO < 1e-4f) {
                        vx = ax + (bx - ax) * t
                        vy = ay + (by - ay) * t
                        vz = az + (bz - az) * t
                    } else {
                        val w1 = sin((1f - t) * omega) / sinO
                        val w2 = sin(t * omega) / sinO
                        vx = ax * w1 + bx * w2
                        vy = ay * w1 + by * w2
                        vz = az * w1 + bz * w2
                    }
                    val len = hypot(hypot(vx, vy), vz).coerceAtLeast(1e-6f)
                    cached.xyz[s * 3] = vx / len
                    cached.xyz[s * 3 + 1] = vy / len
                    cached.xyz[s * 3 + 2] = vz / len
                }
                cached
            }
            if (arc.local) {
                if (startProj != null) {
                    arc.pointCount = 1
                    arc.endOffset = startProj
                    cachedArcs += arc
                }
                continue
            }
            val endProj = projectSinglePoint(
                destLat, destLon, sinClat, cosClat, clonRad, zoom, cx, cy, mapRadius, minZ = 0.05f,
            )
            var nx = 0f
            var ny = -1f
            var chord = 0f
            if (startProj != null && endProj != null) {
                val dx = endProj.x - startProj.x
                val dy = endProj.y - startProj.y
                chord = hypot(dx, dy)
                if (chord > 1f) {
                    nx = -dy / chord
                    ny = dx / chord
                    if (ny > 0f) {
                        nx = -nx
                        ny = -ny
                    }
                }
            }
            val liftAmp = minOf(mapRadius * 0.18f, chord * 0.16f) * (0.72f + 0.28f * (state.seed % 2L))

            val xs = arc.xs
            val ys = arc.ys
            val ts = arc.ts
            var count = 0
            val path = arc.path
            path.rewind()
            for (s in 0..steps) {
                val vx = arc.xyz[s * 3]
                val vy = arc.xyz[s * 3 + 1]
                val vz = arc.xyz[s * 3 + 2]
                val forward = vx * cosClon + vy * sinClon
                val z = sinClat * vz + cosClat * forward
                if (z <= 0.05f) continue
                val x = vy * cosClon - vx * sinClon
                val y = sinClat * forward - cosClat * vz
                val scale = regionalScale(x, y, z, zoom, mapRadius)
                val t = s.toFloat() / steps
                val lift = sin(t * PI.toFloat()) * liftAmp
                val px = cx + x * scale + nx * lift
                val py = cy + y * scale + ny * lift
                if (count == 0) path.moveTo(px, py) else path.lineTo(px, py)
                xs[count] = px
                ys[count] = py
                ts[count] = t
                count++
            }
            if (count >= 3) {
                val first = Offset(xs[0], ys[0])
                val last = Offset(xs[count - 1], ys[count - 1])
                val delta = if (flow.outboundDominant) last - first else first - last
                val length = delta.getDistance()
                arc.moving = length >= 1f
                if (arc.moving) {
                    val brushes = arc.brushes ?: FlowArcBrushes(arcBaseColor, hotColor).also { arc.brushes = it }
                    val start = if (flow.outboundDominant) first else last
                    shaderMatrix.setScale(length, length)
                    shaderMatrix.postRotate(atan2(delta.y, delta.x) / DEG_TO_RAD)
                    shaderMatrix.postTranslate(start.x, start.y)
                    brushes.baseShader.setLocalMatrix(shaderMatrix)
                }
                arc.pointCount = count
                arc.endOffset = endProj
                cachedArcs += arc
            }
        }
    }

    private fun projectAndClipRing(
        ring: FloatArray,
        sinClat: Float,
        cosClat: Float,
        sinClon: Float,
        cosClon: Float,
        minZ: Float,
    ): Int {
        val ptCount = ring.size / 3
        if (ptCount < 3) return 0
        val needed = (ptCount + 8) * 3
        if (clipBufA.size < needed) {
            clipBufA = FloatArray(needed)
            clipBufB = FloatArray(needed)
        }
        var allIn = true
        var anyIn = false
        for (i in 0 until ptCount) {
            val vx = ring[i * 3]
            val vy = ring[i * 3 + 1]
            val vz = ring[i * 3 + 2]
            val forward = vx * cosClon + vy * sinClon
            val z = sinClat * vz + cosClat * forward
            val x = vy * cosClon - vx * sinClon
            val y = sinClat * forward - cosClat * vz
            clipBufA[i * 3] = x
            clipBufA[i * 3 + 1] = y
            clipBufA[i * 3 + 2] = z
            if (z >= minZ) anyIn = true else allIn = false
        }
        if (!anyIn) return 0
        // Negative counts select the original camera-space buffer.
        if (allIn) return -ptCount
        var outCount = 0
        for (i in 0 until ptCount) {
            val j = (i + 1) % ptCount
            val ax = clipBufA[i * 3]
            val ay = clipBufA[i * 3 + 1]
            val az = clipBufA[i * 3 + 2]
            val bx = clipBufA[j * 3]
            val by = clipBufA[j * 3 + 1]
            val bz = clipBufA[j * 3 + 2]
            val aIn = az >= minZ
            val bIn = bz >= minZ
            if (aIn && bIn) {
                if (outCount * 3 + 3 > clipBufB.size) clipBufB = clipBufB.copyOf(clipBufB.size * 2)
                clipBufB[outCount * 3] = bx
                clipBufB[outCount * 3 + 1] = by
                clipBufB[outCount * 3 + 2] = bz
                outCount++
            } else if (aIn) {
                val t = (minZ - az) / (bz - az - 1e-6f)
                if (outCount * 3 + 3 > clipBufB.size) clipBufB = clipBufB.copyOf(clipBufB.size * 2)
                clipBufB[outCount * 3] = ax + t * (bx - ax)
                clipBufB[outCount * 3 + 1] = ay + t * (by - ay)
                clipBufB[outCount * 3 + 2] = minZ
                outCount++
            } else if (bIn) {
                val t = (minZ - az) / (bz - az - 1e-6f)
                if (outCount * 3 + 6 > clipBufB.size) clipBufB = clipBufB.copyOf(clipBufB.size * 2)
                clipBufB[outCount * 3] = ax + t * (bx - ax)
                clipBufB[outCount * 3 + 1] = ay + t * (by - ay)
                clipBufB[outCount * 3 + 2] = minZ
                outCount++
                clipBufB[outCount * 3] = bx
                clipBufB[outCount * 3 + 1] = by
                clipBufB[outCount * 3 + 2] = bz
                outCount++
            }
        }
        return outCount
    }
}

private const val TwilightSize = 128

private class RadarTwilight {
    private val mask = Bitmap.createBitmap(TwilightSize, TwilightSize, Bitmap.Config.ARGB_8888)
    private val pixels = IntArray(TwilightSize * TwilightSize)
    private val bounds = RectF()
    private val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    private val nightAlpha = FloatArray(256) { i ->
        // Center the main transition on the horizon (+4° to -4°), fading into night at -8°.
        val horizon = (i / 170f).coerceAtMost(1f)
        val dusk = i / 255f
        255f * (0.6f * horizon * horizon * (3f - 2f * horizon) + 0.4f * dusk * dusk * (3f - 2f * dusk))
    }
    private var minute = Long.MIN_VALUE
    private var sunLongitude = 0f
    private var sinDeclination = 0f
    private var cosDeclination = 0f

    fun update(grid: FloatArray, utcMinute: Long, centerChanged: Boolean, sinLat: Float, cosLat: Float, lon: Float) {
        if (minute != utcMinute) {
            minute = utcMinute
            // Solar coordinates relative to J2000 noon, including the equation of time.
            val days = (minute - 15_778_800L) / 1440.0
            val anomaly = Math.toRadians(357.529 + 0.98560028 * days)
            val mean = Math.toRadians((280.459 + 0.98564736 * days) % 360.0)
            val ecliptic = mean + Math.toRadians(1.915 * sin(anomaly) + 0.020 * sin(2 * anomaly))
            val tilt = Math.toRadians(23.439 - 0.00000036 * days)
            val ascension = atan2(cos(tilt) * sin(ecliptic), cos(ecliptic))
            sunLongitude = (PI - (minute % 1440) * PI / 720 + ascension - mean).toFloat()
            sinDeclination = (sin(tilt) * sin(ecliptic)).toFloat()
            cosDeclination = sqrt(1f - sinDeclination * sinDeclination)
        } else if (!centerChanged) return

        val forward = cosDeclination * cos(sunLongitude - lon)
        val east = cosDeclination * sin(sunLongitude - lon)
        val south = sinLat * forward - cosLat * sinDeclination
        val up = cosLat * forward + sinLat * sinDeclination
        for (i in pixels.indices) {
            val j = i * 4
            val edge = grid[j + 3]
            if (edge == 0f) continue
            val sinAltitude = grid[j] * east + grid[j + 1] * south + grid[j + 2] * up
            val alpha = nightAlpha[(85f - sinAltitude * 1220f).toInt().coerceIn(0, 255)]
            pixels[i] = 0x0A1037 or ((alpha * edge).roundToInt() shl 24)
        }
        mask.setPixels(pixels, 0, TwilightSize, 0, 0, TwilightSize, TwilightSize)
    }

    fun draw(canvas: android.graphics.Canvas, radius: Float, alpha: Float) {
        bounds.set(-radius, -radius, radius, radius)
        paint.alpha = (alpha * 255f).roundToInt()
        canvas.drawBitmap(mask, null, bounds, paint)
    }
}

private const val ScaleResolution = 4000
private const val FlowArcSampleSteps = 32
// Same-country destinations closer to the exit than this (in degrees) get a label but no arc.
private const val LocalFlowDegrees = 1.8f
private const val DEG_TO_RAD = (PI / 180.0).toFloat()
private const val HALF_PI_F = (PI * 0.5).toFloat()
