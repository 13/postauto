package app.postauto.ui

import android.content.Context
import android.graphics.PointF
import android.graphics.RectF
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.runtime.withFrameNanos
import androidx.activity.compose.BackHandler
import app.postauto.core.Notice
import app.postauto.core.StopTime
import app.postauto.data.Reminder
import app.postauto.presentation.Details
import app.postauto.presentation.MapCard
import app.postauto.presentation.MapHit
import app.postauto.presentation.MapSelection
import app.postauto.presentation.StopRole
import app.postauto.presentation.chooseHit
import app.postauto.presentation.mapCard
import org.maplibre.android.maps.MapLibreMap
import kotlin.math.sqrt
import app.postauto.presentation.GeoPoint
import app.postauto.presentation.distanceMeters
import com.google.gson.JsonArray
import androidx.compose.runtime.rememberUpdatedState
import app.postauto.core.Mode
import app.postauto.presentation.MapLineCount
import app.postauto.presentation.MapOtherVehicle
import org.maplibre.android.geometry.LatLng
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.doOnLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.postauto.R
import app.postauto.core.MAP_STYLE_URL
import app.postauto.core.PLAIN_MAP_STYLE
import app.postauto.map.OfflineMaps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.postauto.presentation.MapStopKind
import app.postauto.presentation.RideMap
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.TransitionOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/**
 * OpenFreeMap's vector style ([MAP_STYLE_URL]): no key; its sources carry the OpenStreetMap attribution MapLibre
 * shows. Without network and with the offline map installed, the same style pinned to the downloaded tiles
 * ([OfflineMaps.offlineStyle]); without network and without it, or when the style fails to load, a plain background
 * ([PLAIN_MAP_STYLE]) so the ride still shows.
 */
private const val STYLE_URL = MAP_STYLE_URL

/**
 * Full-screen map of the ride: [map] is recomputed from the details every second while it is open (ages tick, the
 * rider's bus is moved on between reports) and on every vehicle poll. MapLibre is set up here, on first open, so
 * nothing loads before. While it is open the poll also brings every other vehicle of the ride's lines
 * ([RideMap.others], smaller see-through badges); a chip per line switches them, a tap on one shows its line,
 * destination and the age of its position.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RideMapDialog(
    d: Details,
    map: RideMap,
    title: String,
    onDismiss: () -> Unit,
    live: Boolean = false,
    notices: List<Notice> = emptyList(),
    activeReminders: Set<String> = emptySet(),
    arrivalReminderFor: ((Int, StopTime) -> Reminder?)? = null,
    onToggleReminder: (Reminder) -> Unit = {},
    onDeparturesFrom: ((String) -> Unit)? = null,
) {
    // Lines whose other vehicles are switched off.
    var hidden by remember { mutableStateOf(emptySet<String>()) }
    var selection by remember { mutableStateOf<MapSelection?>(null) }
    val others = map.othersShown(hidden)
    // The tapped element's card; it closes by itself when the element is gone (left the feed, switched off).
    val card = mapCard(d, map.copy(others = others), selection, notices)
    var following by remember { mutableStateOf(false) }
    val camera = remember { CameraControl() }
    val ownPoint = map.vehicles.firstOrNull()?.point
    LaunchedEffect(following, ownPoint) { if (following && ownPoint != null) camera.centre(ownPoint) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // Back closes the card first, then the map.
        BackHandler(enabled = card != null) { selection = null }
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(title, maxLines = 1) },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
                )
            },
        ) { padding ->
            Box(Modifier.padding(padding).fillMaxSize()) {
                RideMapView(
                    map, others, card?.key,
                    onTap = { selection = it },
                    camera = camera,
                    onGesture = { following = false },
                    modifier = Modifier.fillMaxSize(),
                )
                Column(Modifier.align(Alignment.TopStart).fillMaxWidth()) {
                    // One chip per line of the ride: "All buses of line 201 · 4", on by default.
                    if (map.lineCounts.isNotEmpty()) {
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            map.lineCounts.forEach { c ->
                                val on = c.line !in hidden
                                FilterChip(
                                    selected = on,
                                    onClick = { hidden = if (on) hidden + c.line else hidden - c.line },
                                    label = { Text(lineChipText(c)) },
                                    leadingIcon = {
                                        if (on) {
                                            Icon(Icons.Default.Check, null, Modifier.size(FilterChipDefaults.IconSize))
                                        } else {
                                            Box(Modifier.size(10.dp).clip(CircleShape).background(Color(c.colorArgb)))
                                        }
                                    },
                                    colors = FilterChipDefaults.filterChipColors(containerColor = MaterialTheme.colorScheme.surface),
                                    elevation = FilterChipDefaults.filterChipElevation(elevation = 2.dp),
                                )
                            }
                        }
                    }
                    // "Updated 4 s ago", ticking.
                    map.updatedSeconds?.let { secs ->
                        Surface(
                            Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                            shadowElevation = 1.dp,
                        ) {
                            Text(
                                updatedText(secs),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
                when (card) {
                    is MapCard.Stop -> MapCardSurface({ selection = null }, Modifier.align(Alignment.BottomCenter)) {
                        val alarm = if (card.stop != null && card.role != StopRole.BOARD) {
                            card.stop?.let { st -> arrivalReminderFor?.invoke(card.leg, st) }
                        } else {
                            null
                        }
                        StopCardContent(
                            card, live, alarm, alarm != null && alarm.key in activeReminders, onToggleReminder,
                            onDeparturesFrom?.let { go -> { id: String -> onDismiss(); go(id) } },
                        ) { following = false; camera.centre(card.point) }
                    }
                    is MapCard.Vehicle -> MapCardSurface({ selection = null }, Modifier.align(Alignment.BottomCenter)) {
                        VehicleCardContent(card, following, { following = it }) { camera.centre(card.point) }
                    }
                    null -> {}
                }
            }
        }
    }
}

/** Moves the map's camera from outside the map view. */
private class CameraControl {
    var map: MapLibreMap? = null
    fun centre(p: GeoPoint) {
        map?.animateCamera(CameraUpdateFactory.newLatLng(LatLng(p.lat, p.lon)), 600)
    }
}

/** "All buses of line 201 · 4" (other modes: "vehicles"). */
@Composable
private fun lineChipText(c: MapLineCount): String =
    stringResource(if (c.mode == Mode.BUS) R.string.map_all_line else R.string.map_all_line_vehicles, c.line) + " · " + c.count

@Composable
private fun updatedText(secs: Long): String =
    if (secs >= 60) stringResource(R.string.map_updated_minutes, secs / 60) else stringResource(R.string.map_updated_seconds, secs)

/** A vehicle marker as drawn: where, which badge, which way, how see-through. */
private data class Marker(
    val key: String,
    val point: GeoPoint,
    val mode: Mode,
    val line: String,
    val argb: Long,
    val own: Boolean,
    val bearing: Double?,
    val opacity: Float,
    val label: String?,
    val selected: Boolean,
    /** Placed by live times, no GPS: drawn hollow. */
    val hollow: Boolean = false,
)

/** Markers glide to their new place over this long (a jump farther than [JUMP_METERS] is not animated). */
private const val GLIDE_MS = 1000.0
private const val JUMP_METERS = 2000.0

/** A glide sets its source at most this often a second (the map redraws whole each time). */
private const val GLIDE_FPS = 30

/** A marker moved by less than this on screen jumps (one frame); a glide steps by at least this much. */
private const val GLIDE_MIN_DP = 4f
private const val GLIDE_STEP_DP = 1.5f

/**
 * The MapLibre map. [others]: the other vehicles to draw; [selected]: key of the selected stop or vehicle (drawn
 * larger, a stop ringed); [onTap]: a tap selects what is under the finger (see [chooseHit]), or nothing (null) on
 * empty map. [camera] lets the cards move the view; [onGesture]: the user moved the map (following stops).
 */
@Composable
private fun RideMapView(
    map: RideMap,
    others: List<MapOtherVehicle>,
    selected: String?,
    onTap: (MapSelection?) -> Unit,
    camera: CameraControl,
    onGesture: () -> Unit,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val tap by rememberUpdatedState(onTap)
    val gesture by rememberUpdatedState(onGesture)
    val density = LocalDensity.current.density
    // A finger's width: 48 dp across.
    val tapRadius = 24 * density
    val mapView = remember { newMapView(context) }
    var style by remember { mutableStateOf<Style?>(null) }
    // Badge sizes by image name (for the chevron's distance).
    val badges = remember { HashMap<String, BadgeSize>() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, mapView) {
        // Replays the events up to the current state; ON_CREATE was done when the view was made.
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> {}
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            val state = lifecycle.currentState
            if (state.isAtLeast(Lifecycle.State.RESUMED)) mapView.onPause()
            if (state.isAtLeast(Lifecycle.State.STARTED)) mapView.onStop()
            mapView.onDestroy()
        }
    }
    LaunchedEffect(mapView) {
        val offlineStyle = withContext(Dispatchers.IO) { OfflineMaps.offlineStyle(context) }
        val online = OfflineMaps.isOnline(context)
        mapView.getMapAsync { m ->
            m.uiSettings.isRotateGesturesEnabled = false
            m.uiSettings.isTiltGesturesEnabled = false
            camera.map = m
            m.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) gesture()
            }
            // Any element within a finger's width: a vehicle before a stop, then the nearest; a badge right under
            // the finger counts as no distance (it is wider than its centre).
            m.addOnMapClickListener { ll ->
                val p = m.projection.toScreenLocation(ll)
                val r = tapRadius
                val layers = arrayOf("$STOPS-dots", "$OTHERS-badge", "$VEHICLES-badge")
                val under = m.queryRenderedFeatures(p, "$OTHERS-badge", "$VEHICLES-badge").mapNotNull { it.getStringProperty(KEY) }.toSet()
                val hits = m.queryRenderedFeatures(RectF(p.x - r, p.y - r, p.x + r, p.y + r), *layers).mapNotNull { f ->
                    val key = f.getStringProperty(KEY) ?: return@mapNotNull null
                    val at = (f.geometry() as? Point) ?: return@mapNotNull null
                    val d = if (key in under) 0f else sqrt(distanceSq(m.projection.toScreenLocation(LatLng(at.latitude(), at.longitude())), p))
                    MapHit(if (f.getStringProperty(TYPE) == "stop") MapSelection.Stop(key) else MapSelection.Vehicle(key), d)
                }
                tap(chooseHit(hits, r))
                true
            }
            val builder = when {
                offlineStyle != null -> Style.Builder().fromJson(offlineStyle)
                !online -> Style.Builder().fromJson(PLAIN_MAP_STYLE)
                else -> Style.Builder().fromUri(STYLE_URL)
            }
            // The plain style has no fonts: its layers go without text (a label waiting for a font that cannot load
            // would hold back the stops drawn with it).
            var plain = offlineStyle == null && !online
            val loaded = Style.OnStyleLoaded { s ->
                addLayers(s, text = !plain)
                // Symbols are not faded in after placement: every update of a vehicle source places its badges anew,
                // and each fade redrew the whole map for 300 ms (≈16 frames per second the rider's bus moved on).
                s.transition = TransitionOptions(s.transition.duration, s.transition.delay, false)
                style = s
            }
            // The style did not load (server down, network gone meanwhile): the plain one, once.
            mapView.addOnDidFailLoadingMapListener {
                if (!plain) {
                    plain = true
                    m.setStyle(Style.Builder().fromJson(PLAIN_MAP_STYLE), loaded)
                }
            }
            m.setStyle(builder, loaded)
            // First view: the whole ride, before the style has even loaded.
            mapView.doOnLayout {
                val b = map.bounds
                val pad = (48 * context.resources.displayMetrics.density).toInt()
                m.moveCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(b.north, b.east, b.south, b.west), pad))
            }
        }
    }
    LaunchedEffect(style, map.lines) {
        style?.getSourceAs<GeoJsonSource>(LINES)?.setGeoJson(linesOf(map))
    }
    LaunchedEffect(style, map.stops) {
        style?.getSourceAs<GeoJsonSource>(STOPS)?.setGeoJson(stopsOf(map))
    }
    // The selected stop gets a ring.
    LaunchedEffect(style, selected) {
        style?.getLayerAs<CircleLayer>("$STOPS-selected")?.setFilter(Expression.eq(Expression.get(KEY), selected ?: ""))
    }
    val ownLabel = stringResource(R.string.map_your_bus)
    val ownOther = stringResource(R.string.map_your_vehicle)
    val estimated = stringResource(R.string.map_estimated)
    val estimatedPosition = stringResource(R.string.estimated_position)
    val own = map.vehicles.map { v ->
        Marker(
            v.key, v.point, v.mode, v.line, v.colorArgb, own = true, v.bearing,
            opacity = if (v.stale) 0.5f else 1f,
            label = (if (v.mode == Mode.BUS) ownLabel else ownOther) + when {
                v.fromTimes -> " · $estimatedPosition"
                v.estimated -> " · $estimated"
                else -> ""
            },
            selected = v.key == selected,
            hollow = v.fromTimes,
        )
    }
    val other = others.map { v ->
        Marker(
            v.key, v.point, v.mode, v.line, v.colorArgb, own = false, v.bearing,
            opacity = when {
                v.key == selected -> 1f
                v.stale -> 0.35f
                else -> 0.8f
            },
            label = null, selected = v.key == selected, hollow = v.fromTimes,
        )
    }
    // Each source is set only when its own markers change: the rider's bus moves on every second, the others only
    // with a poll (or a tap, or a line switched off).
    val ownDrawn = remember { Drawn() }
    val otherDrawn = remember { Drawn() }
    LaunchedEffect(style, own) {
        val s = style ?: return@LaunchedEffect
        addImages(s, own, badges, density)
        glide(s, VEHICLES, own, ownDrawn, badges, camera.map, density)
    }
    LaunchedEffect(style, other) {
        val s = style ?: return@LaunchedEffect
        addImages(s, other, badges, density)
        glide(s, OTHERS, other, otherDrawn, badges, camera.map, density)
    }
    AndroidView(factory = { mapView }, modifier = modifier)
}

/**
 * What a vehicle source shows now: each marker's drawn place (for gliding on from it) and the markers last set, on
 * [style]. A new style's sources start empty: then nothing is drawn yet (see [glide]).
 */
private class Drawn {
    val at = HashMap<String, GeoPoint>()
    var markers: List<Marker> = emptyList()
    var style: Style? = null
}

/** The badge and chevron images of [markers] on [s] (made once per look). */
private fun addImages(s: Style, markers: List<Marker>, badges: MutableMap<String, BadgeSize>, density: Float) {
    for (mk in markers) {
        val name = badgeName(mk.mode, mk.line, mk.argb, mk.own, mk.hollow)
        if (name !in badges || s.getImage(name) == null) {
            val b = drawBadge(density, mk.mode, mk.line, mk.argb, mk.own, mk.hollow)
            s.addImage(name, b.bitmap)
            badges[name] = b.size
        }
        val chevron = chevronName(mk.argb)
        if (s.getImage(chevron) == null) s.addImage(chevron, drawChevron(density, mk.argb))
    }
}

/**
 * Sets [markers] on the source [source], gliding the ones whose place changed from where they are drawn ([drawn]).
 * Every new frame of the source is a whole redraw of the map, so only what shows: at most [GLIDE_FPS] a second, and
 * only once a marker has moved by [GLIDE_STEP_DP] on screen ([map]'s projection). A move shorter than [GLIDE_MIN_DP]
 * (the rider's bus moved on by a few metres in a second, seen from afar) is not glided: one frame, not thirty.
 */
private suspend fun glide(
    s: Style,
    source: String,
    markers: List<Marker>,
    drawn: Drawn,
    badges: Map<String, BadgeSize>,
    map: MapLibreMap?,
    density: Float,
) {
    fun dp(a: GeoPoint, b: GeoPoint): Float {
        val m = map ?: return Float.MAX_VALUE
        val pa = m.projection.toScreenLocation(LatLng(a.lat, a.lon))
        val pb = m.projection.toScreenLocation(LatLng(b.lat, b.lon))
        return sqrt(distanceSq(pa, pb)) / density
    }
    if (drawn.style !== s) {
        // A new style (the plain one after a failed load): its source is empty, so everything is set at once.
        drawn.at.clear()
        drawn.markers = emptyList()
        drawn.style = s
    }
    val from = HashMap(drawn.at)
    val moving = markers.filter { mk ->
        val a = from[mk.key]
        a != null && a != mk.point && distanceMeters(a, mk.point) <= JUMP_METERS && dp(a, mk.point) >= GLIDE_MIN_DP
    }.map { it.key }.toSet()
    fun set(placed: List<Pair<Marker, GeoPoint>>) {
        s.getSourceAs<GeoJsonSource>(source)?.setGeoJson(markersOf(placed, badges))
        placed.forEach { (mk, p) -> drawn.at[mk.key] = p }
        drawn.markers = markers
    }
    if (moving.isEmpty()) {
        set(markers.map { it to it.point })
    } else {
        // Anything else changed too (a tap, an age gone stale, a marker come or jumped): shown at once, not with the
        // first step of the glide.
        var pending = markers.map { it.copy(point = NOWHERE) } != drawn.markers.map { it.copy(point = NOWHERE) } ||
            markers.any { it.key !in moving && from[it.key] != it.point }
        val start = withFrameNanos { it }
        var last: Long? = null
        while (true) {
            val frame = withFrameNanos { it }
            val f = ((frame - start) / 1e6 / GLIDE_MS).coerceIn(0.0, 1.0)
            if (f < 1.0 && last != null && frame - last < 1_000_000_000L / GLIDE_FPS) continue
            val e = f * (2 - f)
            val placed = markers.map { mk ->
                val a = from[mk.key]
                mk to if (a == null || f >= 1.0 || mk.key !in moving) mk.point else GeoPoint(a.lat + (mk.point.lat - a.lat) * e, a.lon + (mk.point.lon - a.lon) * e)
            }
            val step = f >= 1.0 || pending || placed.any { (mk, p) -> mk.key in moving && dp(drawn.at[mk.key] ?: p, p) >= GLIDE_STEP_DP }
            if (step) {
                set(placed)
                pending = false
                last = frame
            }
            if (f >= 1.0) break
        }
    }
    drawn.at.keys.retainAll(markers.map { it.key }.toSet())
}

private val NOWHERE = GeoPoint(0.0, 0.0)

private fun newMapView(context: Context): MapView {
    MapLibre.getInstance(context.applicationContext)
    return MapView(context).apply { onCreate(null) }
}

private const val LINES = "ride-lines"
private const val STOPS = "ride-stops"
private const val VEHICLES = "ride-vehicles"
private const val OTHERS = "line-vehicles"
private const val KEY = "key"
private const val SELECTED = "selected"
private const val COLOR = "color"
private const val KIND = "kind"
private const val NAME = "name"
private const val WALK = "walk"
private const val IMAGE = "image"
private const val CHEVRON = "chevron"
private const val BEARING = "bearing"
private const val OFFSET = "offset"
private const val OPACITY = "opacity"
private const val LABEL = "label"
private const val TYPE = "type"

private fun hex(argb: Long) = String.format(java.util.Locale.ROOT, "#%06X", argb and 0xFFFFFF)

private val color: Expression get() = Expression.toColor(Expression.get(COLOR))

/** The ride's layers on [s]; [text]: with stop names and the own vehicle's label (the style has fonts). */
private fun addLayers(s: Style, text: Boolean = true) {
    s.addSource(GeoJsonSource(LINES))
    s.addSource(GeoJsonSource(STOPS))
    s.addLayer(
        LineLayer("$LINES-ride", LINES).withFilter(Expression.eq(Expression.get(WALK), false)).withProperties(
            PropertyFactory.lineColor(color),
            PropertyFactory.lineWidth(5f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ),
    )
    s.addLayer(
        LineLayer("$LINES-walk", LINES).withFilter(Expression.eq(Expression.get(WALK), true)).withProperties(
            PropertyFactory.lineColor(color),
            PropertyFactory.lineWidth(4f),
            PropertyFactory.lineDasharray(arrayOf(1f, 1.5f)),
        ),
    )
    val end = Expression.any(
        Expression.eq(Expression.get(KIND), MapStopKind.BOARD.name),
        Expression.eq(Expression.get(KIND), MapStopKind.ALIGHT.name),
        Expression.eq(Expression.get(KIND), MapStopKind.PLACE.name),
    )
    // Like the stop list: small dots on the line, open circles where the rider gets on and off.
    s.addLayer(
        CircleLayer("$STOPS-dots", STOPS).withProperties(
            PropertyFactory.circleRadius(Expression.switchCase(end, Expression.literal(7f), Expression.literal(4f))),
            PropertyFactory.circleColor(Expression.switchCase(end, Expression.color(android.graphics.Color.WHITE), color)),
            PropertyFactory.circleStrokeColor(color),
            PropertyFactory.circleStrokeWidth(Expression.switchCase(end, Expression.literal(3f), Expression.literal(1.5f))),
        ),
    )
    s.addLayer(
        CircleLayer("$STOPS-selected", STOPS).withFilter(Expression.eq(Expression.get(KEY), "")).withProperties(
            PropertyFactory.circleRadius(13f),
            PropertyFactory.circleColor(color),
            PropertyFactory.circleOpacity(0.25f),
            PropertyFactory.circleStrokeColor(color),
            PropertyFactory.circleStrokeWidth(3f),
        ),
    )
    if (text) s.addLayer(
        SymbolLayer("$STOPS-names", STOPS).withFilter(end).withProperties(
            PropertyFactory.textField(Expression.get(NAME)),
            PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
            PropertyFactory.textSize(13f),
            PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
            PropertyFactory.textOffset(arrayOf(0f, 0.8f)),
            PropertyFactory.textHaloColor(android.graphics.Color.WHITE),
            PropertyFactory.textHaloWidth(1.5f),
            PropertyFactory.textOptional(true),
        ),
    )
    // The vehicles above the stops: badges (rounded, with the line number, unlike the round stop dots), the chevron
    // of the heading just outside them, the rider's own above the others.
    s.addSource(GeoJsonSource(OTHERS))
    s.addSource(GeoJsonSource(VEHICLES))
    addMarkerLayers(s, OTHERS, text)
    addMarkerLayers(s, VEHICLES, text)
}

private fun addMarkerLayers(s: Style, source: String, text: Boolean) {
    s.addLayer(
        SymbolLayer("$source-chevron", source).withFilter(Expression.has(BEARING)).withProperties(
            PropertyFactory.iconImage(Expression.get(CHEVRON)),
            PropertyFactory.iconRotate(Expression.get(BEARING)),
            PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            PropertyFactory.iconOffset(Expression.get(OFFSET)),
            // A see-through arrow is lost on the line under it: only a stale one is faded.
            PropertyFactory.iconOpacity(Expression.min(Expression.literal(1f), Expression.product(Expression.get(OPACITY), Expression.literal(1.25f)))),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
        ),
    )
    val badge = SymbolLayer("$source-badge", source).withProperties(
        PropertyFactory.iconImage(Expression.get(IMAGE)),
        PropertyFactory.iconSize(Expression.switchCase(Expression.eq(Expression.get(SELECTED), true), Expression.literal(1.25f), Expression.literal(1f))),
        PropertyFactory.iconOpacity(Expression.get(OPACITY)),
        PropertyFactory.iconAllowOverlap(true),
        PropertyFactory.iconIgnorePlacement(true),
    )
    if (text) badge.setProperties(
            PropertyFactory.textField(Expression.coalesce(Expression.get(LABEL), Expression.literal(""))),
            PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
            PropertyFactory.textSize(12f),
            PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
            PropertyFactory.textOffset(arrayOf(0f, 1.6f)),
            PropertyFactory.textHaloColor(android.graphics.Color.WHITE),
            PropertyFactory.textHaloWidth(1.5f),
            PropertyFactory.textAllowOverlap(true),
            PropertyFactory.textOpacity(Expression.get(OPACITY)),
    )
    s.addLayer(badge)
}

private fun point(p: app.postauto.presentation.GeoPoint) = Point.fromLngLat(p.lon, p.lat)

private fun linesOf(map: RideMap) = FeatureCollection.fromFeatures(
    map.lines.map { l ->
        Feature.fromGeometry(LineString.fromLngLats(l.points.map(::point))).apply {
            addStringProperty(COLOR, hex(l.colorArgb))
            addBooleanProperty(WALK, l.walk)
        }
    },
)

private fun stopsOf(map: RideMap) = FeatureCollection.fromFeatures(
    map.stops.map { st ->
        Feature.fromGeometry(point(st.point)).apply {
            addStringProperty(COLOR, hex(st.colorArgb))
            addStringProperty(KIND, st.kind.name)
            addStringProperty(NAME, st.name)
            addStringProperty(KEY, st.key)
            addStringProperty(TYPE, "stop")
        }
    },
)

private fun markersOf(placed: List<Pair<Marker, GeoPoint>>, badges: Map<String, BadgeSize>) = FeatureCollection.fromFeatures(
    placed.map { (mk, p) ->
        Feature.fromGeometry(point(p)).apply {
            addStringProperty(KEY, mk.key)
            addStringProperty(TYPE, "vehicle")
            val image = badgeName(mk.mode, mk.line, mk.argb, mk.own, mk.hollow)
            addStringProperty(IMAGE, image)
            addStringProperty(CHEVRON, chevronName(mk.argb))
            addNumberProperty(OPACITY, mk.opacity)
            addBooleanProperty(SELECTED, mk.selected)
            mk.label?.let { addStringProperty(LABEL, it) }
            val size = badges[image]
            if (mk.bearing != null && size != null) {
                addNumberProperty(BEARING, mk.bearing)
                // The offset is turned with the icon: "up" is the heading, so straight up by the distance to the edge.
                addProperty(OFFSET, JsonArray().apply { add(0f); add(-chevronDistance(size, mk.bearing)) })
            }
        }
    },
)

private fun distanceSq(a: PointF, b: PointF): Float = (a.x - b.x) * (a.x - b.x) + (a.y - b.y) * (a.y - b.y)
