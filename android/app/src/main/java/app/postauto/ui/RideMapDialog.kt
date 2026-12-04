package app.postauto.ui

import android.content.Context
import android.graphics.PointF
import android.graphics.RectF
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.runtime.withFrameNanos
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
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/** OpenFreeMap's vector style: no key; its sources carry the OpenStreetMap attribution MapLibre shows. */
private const val STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"

/**
 * Full-screen map of the ride: [map] is recomputed from the details every second while it is open (ages tick, the
 * rider's bus is moved on between reports) and on every vehicle poll. MapLibre is set up here, on first open, so
 * nothing loads before. While it is open the poll also brings every other vehicle of the ride's lines
 * ([RideMap.others], smaller see-through badges); a chip per line switches them, a tap on one shows its line,
 * destination and the age of its position.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RideMapDialog(map: RideMap, title: String, onDismiss: () -> Unit) {
    // Lines whose other vehicles are switched off.
    var hidden by remember { mutableStateOf(emptySet<String>()) }
    var selected by remember { mutableStateOf<String?>(null) }
    val others = map.othersShown(hidden)
    val tapped = others.firstOrNull { it.key == selected }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(title, maxLines = 1) },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
                )
            },
        ) { padding ->
            Box(Modifier.padding(padding).fillMaxSize()) {
                RideMapView(map, others, tapped?.key, { selected = it }, Modifier.fillMaxSize())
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
                // The tapped vehicle: "1 → Maria Himmelfahrt · 20 s ago".
                tapped?.let { v ->
                    Surface(
                        Modifier.align(Alignment.BottomCenter).padding(16.dp).clickable { selected = null },
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surface,
                        shadowElevation = 4.dp,
                    ) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(12.dp).clip(CircleShape).background(Color(v.colorArgb)))
                            Spacer(Modifier.width(10.dp))
                            Text(otherVehicleText(v), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}

/** "All buses of line 201 · 4" (other modes: "vehicles"). */
@Composable
private fun lineChipText(c: MapLineCount): String =
    stringResource(if (c.mode == Mode.BUS) R.string.map_all_line else R.string.map_all_line_vehicles, c.line) + " · " + c.count

@Composable
private fun updatedText(secs: Long): String =
    if (secs >= 60) stringResource(R.string.map_updated_minutes, secs / 60) else stringResource(R.string.map_updated_seconds, secs)

/** "1 → Maria Himmelfahrt · 20 s ago" ("1 · 20 s ago" when its trip is unknown). */
@Composable
private fun otherVehicleText(v: MapOtherVehicle): String {
    val age = stringResource(if (v.ageInMinutes) R.string.age_minutes else R.string.age_seconds, v.ageValue)
    val head = v.destination?.let { "${v.line} → $it" } ?: v.line
    return "$head · $age"
}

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
)

/** Markers glide to their new place over this long (a jump farther than [JUMP_METERS] is not animated). */
private const val GLIDE_MS = 1000.0
private const val JUMP_METERS = 2000.0

/**
 * The MapLibre map. [others]: the other vehicles to draw; [selected]: key of the tapped one (drawn larger);
 * [onTap]: a tap selects the other vehicle under it, or clears the selection (null) elsewhere.
 */
@Composable
private fun RideMapView(map: RideMap, others: List<MapOtherVehicle>, selected: String?, onTap: (String?) -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val tap by rememberUpdatedState(onTap)
    val density = LocalDensity.current.density
    val tapRadius = 24 * density
    val mapView = remember { newMapView(context) }
    var style by remember { mutableStateOf<Style?>(null) }
    // Badge sizes by image name (for the chevron's distance), and where each marker is drawn now (for gliding).
    val badges = remember { HashMap<String, BadgeSize>() }
    val drawn = remember { HashMap<String, GeoPoint>() }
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
        mapView.getMapAsync { m ->
            m.uiSettings.isRotateGesturesEnabled = false
            m.uiSettings.isTiltGesturesEnabled = false
            // Other vehicles: a tap within a finger's width of a badge selects it.
            m.addOnMapClickListener { ll ->
                val p = m.projection.toScreenLocation(ll)
                val r = tapRadius
                val hit = m.queryRenderedFeatures(RectF(p.x - r, p.y - r, p.x + r, p.y + r), "$OTHERS-badge")
                    .minByOrNull { f -> (f.geometry() as? Point)?.let { distanceSq(m.projection.toScreenLocation(LatLng(it.latitude(), it.longitude())), p) } ?: Float.MAX_VALUE }
                tap(hit?.getStringProperty(KEY))
                hit != null
            }
            m.setStyle(Style.Builder().fromUri(STYLE_URL)) { s ->
                addLayers(s)
                style = s
            }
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
    val ownLabel = stringResource(R.string.map_your_bus)
    val ownOther = stringResource(R.string.map_your_vehicle)
    val estimated = stringResource(R.string.map_estimated)
    val markers = map.vehicles.map { v ->
        Marker(
            v.key, v.point, v.mode, v.line, v.colorArgb, own = true, v.bearing,
            opacity = if (v.stale) 0.5f else 1f,
            label = (if (v.mode == Mode.BUS) ownLabel else ownOther) + if (v.estimated) " · $estimated" else "",
            selected = false,
        )
    } + others.map { v ->
        Marker(
            v.key, v.point, v.mode, v.line, v.colorArgb, own = false, v.bearing,
            opacity = when {
                v.key == selected -> 1f
                v.stale -> 0.35f
                else -> 0.8f
            },
            label = null, selected = v.key == selected,
        )
    }
    LaunchedEffect(style, markers) {
        val s = style ?: return@LaunchedEffect
        for (mk in markers) {
            val name = badgeName(mk.mode, mk.line, mk.argb, mk.own)
            if (name !in badges || s.getImage(name) == null) {
                val b = drawBadge(density, mk.mode, mk.line, mk.argb, mk.own)
                s.addImage(name, b.bitmap)
                badges[name] = b.size
            }
            val chevron = chevronName(mk.argb)
            if (s.getImage(chevron) == null) s.addImage(chevron, drawChevron(density, mk.argb))
        }
        // Glide from where each marker is drawn to its new place.
        val from = HashMap(drawn)
        val start = withFrameNanos { it }
        while (true) {
            val f = withFrameNanos { ((it - start) / 1e6 / GLIDE_MS).coerceIn(0.0, 1.0) }
            val e = f * (2 - f)
            val placed = markers.map { mk ->
                val a = from[mk.key]
                val p = if (a == null || f >= 1.0 || distanceMeters(a, mk.point) > JUMP_METERS) {
                    mk.point
                } else {
                    GeoPoint(a.lat + (mk.point.lat - a.lat) * e, a.lon + (mk.point.lon - a.lon) * e)
                }
                drawn[mk.key] = p
                mk to p
            }
            s.getSourceAs<GeoJsonSource>(VEHICLES)?.setGeoJson(markersOf(placed.filter { it.first.own }, badges))
            s.getSourceAs<GeoJsonSource>(OTHERS)?.setGeoJson(markersOf(placed.filter { !it.first.own }, badges))
            if (f >= 1.0) break
        }
        drawn.keys.retainAll(markers.map { it.key }.toSet())
    }
    AndroidView(factory = { mapView }, modifier = modifier)
}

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

private fun hex(argb: Long) = String.format(java.util.Locale.ROOT, "#%06X", argb and 0xFFFFFF)

private val color: Expression get() = Expression.toColor(Expression.get(COLOR))

private fun addLayers(s: Style) {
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
    addMarkerLayers(s, OTHERS)
    addMarkerLayers(s, VEHICLES)
}

private fun addMarkerLayers(s: Style, source: String) {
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
    s.addLayer(
        SymbolLayer("$source-badge", source).withProperties(
            PropertyFactory.iconImage(Expression.get(IMAGE)),
            PropertyFactory.iconSize(Expression.switchCase(Expression.eq(Expression.get(SELECTED), true), Expression.literal(1.25f), Expression.literal(1f))),
            PropertyFactory.iconOpacity(Expression.get(OPACITY)),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.textField(Expression.coalesce(Expression.get(LABEL), Expression.literal(""))),
            PropertyFactory.textFont(arrayOf("Noto Sans Bold")),
            PropertyFactory.textSize(12f),
            PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
            PropertyFactory.textOffset(arrayOf(0f, 1.6f)),
            PropertyFactory.textHaloColor(android.graphics.Color.WHITE),
            PropertyFactory.textHaloWidth(1.5f),
            PropertyFactory.textAllowOverlap(true),
            PropertyFactory.textOpacity(Expression.get(OPACITY)),
        ),
    )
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
        }
    },
)

private fun markersOf(placed: List<Pair<Marker, GeoPoint>>, badges: Map<String, BadgeSize>) = FeatureCollection.fromFeatures(
    placed.map { (mk, p) ->
        Feature.fromGeometry(point(p)).apply {
            addStringProperty(KEY, mk.key)
            val image = badgeName(mk.mode, mk.line, mk.argb, mk.own)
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
