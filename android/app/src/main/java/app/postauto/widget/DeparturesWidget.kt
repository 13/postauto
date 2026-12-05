package app.postauto.widget

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.CircularProgressIndicator
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextDecoration
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider as GlanceColor
import app.postauto.MainActivity
import app.postauto.PostautoApp
import app.postauto.R
import app.postauto.core.Mode
import app.postauto.core.Source
import app.postauto.core.hm
import app.postauto.core.minusMinutes
import app.postauto.core.nowLocal
import app.postauto.core.plusMinutes
import app.postauto.data.WIDGET_LOAD_TIMEOUT_MS
import app.postauto.ui.lineColor
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDateTime

/**
 * Each placed widget keeps in its own Glance state what it shows (or "automatic"), the last data it loaded,
 * and whether a load is running or the last one failed. Departed buses are dropped when the widget is drawn,
 * and [WidgetTicker] redraws it whenever the next one leaves, so it never shows a bus that has gone.
 */
internal object WidgetKeys {
    val FROM_ID = stringPreferencesKey("from_id")
    val FROM_NAME = stringPreferencesKey("from_name")
    val TO_ID = stringPreferencesKey("to_id")
    val TO_NAME = stringPreferencesKey("to_name")
    val DATA = stringPreferencesKey("data")
    val LOADING_SINCE = longPreferencesKey("loading_since")
    val FAILED = booleanPreferencesKey("failed")
    val STAMP = longPreferencesKey("stamp")

    /** A load that started longer ago than this died with its process. */
    const val LOADING_TIMEOUT_MS = 60_000L
}

internal object WidgetState {
    /** The stop chosen for this widget, or null for "automatic". */
    fun chosen(p: Preferences): WidgetTarget? = p[WidgetKeys.FROM_ID]?.let {
        WidgetTarget(it, p[WidgetKeys.FROM_NAME].orEmpty(), p[WidgetKeys.TO_ID], p[WidgetKeys.TO_NAME])
    }

    /** Automatic: the first favourite, or else the last search; skipping addresses and places (see [Favorite.fitsWidget]). */
    fun automatic(context: Context): WidgetTarget? {
        val prefs = (context.applicationContext as PostautoApp).prefs
        return automaticTarget(prefs.favorites.value, prefs.lastSearch)
    }

    /** A chosen stop that is a favourite uses the favourite's current line filter. */
    fun resolve(context: Context, p: Preferences): WidgetTarget? = chosen(p)?.let { c ->
        val prefs = (context.applicationContext as PostautoApp).prefs
        prefs.favorites.value.firstOrNull { it.key == c.key }?.let { c.copy(lines = WidgetTarget.of(it).lines) } ?: c
    } ?: automatic(context)

    /** Data for the target the widget shows now; data loaded for an earlier choice or filter does not count. */
    fun data(p: Preferences, target: WidgetTarget?): WidgetData? =
        target?.let { t -> WidgetData.decode(p[WidgetKeys.DATA])?.takeIf { it.targetKey == t.dataKey } }

    fun loading(p: Preferences): Boolean =
        p[WidgetKeys.LOADING_SINCE]?.let { System.currentTimeMillis() - it < WidgetKeys.LOADING_TIMEOUT_MS } == true

    fun failed(p: Preferences): Boolean = p[WidgetKeys.FAILED] == true

    fun setTarget(p: MutablePreferences, t: WidgetTarget?) {
        if (t == null) {
            p.remove(WidgetKeys.FROM_ID); p.remove(WidgetKeys.FROM_NAME); p.remove(WidgetKeys.TO_ID); p.remove(WidgetKeys.TO_NAME)
        } else {
            p[WidgetKeys.FROM_ID] = t.fromId
            p[WidgetKeys.FROM_NAME] = t.fromName
            if (t.toId != null) p[WidgetKeys.TO_ID] = t.toId else p.remove(WidgetKeys.TO_ID)
            if (t.toName != null) p[WidgetKeys.TO_NAME] = t.toName else p.remove(WidgetKeys.TO_NAME)
        }
        p.remove(WidgetKeys.FAILED)
    }

    fun setLoading(p: MutablePreferences) {
        p[WidgetKeys.LOADING_SINCE] = System.currentTimeMillis()
    }

    /**
     * Stores a finished load. [current] is what the widget shows now: rows loaded for another filter are dropped
     * (the old rows stay, loading ends), so a slow load that was overtaken never replaces the current one.
     */
    fun setResult(p: MutablePreferences, data: WidgetData?, current: WidgetTarget?) {
        p.remove(WidgetKeys.LOADING_SINCE)
        if (data != null && data.targetKey != current?.dataKey) return
        if (data != null) {
            p[WidgetKeys.DATA] = data.encode()
            p.remove(WidgetKeys.FAILED)
        } else {
            p[WidgetKeys.FAILED] = true // keep the old rows: better than an empty widget
        }
    }
}

/** The widget's texts, loaded once per session before Glance composes. */
private class WidgetTexts(
    val tapToSetup: String,
    val refresh: String,
    val noData: String,
    val loading: String,
    val noDepartures: String,
    private val livePattern: String,
    private val stalePattern: String,
    private val failedPattern: String,
    private val thenPattern: String,
    val offline: String,
    private val offlineDelaysPattern: String,
) {
    fun offlineDelays(time: String) = offlineDelaysPattern.replace(ARG, time)
    fun live(time: String) = livePattern.replace(ARG, time)
    fun stale(time: String) = stalePattern.replace(ARG, time)
    fun failed(time: String) = failedPattern.replace(ARG, time)
    fun then(times: String) = thenPattern.replace(ARG, times)

    companion object {
        private const val ARG = "\u0000"

        fun load(context: Context) = WidgetTexts(
            context.getString(R.string.widget_tap_to_setup),
            context.getString(R.string.widget_refresh),
            context.getString(R.string.widget_no_data),
            context.getString(R.string.widget_updating),
            context.getString(R.string.no_departures),
            context.getString(R.string.live_updated, ARG),
            context.getString(R.string.widget_stale, ARG),
            context.getString(R.string.widget_failed, ARG),
            context.getString(R.string.widget_then, ARG),
            context.getString(R.string.offline_timetable),
            context.getString(R.string.widget_offline_delays, ARG),
        )
    }
}

class DeparturesWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact
    override val stateDefinition = PreferencesGlanceStateDefinition
    override val previewSizeMode = SizeMode.Responsive(setOf(DpSize(250.dp, 150.dp), DpSize(180.dp, 70.dp)))

    override suspend fun provideGlance(context: Context, id: GlanceId) = coroutineScope {
        val texts = WidgetTexts.load(context)
        val p = getAppWidgetState(context, PreferencesGlanceStateDefinition, id)
        val target = WidgetState.resolve(context, p)
        // Placed, restored after a reboot, or "automatic" now points elsewhere: load what is missing.
        if (target != null && WidgetState.data(p, target) == null && !WidgetState.loading(p)) {
            launch { refresh(context, listOf(id)) }
        } else {
            launch { WidgetTicker.schedule(context) } // alarms do not survive a reboot
        }
        provideContent {
            val state = currentState<Preferences>() // a new stamp, target or data recomposes
            val shown = WidgetState.resolve(context, state)
            GlanceTheme {
                WidgetContent(
                    shown,
                    WidgetState.data(state, shown),
                    WidgetState.loading(state),
                    WidgetState.failed(state),
                    nowLocal(),
                    texts,
                )
            }
        }
    }

    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        val texts = WidgetTexts.load(context)
        val now = nowLocal()
        val base = LocalDateTime(now.date, kotlinx.datetime.LocalTime(now.hour, now.minute))
        val target = WidgetTarget("", context.getString(R.string.widget_preview_stop), null, null)
        val rows = listOf(
            WidgetRow(base.plusMinutes(4), base.plusMinutes(6), null, "201", Mode.BUS, context.getString(R.string.widget_preview_dest1), false),
            WidgetRow(base.plusMinutes(12), base.plusMinutes(12), null, "110", Mode.BUS, context.getString(R.string.widget_preview_dest2), false),
            WidgetRow(base.plusMinutes(27), null, null, "R", Mode.TRAIN, context.getString(R.string.widget_preview_dest3), false),
            WidgetRow(base.plusMinutes(34), null, null, "201", Mode.BUS, context.getString(R.string.widget_preview_dest1), false),
        )
        val data = WidgetData(target.key, rows, Source.LIVE, base.minusMinutes(1))
        provideContent { GlanceTheme { WidgetContent(target, data, loading = false, failed = false, now = base, texts = texts) } }
    }

    companion object {
        private suspend fun ids(context: Context) =
            GlanceAppWidgetManager(context).getGlanceIds(DeparturesWidget::class.java)

        /** Writes this widget's state and redraws it. */
        internal suspend fun edit(context: Context, id: GlanceId, block: (MutablePreferences) -> Unit) {
            updateAppWidgetState(context, id) { p ->
                block(p)
                p[WidgetKeys.STAMP] = System.nanoTime()
            }
            DeparturesWidget().update(context, id)
        }

        suspend fun refreshAll(context: Context) = refresh(context, ids(context))

        /**
         * Favourites or the last search changed: "automatic" widgets can show something else now, and a chosen one
         * whose favourite's line filter changed needs new rows (its data no longer matches).
         */
        suspend fun refreshAutomatic(context: Context) = refresh(
            context,
            ids(context).filter {
                val p = getAppWidgetState(context, PreferencesGlanceStateDefinition, it)
                WidgetState.chosen(p) == null || WidgetState.data(p, WidgetState.resolve(context, p)) == null
            },
        )

        /**
         * Loads fresh data (once per distinct target) for these widgets. They show a spinner meanwhile; if nothing
         * can be loaded they keep their old rows and say the update failed.
         */
        suspend fun refresh(context: Context, ids: Collection<GlanceId>) = sharedRefresher(context).refresh(ids)

        private var sharedRefresher: WidgetRefresher<GlanceId>? = null

        /** One per process, so all refreshes (taps, worker, ticker) take turns. */
        @Synchronized
        private fun sharedRefresher(context: Context): WidgetRefresher<GlanceId> {
            sharedRefresher?.let { return it }
            val app = context.applicationContext
            return WidgetRefresher<GlanceId>(
                state = { getAppWidgetState(app, PreferencesGlanceStateDefinition, it) },
                resolve = { WidgetState.resolve(app, it) },
                load = { load(app, it) },
                edit = { id, block -> edit(app, id, block) },
                done = { WidgetTicker.schedule(app) },
                loadingShown = { WidgetTicker.schedule(app) },
            ).also { sharedRefresher = it }
        }

        /** Redraws every widget without loading (departed buses drop off); fetches more for those running low. */
        suspend fun redrawAll(context: Context) {
            val now = nowLocal()
            val low = mutableListOf<GlanceId>()
            val interactive = (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
            ids(context).forEach { id ->
                val p = getAppWidgetState(context, PreferencesGlanceStateDefinition, id)
                val target = WidgetState.resolve(context, p)
                val data = WidgetState.data(p, target)
                val needsLoad = needsLoad(data, target, WidgetState.loading(p), interactive, now)
                if (needsLoad) low += id
                // Loading is set before update() so provideGlance does not start a second refresh.
                edit(context, id) { if (needsLoad) WidgetState.setLoading(it) }
            }
            WidgetTicker.schedule(context) // also when loading: the spinners are taken away should the loads never end
            WidgetUpdateWorker.refreshNow(context, low)
        }

        /** Sets what one widget shows (null = automatic); the data is loaded in the background. */
        suspend fun configure(context: Context, id: GlanceId, target: WidgetTarget?) {
            edit(context, id) { p ->
                WidgetState.setTarget(p, target)
                WidgetState.setLoading(p)
            }
            WidgetTicker.schedule(context)
            WidgetUpdateWorker.refreshNow(context, listOf(id))
        }

        /** The stop a widget was set to, or null for "automatic". */
        suspend fun chosen(context: Context, id: GlanceId): WidgetTarget? =
            WidgetState.chosen(getAppWidgetState(context, PreferencesGlanceStateDefinition, id))

        /** Live data if reachable (with delays), otherwise the offline timetable; null if neither is available. */
        suspend fun load(context: Context, t: WidgetTarget): WidgetData? {
            val repo = (context.applicationContext as PostautoApp).repository
            repo.awaitReady()
            return try {
                withTimeout(WIDGET_LOAD_TIMEOUT_MS) {
                    if (t.toId == null) {
                        val b = repo.departures(t.fromId, null, limit = t.fetchLimit)
                        WidgetData(t.dataKey, departureRows(t, b.items), b.source, b.fetchedAt, b.delaysAt)
                    } else {
                        val b = repo.connections(t.fromId, t.toId, null)
                        val rows = b.items.mapNotNull { c ->
                            val dep = c.departure.planned ?: return@mapNotNull null
                            val ride = c.legs.firstOrNull { it.mode != Mode.WALK } ?: c.legs.first()
                            WidgetRow(
                                dep,
                                c.departure.estimated,
                                c.arrival.estimated ?: c.arrival.planned,
                                ride.line.orEmpty(),
                                ride.mode,
                                ride.direction,
                                c.cancelled,
                                c.transfers,
                                ride.tracked,
                            )
                        }
                        WidgetData(t.dataKey, rows, b.source, b.fetchedAt, b.delaysAt)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (e is kotlinx.coroutines.TimeoutCancellationException) null else throw e
            } catch (_: Exception) {
                null
            }
        }
    }
}

class RefreshWidgetAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        // Show the spinner at once; the load itself runs in WorkManager, which outlives this callback.
        DeparturesWidget.edit(context, glanceId, WidgetState::setLoading)
        WidgetTicker.schedule(context)
        WidgetUpdateWorker.refreshNow(context, listOf(glanceId))
    }
}

class DeparturesWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = DeparturesWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        WidgetUpdateWorker.schedule(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WidgetUpdateWorker.cancel(context)
        WidgetTicker.cancel(context)
    }
}

// ---------------------------------------------------------------- UI

private fun fixed(c: Color) = ColorProvider(day = c, night = c)

private val LATE = ColorProvider(day = Color(0xFFC62828), night = Color(0xFFFF9C8A))
private val ON_TIME = ColorProvider(day = Color(0xFF1B7F3B), night = Color(0xFF7EDC93))

/** Below this height the widget shows only the next bus, very large. */
private val COMPACT_HEIGHT = 110.dp

/** Height of the compact layout at scale 1 (title row, big time row, "then" line), in dp. */
private const val COMPACT_CONTENT_DP = 92f

/**
 * Text scale for a widget of this size: 1.0 from ~250 dp wide and ~140 dp tall, smaller (down to 0.75) for a narrow
 * or short widget so a row still fits. It never goes above 1.0: a bigger widget shows more rows, not bigger text
 * (user report 2026-12-05: a tall, full-width widget showed two rows at 1.6×, with the line chip squeezed to "…").
 * The compact layout is limited by its own content height instead; [compactContentDp] is that height at scale 1
 * *with* the phone's font size already applied, so this stays free of Android types.
 */
internal fun widgetTextScale(widthDp: Float, heightDp: Float, compact: Boolean, compactContentDp: Float): Float {
    val byWidth = widthDp / 250f
    val byHeight = if (compact) (heightDp - 12f) / compactContentDp else heightDp / 140f
    return minOf(byWidth, byHeight).coerceIn(0.75f, 1.0f)
}

/**
 * Text sizes for one widget size. Text stays at its base size (shrinking only on a small widget, see
 * [widgetTextScale]); a bigger widget shows more rows in a scrolling list instead.
 */
private class Sizes(size: DpSize, spToDp: (Float) -> Float) {
    val compact = size.height < COMPACT_HEIGHT

    val scale: Float = widgetTextScale(size.width.value, size.height.value, compact, COMPACT_CONTENT_DP * spToDp(10f) / 10f)

    private fun sp(base: Float) = (base * scale).sp

    val title = sp(if (compact) 14f else 18f)
    val subtitle = sp(14f)
    val time = sp(if (compact) 32f else 22f)
    val delay = sp(if (compact) 20f else 15f)
    val arrival = sp(if (compact) 22f else 18f)
    val chip = sp(if (compact) 17f else 14f)
    val text = sp(if (compact) 17f else 16f)
    val then = sp(15f)
    val footer = sp(12f)
    val message = sp(16f)
    val icon = (if (compact) 20f else 30f).times(scale).dp
}

/**
 * sp → dp with the phone's font size setting. Android 14+ scales large fonts non-linearly, so this asks the
 * system instead of multiplying by fontScale.
 */
private fun spToDp(context: Context): (Float) -> Float {
    val dm = context.resources.displayMetrics
    return { v -> android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, v, dm) / dm.density }
}

@Composable
private fun WidgetContent(
    target: WidgetTarget?,
    data: WidgetData?,
    loading: Boolean,
    failed: Boolean,
    now: LocalDateTime,
    texts: WidgetTexts,
) {
    val context = LocalContext.current
    val open = Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        target?.let {
            putExtra(MainActivity.EXTRA_FROM_ID, it.fromId)
            putExtra(MainActivity.EXTRA_FROM_NAME, it.fromName)
            putExtra(MainActivity.EXTRA_TO_ID, it.toId)
            putExtra(MainActivity.EXTRA_TO_NAME, it.toName)
        }
    }
    val colors = GlanceTheme.colors
    val size = LocalSize.current
    val z = Sizes(size, spToDp(context))
    Column(
        GlanceModifier
            .fillMaxSize()
            .background(colors.widgetBackground)
            .cornerRadius(20.dp)
            .padding(horizontal = 14.dp, vertical = if (z.compact) 6.dp else 10.dp)
            .clickable(actionStartActivity(open)),
    ) {
        if (target == null) {
            Text(texts.tapToSetup, style = TextStyle(color = colors.onSurface, fontSize = z.message))
            return@Column
        }
        Header(target, loading, z, texts)

        val rows = data?.upcoming(now).orEmpty()
        val live = data?.source == Source.LIVE
        if (rows.isEmpty()) {
            Spacer(GlanceModifier.height(if (z.compact) 2.dp else 6.dp))
            val message = when {
                data != null -> texts.noDepartures
                loading -> texts.loading
                else -> texts.noData
            }
            Text(message, maxLines = 2, style = TextStyle(color = colors.onSurfaceVariant, fontSize = z.message))
        } else if (z.compact) {
            RowLine(rows.first(), live, z)
            val later = rows.drop(1).take(if (size.width < 200.dp) 2 else 3)
            if (later.isNotEmpty() && size.height >= 80.dp) {
                Text(
                    texts.then(later.joinToString(" · ") { it.effective.hm() }),
                    maxLines = 1,
                    style = TextStyle(color = colors.onSurfaceVariant, fontSize = z.then),
                )
            }
        } else {
            Spacer(GlanceModifier.height(4.dp))
            // Every row, in a list that takes the space between header and footer: the launcher's reported height
            // is not reliable enough to count rows from (it said ~300 dp for a widget ~580 dp tall), and a list
            // shows as many as really fit and scrolls to the rest. List items do not inherit the Column's
            // clickable, so each row opens the app itself.
            LazyColumn(GlanceModifier.defaultWeight().fillMaxWidth()) {
                items(rows) { r ->
                    RowLine(r, live, z, GlanceModifier.clickable(actionStartActivity(open)))
                }
            }
        }

        if (!z.compact) {
            if (rows.isEmpty()) Spacer(GlanceModifier.defaultWeight())
            Footer(data, failed, now, z, texts)
        }
    }
}

@Composable
private fun Header(target: WidgetTarget, loading: Boolean, z: Sizes, texts: WidgetTexts) {
    val colors = GlanceTheme.colors
    Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(GlanceModifier.defaultWeight()) {
            val title = if (z.compact && target.toName != null) "${target.fromName} → ${target.toName}" else target.fromName
            Text(
                title,
                maxLines = 1,
                style = TextStyle(
                    color = if (z.compact) colors.onSurfaceVariant else colors.onSurface,
                    fontWeight = FontWeight.Bold,
                    fontSize = z.title,
                ),
            )
            if (!z.compact) {
                target.toName?.let {
                    Text("→ $it", maxLines = 1, style = TextStyle(color = colors.onSurfaceVariant, fontSize = z.subtitle))
                }
            }
        }
        if (loading) {
            Box(GlanceModifier.size(z.icon).padding(4.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(GlanceModifier.fillMaxSize(), color = colors.onSurfaceVariant)
            }
        } else {
            Image(
                provider = ImageProvider(R.drawable.ic_widget_refresh),
                contentDescription = texts.refresh,
                colorFilter = ColorFilter.tint(colors.onSurfaceVariant),
                modifier = GlanceModifier.size(z.icon).padding(2.dp).clickable(actionRunCallback<RefreshWidgetAction>()),
            )
        }
    }
}

@Composable
private fun Footer(data: WidgetData?, failed: Boolean, now: LocalDateTime, z: Sizes, texts: WidgetTexts) {
    val colors = GlanceTheme.colors
    val (text, color: GlanceColor) = when {
        data == null -> return
        failed -> texts.failed(data.fetchedAt.hm()) to LATE
        data.delaysAt != null && data.source == Source.OFFLINE && data.isStale(now) -> texts.stale(data.delaysAt.hm()) to colors.onSurfaceVariant
        data.delaysAt != null && data.source == Source.OFFLINE -> texts.offlineDelays(data.delaysAt.hm()) to colors.onSurfaceVariant
        data.source == Source.OFFLINE -> texts.offline + " · " + data.fetchedAt.hm() to colors.onSurfaceVariant
        data.isStale(now) -> texts.stale(data.fetchedAt.hm()) to colors.onSurfaceVariant
        else -> texts.live(data.fetchedAt.hm()) to ON_TIME
    }
    Text(text, maxLines = 1, style = TextStyle(color = color, fontSize = z.footer))
}

@Composable
private fun RowLine(r: WidgetRow, live: Boolean, z: Sizes, modifier: GlanceModifier = GlanceModifier) {
    val colors = GlanceTheme.colors
    val context = LocalContext.current
    val strike = if (r.cancelled) TextDecoration.LineThrough else null
    val showDelay = live || r.tracked
    val delay = r.delayMinutes?.takeIf { showDelay && it != 0L && !r.cancelled }
    Row(modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        // The time the bus actually leaves (rows are in that order); the delay next to it says why it moved.
        Text(
            (if (showDelay && !r.cancelled) r.effective else r.planned).hm(),
            style = TextStyle(
                color = if (r.cancelled || (delay ?: 0) > 0) LATE else colors.onSurface,
                fontWeight = FontWeight.Bold,
                fontSize = z.time,
                textDecoration = strike,
            ),
        )
        if (delay != null) {
            Text(
                if (delay > 0) " +$delay" else " $delay",
                style = TextStyle(color = if (delay > 0) LATE else ON_TIME, fontWeight = FontWeight.Bold, fontSize = z.delay),
            )
        }
        if (r.arrival != null) {
            Text(" → " + r.arrival.hm(), style = TextStyle(color = colors.onSurface, fontWeight = FontWeight.Medium, fontSize = z.arrival))
        }
        Spacer(GlanceModifier.width(8.dp))
        Box(
            GlanceModifier
                .background(fixed(lineColor(r.line, r.mode)))
                .cornerRadius(6.dp)
                .padding(horizontal = 6.dp, vertical = 1.dp),
        ) {
            // No maxLines: the chip keeps its full width and never ellipsizes to "…"; only the destination does.
            Text(r.line.ifBlank { "•" }, style = TextStyle(color = fixed(Color.White), fontWeight = FontWeight.Bold, fontSize = z.chip))
        }
        Spacer(GlanceModifier.width(8.dp))
        val text = if (r.transfers > 0) context.resources.getQuantityString(R.plurals.transfers, r.transfers, r.transfers) else r.text
        Text(
            text,
            maxLines = 1,
            style = TextStyle(color = colors.onSurface, fontSize = z.text, textDecoration = strike),
            modifier = GlanceModifier.defaultWeight(),
        )
    }
}
