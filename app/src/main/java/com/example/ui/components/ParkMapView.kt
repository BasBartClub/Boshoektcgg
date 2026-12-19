package com.example.ui.components

import android.graphics.BitmapFactory
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.LatLngPoint
import com.example.data.NavStep
import com.example.data.ParkLocation
import com.example.data.ParkLocations
import com.example.ui.theme.DestinationPinRed
import com.example.ui.theme.RouteActiveBlue
import com.example.ui.theme.RouteTrailSlate
import com.example.ui.theme.UserLocationBlue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sinh
import kotlin.math.tan

private object OsmTileCache {
    private val cache = ConcurrentHashMap<String, ImageBitmap>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    fun get(z: Int, x: Int, y: Int): ImageBitmap? = cache["$z/$x/$y"]

    suspend fun fetchIfNeeded(z: Int, x: Int, y: Int): Boolean {
        val key = "$z/$x/$y"
        if (cache.containsKey(key) || !inFlight.add(key)) return false
        return try {
            val bitmap = withContext(Dispatchers.IO) {
                val url = "https://tile.openstreetmap.org/$z/$x/$y.png"
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "BosBuddyAndroid/1.0 (Park Guide)")
                    .get()
                    .build()
                httpClient.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext null
                    val bytes = resp.body?.bytes() ?: return@withContext null
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                }
            }
            if (bitmap != null) {
                if (cache.size > 120) {
                    cache.clear()
                }
                cache[key] = bitmap
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        } finally {
            inFlight.remove(key)
        }
    }
}

private const val TILE_DRAW_PX = 256.0

private fun latLngToWorldPixel(lat: Double, lng: Double, zoom: Double): Pair<Double, Double> {
    val scale = 2.0.pow(zoom) * TILE_DRAW_PX
    val x = ((lng + 180.0) / 360.0) * scale
    val latRad = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
    val y = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * scale
    return x to y
}

private fun worldPixelToLatLng(worldX: Double, worldY: Double, zoom: Double): LatLngPoint {
    val scale = 2.0.pow(zoom) * TILE_DRAW_PX
    val lng = (worldX / scale) * 360.0 - 180.0
    val n = PI - (2.0 * PI * worldY) / scale
    val lat = Math.toDegrees(atan(sinh(n)))
    return LatLngPoint(lat = lat.coerceIn(-85.0, 85.0), lng = lng.coerceIn(-180.0, 180.0))
}

@Composable
fun ParkMapView(
    userCoords: LatLngPoint,
    isGpsLive: Boolean,
    activeDestKey: String?,
    navSteps: List<NavStep>,
    fullPolyline: List<LatLngPoint>,
    currentStepIndex: Int,
    isTurnByTurn: Boolean,
    onSelectLocation: (String) -> Unit,
    onRequestGps: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var centerLat by remember { mutableDoubleStateOf(ParkLocations.startPoint.lat) }
    var centerLng by remember { mutableDoubleStateOf(ParkLocations.startPoint.lng) }
    var zoom by remember { mutableDoubleStateOf(15.2) }
    var canvasSize by remember { mutableStateOf(IntSize(1, 1)) }
    var tileGeneration by remember { mutableIntStateOf(0) }
    val coroutineScope = rememberCoroutineScope()

    val parkSpots = remember {
        ParkLocations.all.values.filter { it.key != "start" }
    }

    // Fit bounds automatically whenever destination or route updates
    LaunchedEffect(activeDestKey, fullPolyline.size) {
        val dest = activeDestKey?.let { ParkLocations.all[it] } ?: return@LaunchedEffect
        val points = buildList {
            add(userCoords)
            add(dest.coords)
            addAll(fullPolyline)
        }
        val minLat = points.minOf { it.lat }
        val maxLat = points.maxOf { it.lat }
        val minLng = points.minOf { it.lng }
        val maxLng = points.maxOf { it.lng }

        centerLat = (minLat + maxLat) / 2.0
        centerLng = (minLng + maxLng) / 2.0

        val latSpan = max(0.0018, (maxLat - minLat) * 1.65)
        val lngSpan = max(0.0024, (maxLng - minLng) * 1.65)
        val zoomLat = ln(360.0 / latSpan) / ln(2.0) - 1.3
        val zoomLng = ln(360.0 / lngSpan) / ln(2.0) - 0.8
        zoom = min(zoomLat, zoomLng).coerceIn(13.5, 17.5)
    }

    // Prefetch visible OpenStreetMap tiles whenever viewport moves
    LaunchedEffect(centerLat, centerLng, zoom, canvasSize) {
        if (canvasSize.width <= 1 || canvasSize.height <= 1) return@LaunchedEffect
        val tileZoom = floor(zoom).toInt().coerceIn(12, 18)
        val (cx, cy) = latLngToWorldPixel(centerLat, centerLng, tileZoom.toDouble())
        val scaleFactor = 2.0.pow(zoom - tileZoom)
        val halfW = (canvasSize.width / 2.0) / scaleFactor
        val halfH = (canvasSize.height / 2.0) / scaleFactor
        val maxTile = (1 shl tileZoom) - 1
        val minTx = floor((cx - halfW) / TILE_DRAW_PX).toInt().coerceIn(0, maxTile)
        val maxTx = floor((cx + halfW) / TILE_DRAW_PX).toInt().coerceIn(0, maxTile)
        val minTy = floor((cy - halfH) / TILE_DRAW_PX).toInt().coerceIn(0, maxTile)
        val maxTy = floor((cy + halfH) / TILE_DRAW_PX).toInt().coerceIn(0, maxTile)

        for (tx in minTx..maxTx) {
            for (ty in minTy..maxTy) {
                if (OsmTileCache.get(tileZoom, tx, ty) == null) {
                    coroutineScope.launch {
                        if (OsmTileCache.fetchIfNeeded(tileZoom, tx, ty)) {
                            tileGeneration++
                        }
                    }
                }
            }
        }
    }

    val pulseTransition = rememberInfiniteTransition(label = "user_gps_pulse")
    val pulseRadius by pulseTransition.animateFloat(
        initialValue = 16f,
        targetValue = 38f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pulse_radius",
    )
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pulse_alpha",
    )

    val mapBorder = MaterialTheme.colorScheme.outlineVariant
    val pinSurface = MaterialTheme.colorScheme.primary
    val onPinColor = MaterialTheme.colorScheme.onPrimary

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(264.dp)
            .clip(RoundedCornerShape(24.dp))
            .border(BorderStroke(2.dp, mapBorder), RoundedCornerShape(24.dp))
            .background(Color(0xFFC5DDA8))
            .testTag("park_map_view"),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { canvasSize = it }
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoomChange, _ ->
                        val newZoom = (zoom + ln(zoomChange.toDouble()) / ln(2.0)).coerceIn(13.0, 18.0)
                        val (cx, cy) = latLngToWorldPixel(centerLat, centerLng, zoom)
                        val updatedCenter = worldPixelToLatLng(cx - pan.x, cy - pan.y, zoom)
                        centerLat = updatedCenter.lat
                        centerLng = updatedCenter.lng
                        zoom = newZoom
                    }
                }
                .pointerInput(parkSpots) {
                    detectTapGestures { tapOffset ->
                        val (cx, cy) = latLngToWorldPixel(centerLat, centerLng, zoom)
                        var nearestKey: String? = null
                        var nearestDist = 52f
                        for (spot in parkSpots) {
                            val (wx, wy) = latLngToWorldPixel(spot.coords.lat, spot.coords.lng, zoom)
                            val sx = (wx - cx + size.width / 2.0).toFloat()
                            val sy = (wy - cy + size.height / 2.0).toFloat()
                            val d = hypot(tapOffset.x - sx, tapOffset.y - sy)
                            if (d < nearestDist) {
                                nearestDist = d
                                nearestKey = spot.key
                            }
                        }
                        if (nearestKey != null) {
                            onSelectLocation(nearestKey)
                        }
                    }
                },
        ) {
            // Read tileGeneration to trigger redraw as OSM tiles arrive
            val _gen = tileGeneration
            val tileZoom = floor(zoom).toInt().coerceIn(12, 18)
            val scaleFactor = 2.0.pow(zoom - tileZoom)
            val scaledTileSize = (TILE_DRAW_PX * scaleFactor).toInt().coerceAtLeast(1)

            val (centerWorldX, centerWorldY) = latLngToWorldPixel(centerLat, centerLng, zoom)
            fun toScreen(p: LatLngPoint): Offset {
                val (wx, wy) = latLngToWorldPixel(p.lat, p.lng, zoom)
                return Offset(
                    x = (wx - centerWorldX + size.width / 2.0).toFloat(),
                    y = (wy - centerWorldY + size.height / 2.0).toFloat(),
                )
            }

            // 1. Stylized woodland fallback grid underneath tiles
            drawWoodlandBackdrop()

            // 2. Render cached OpenStreetMap tiles
            val (czx, czy) = latLngToWorldPixel(centerLat, centerLng, tileZoom.toDouble())
            val halfW = (size.width / 2.0) / scaleFactor
            val halfH = (size.height / 2.0) / scaleFactor
            val maxTile = (1 shl tileZoom) - 1
            val minTx = floor((czx - halfW) / TILE_DRAW_PX).toInt().coerceIn(0, maxTile)
            val maxTx = floor((czx + halfW) / TILE_DRAW_PX).toInt().coerceIn(0, maxTile)
            val minTy = floor((czy - halfH) / TILE_DRAW_PX).toInt().coerceIn(0, maxTile)
            val maxTy = floor((czy + halfH) / TILE_DRAW_PX).toInt().coerceIn(0, maxTile)

            for (tx in minTx..maxTx) {
                for (ty in minTy..maxTy) {
                    val img = OsmTileCache.get(tileZoom, tx, ty)
                    if (img != null) {
                        val left = ((tx * TILE_DRAW_PX - czx) * scaleFactor + size.width / 2.0).toInt()
                        val top = ((ty * TILE_DRAW_PX - czy) * scaleFactor + size.height / 2.0).toInt()
                        drawImage(
                            image = img,
                            dstOffset = IntOffset(left, top),
                            dstSize = IntSize(scaledTileSize + 1, scaledTileSize + 1),
                        )
                    }
                }
            }

            // 3. Draw full walking route line (slate) and active step highlight (blue)
            val destLocation = activeDestKey?.let { ParkLocations.all[it] }
            if (destLocation != null) {
                if (navSteps.isNotEmpty() && isTurnByTurn) {
                    val allRoutePts = fullPolyline.ifEmpty {
                        navSteps.flatMap { it.polyline.ifEmpty { listOf(it.start, it.end) } }
                    }
                    if (allRoutePts.size >= 2) {
                        drawPolyline(
                            points = allRoutePts.map(::toScreen),
                            color = RouteTrailSlate.copy(alpha = 0.85f),
                            strokeWidth = 11f,
                            dashed = false,
                        )
                    }
                    val activeStep = navSteps.getOrNull(currentStepIndex)
                    val activePts = activeStep?.polyline?.ifEmpty {
                        listOf(activeStep.start, activeStep.end)
                    }.orEmpty()
                    if (activePts.size >= 2) {
                        drawPolyline(
                            points = activePts.map(::toScreen),
                            color = RouteActiveBlue,
                            strokeWidth = 14f,
                            dashed = false,
                        )
                    }
                } else {
                    // Fallback dashed blue line
                    drawPolyline(
                        points = listOf(toScreen(userCoords), toScreen(destLocation.coords)),
                        color = RouteActiveBlue,
                        strokeWidth = 10f,
                        dashed = true,
                    )
                }
            }

            // 4. Draw all park location pins
            for (spot in parkSpots) {
                val pos = toScreen(spot.coords)
                val isSelected = spot.key == activeDestKey
                if (pos.x < -30f || pos.x > size.width + 30f || pos.y < -30f || pos.y > size.height + 30f) {
                    continue
                }
                if (isSelected) {
                    drawCircle(
                        color = Color.Black.copy(alpha = 0.22f),
                        radius = 22f,
                        center = pos + Offset(0f, 4f),
                    )
                    drawCircle(
                        color = Color.White,
                        radius = 21f,
                        center = pos,
                    )
                    drawCircle(
                        color = DestinationPinRed,
                        radius = 16f,
                        center = pos,
                    )
                    drawCircle(
                        color = Color.White,
                        radius = 5f,
                        center = pos,
                    )
                } else {
                    drawCircle(
                        color = Color.Black.copy(alpha = 0.16f),
                        radius = 13f,
                        center = pos + Offset(0f, 2f),
                    )
                    drawCircle(
                        color = Color.White,
                        radius = 12f,
                        center = pos,
                    )
                    drawCircle(
                        color = pinSurface,
                        radius = 8.5f,
                        center = pos,
                    )
                }
            }

            // 5. Draw live pulsing blue user location marker
            val userPos = toScreen(userCoords)
            drawCircle(
                color = UserLocationBlue.copy(alpha = pulseAlpha),
                radius = pulseRadius,
                center = userPos,
            )
            drawCircle(
                color = Color.White,
                radius = 16f,
                center = userPos,
            )
            drawCircle(
                color = UserLocationBlue,
                radius = 11.5f,
                center = userPos,
            )
        }

        // Top-left live GPS status chip
        Surface(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(6.dp)
                .minimumInteractiveComponentSize()
                .clickable(onClick = onRequestGps)
                .testTag("gps_status_chip"),
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = 2.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (isGpsLive) UserLocationBlue else MaterialTheme.colorScheme.primary),
                )
                Text(
                    text = if (isGpsLive) {
                        stringResource(R.string.gps_active)
                    } else {
                        stringResource(R.string.gps_startpoint)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        // Right-side map zoom & recenter controls (48dp touch targets)
        Column(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shadowElevation = 3.dp,
            ) {
                IconButton(
                    onClick = { zoom = (zoom + 0.8).coerceAtMost(18.0) },
                    modifier = Modifier.testTag("map_zoom_in"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "Zoom in",
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shadowElevation = 3.dp,
            ) {
                IconButton(
                    onClick = { zoom = (zoom - 0.8).coerceAtLeast(13.0) },
                    modifier = Modifier.testTag("map_zoom_out"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Remove,
                        contentDescription = "Zoom uit",
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary,
                shadowElevation = 3.dp,
            ) {
                IconButton(
                    onClick = {
                        centerLat = userCoords.lat
                        centerLng = userCoords.lng
                        zoom = 16.0
                        if (!isGpsLive) onRequestGps()
                    },
                    modifier = Modifier.testTag("map_recenter"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MyLocation,
                        contentDescription = stringResource(R.string.recenter_map_cd),
                        modifier = Modifier.size(20.dp),
                        tint = onPinColor,
                    )
                }
            }
        }

        // Bottom-left OpenStreetMap attribution pill + active destination tag
        Surface(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(10.dp),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
        ) {
            val destLabel = activeDestKey?.let { ParkLocations.all[it]?.label }
            Text(
                text = if (destLabel != null) {
                    "📍 $destLabel · © OpenStreetMap"
                } else {
                    "© Bos Buddy · OpenStreetMap"
                },
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun DrawScope.drawWoodlandBackdrop() {
    drawRect(color = Color(0xFFD5E6C3))
    val gridColor = Color(0xFFBBD3A2).copy(alpha = 0.55f)
    val step = 56f
    var x = 0f
    while (x < size.width) {
        drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
        x += step
    }
    var y = 0f
    while (y < size.height) {
        drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
        y += step
    }
}

private fun DrawScope.drawPolyline(
    points: List<Offset>,
    color: Color,
    strokeWidth: Float,
    dashed: Boolean,
) {
    if (points.size < 2) return
    val path = Path().apply {
        moveTo(points.first().x, points.first().y)
        for (i in 1 until points.size) {
            lineTo(points[i].x, points[i].y)
        }
    }
    val effect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(22f, 16f), 0f) else null
    // Subtle white halo for contrast over map tiles
    drawPath(
        path = path,
        color = Color.White.copy(alpha = 0.75f),
        style = Stroke(
            width = strokeWidth + 5f,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
            pathEffect = effect,
        ),
    )
    drawPath(
        path = path,
        color = color,
        style = Stroke(
            width = strokeWidth,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
            pathEffect = effect,
        ),
    )
}
