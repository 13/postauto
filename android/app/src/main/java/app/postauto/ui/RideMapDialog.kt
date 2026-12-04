package app.postauto.ui

import android.content.Context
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
 * Full-screen map of the ride: [map] is recomputed from the details on every vehicle poll, so the vehicle moves
 * without a poller of its own. MapLibre is set up here, on first open, so nothing loads before.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RideMapDialog(map: RideMap, title: String, onDismiss: () -> Unit) {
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
                RideMapView(map, Modifier.fillMaxSize())
                // What the big dot is.
                map.vehicles.firstOrNull()?.let { v ->
                    Surface(
                        Modifier.align(Alignment.TopStart).padding(12.dp),
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                        shadowElevation = 2.dp,
                    ) {
                        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(12.dp).clip(CircleShape).background(Color(v.colorArgb)))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.map_vehicle), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RideMapView(map: RideMap, modifier: Modifier) {
    val context = LocalContext.current
    val mapView = remember { newMapView(context) }
    var style by remember { mutableStateOf<Style?>(null) }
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
    LaunchedEffect(style, map) {
        val s = style ?: return@LaunchedEffect
        s.getSourceAs<GeoJsonSource>(LINES)?.setGeoJson(linesOf(map))
        s.getSourceAs<GeoJsonSource>(STOPS)?.setGeoJson(stopsOf(map))
        s.getSourceAs<GeoJsonSource>(VEHICLES)?.setGeoJson(vehiclesOf(map))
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
private const val COLOR = "color"
private const val KIND = "kind"
private const val NAME = "name"
private const val WALK = "walk"

private fun hex(argb: Long) = String.format(java.util.Locale.ROOT, "#%06X", argb and 0xFFFFFF)

private val color: Expression get() = Expression.toColor(Expression.get(COLOR))

private fun addLayers(s: Style) {
    s.addSource(GeoJsonSource(LINES))
    s.addSource(GeoJsonSource(STOPS))
    s.addSource(GeoJsonSource(VEHICLES))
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
    s.addLayer(
        CircleLayer(VEHICLES, VEHICLES).withProperties(
            PropertyFactory.circleRadius(10f),
            PropertyFactory.circleColor(color),
            PropertyFactory.circleStrokeColor(android.graphics.Color.WHITE),
            PropertyFactory.circleStrokeWidth(3f),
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

private fun vehiclesOf(map: RideMap) = FeatureCollection.fromFeatures(
    map.vehicles.map { v -> Feature.fromGeometry(point(v.point)).apply { addStringProperty(COLOR, hex(v.colorArgb)) } },
)
