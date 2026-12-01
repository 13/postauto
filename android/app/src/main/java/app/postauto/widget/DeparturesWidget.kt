package app.postauto.widget

import app.postauto.core.*
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import app.postauto.resources.Res
import app.postauto.resources.live_updated
import app.postauto.resources.no_departures
import app.postauto.resources.offline_timetable
import app.postauto.resources.widget_no_data
import app.postauto.resources.widget_refresh
import app.postauto.resources.widget_tap_to_setup
import org.jetbrains.compose.resources.getString
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.currentState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.background
import androidx.glance.color.ColorProvider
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
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextDecoration
import androidx.glance.text.TextStyle
import app.postauto.MainActivity
import app.postauto.PostautoApp
import app.postauto.R
import app.postauto.core.Mode
import app.postauto.core.Source
import app.postauto.core.nowLocal
import app.postauto.data.Favorite
import app.postauto.ui.lineColor
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDateTime

/** What the widget shows: departures from a stop, or connections from → to. */
data class WidgetTarget(val fromId: String, val fromName: String, val toId: String?, val toName: String?) {
    fun write(p: MutablePreferences) {
        p[FROM_ID] = fromId
        p[FROM_NAME] = fromName
        if (toId != null) p[TO_ID] = toId else p.remove(TO_ID)
        if (toName != null) p[TO_NAME] = toName else p.remove(TO_NAME)
    }

    companion object {
        private val FROM_ID = stringPreferencesKey("from_id")
        private val FROM_NAME = stringPreferencesKey("from_name")
        private val TO_ID = stringPreferencesKey("to_id")
        private val TO_NAME = stringPreferencesKey("to_name")

        fun of(f: Favorite) = WidgetTarget(f.from.id, f.from.name, f.to?.id, f.to?.name)

        /** The stop chosen for this widget, or null for "automatic". */
        fun chosen(p: Preferences): WidgetTarget? =
            p[FROM_ID]?.let { WidgetTarget(it, p[FROM_NAME].orEmpty(), p[TO_ID], p[TO_NAME]) }

        fun clear(p: MutablePreferences) {
            p.remove(FROM_ID); p.remove(FROM_NAME); p.remove(TO_ID); p.remove(TO_NAME)
        }

        /** Automatic: the first favourite, or else the last search. */
        fun automatic(context: Context): WidgetTarget? {
            val prefs = (context.applicationContext as PostautoApp).prefs
            return (prefs.favorites.value.firstOrNull() ?: prefs.lastSearch)?.let(::of)
        }

        fun resolve(context: Context, p: Preferences): WidgetTarget? = chosen(p) ?: automatic(context)
    }
}

/** One line in the widget: a departure, or a connection with its arrival time. */
data class WidgetRow(
    val planned: LocalDateTime,
    val estimated: LocalDateTime?,
    val arrival: LocalDateTime?,
    val line: String,
    val mode: Mode,
    val text: String,
    val cancelled: Boolean,
) {
    val effective: LocalDateTime get() = estimated ?: planned
}

data class WidgetData(val rows: List<WidgetRow>, val source: Source?, val fetchedAt: LocalDateTime?)

/**
 * Last loaded data per target. A running Glance session does not re-run [DeparturesWidget.provideGlance] on
 * update(), so refreshes put new data here and bump [STAMP] in the widget state, which recomposes the session.
 */
private object WidgetCache {
    val data = java.util.concurrent.ConcurrentHashMap<WidgetTarget, WidgetData>()
}

private val STAMP = longPreferencesKey("stamp")

/** The widget's texts, from the shared Compose resources (loaded before Glance composes; it cannot suspend there). */
private class WidgetTexts(
    val tapToSetup: String,
    val refresh: String,
    val noData: String,
    val noDepartures: String,
    private val livePattern: String,
    val offline: String,
) {
    fun live(time: String) = livePattern.replace(TIME, time)

    companion object {
        private const val TIME = "\u0000"

        suspend fun load() = WidgetTexts(
            getString(Res.string.widget_tap_to_setup),
            getString(Res.string.widget_refresh),
            getString(Res.string.widget_no_data),
            getString(Res.string.no_departures),
            getString(Res.string.live_updated, TIME),
            getString(Res.string.offline_timetable),
        )
    }
}

class DeparturesWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact
    override val stateDefinition = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val first = WidgetTarget.resolve(context, getAppWidgetState(context, PreferencesGlanceStateDefinition, id))
        if (first != null && !WidgetCache.data.containsKey(first)) WidgetCache.data[first] = load(context, first)
        val texts = WidgetTexts.load()
        provideContent {
            val state = currentState<Preferences>() // a new stamp or target recomposes
            val target = WidgetTarget.resolve(context, state)
            GlanceTheme { WidgetContent(target, target?.let { WidgetCache.data[it] }, texts) }
        }
    }

    companion object {
        /** Loads fresh data (once per distinct target) and pushes it to every placed widget. */
        suspend fun refreshAll(context: Context) {
            val ids = GlanceAppWidgetManager(context).getGlanceIds(DeparturesWidget::class.java)
            if (ids.isEmpty()) return
            val targets = ids.associateWith { WidgetTarget.resolve(context, getAppWidgetState(context, PreferencesGlanceStateDefinition, it)) }
            targets.values.filterNotNull().distinct().forEach { WidgetCache.data[it] = load(context, it) }
            val stamp = System.nanoTime()
            val widget = DeparturesWidget()
            ids.forEach { id ->
                updateAppWidgetState(context, id) { it[STAMP] = stamp }
                widget.update(context, id)
            }
        }

        /** Sets what one widget shows (null = automatic) and redraws it. */
        suspend fun configure(context: Context, id: GlanceId, target: WidgetTarget?) {
            updateAppWidgetState(context, id) { p ->
                if (target != null) target.write(p) else WidgetTarget.clear(p)
                p[STAMP] = System.nanoTime()
            }
            val shown = target ?: WidgetTarget.automatic(context)
            if (shown != null) WidgetCache.data[shown] = load(context, shown)
            DeparturesWidget().update(context, id)
        }

        /** Live data if reachable (with delays), otherwise the offline timetable. Never throws. */
        suspend fun load(context: Context, t: WidgetTarget): WidgetData {
            val repo = (context.applicationContext as PostautoApp).repository
            repo.awaitReady()
            return try {
                withTimeout(20_000) {
                    val cutoff = nowLocal().minusMinutes(1)
                    if (t.toId == null) {
                        val b = repo.departures(t.fromId, null, limit = 12)
                        WidgetData(
                            b.items.filter { it.effective >= cutoff }.map {
                                WidgetRow(it.planned, it.estimated, null, it.line, it.mode, it.destination, it.cancelled)
                            },
                            b.source,
                            b.fetchedAt,
                        )
                    } else {
                        val b = repo.connections(t.fromId, t.toId, null)
                        WidgetData(
                            b.items.mapNotNull { c ->
                                val dep = c.departure.planned ?: return@mapNotNull null
                                if ((c.departure.estimated ?: dep) < cutoff) return@mapNotNull null
                                val ride = c.legs.firstOrNull { it.mode != Mode.WALK } ?: c.legs.first()
                                val more = c.legs.count { it.mode != Mode.WALK } - 1
                                WidgetRow(
                                    dep,
                                    c.departure.estimated,
                                    c.arrival.estimated ?: c.arrival.planned,
                                    ride.line.orEmpty(),
                                    ride.mode,
                                    if (more > 0) "+$more" else "",
                                    c.cancelled,
                                )
                            },
                            b.source,
                            b.fetchedAt,
                        )
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                WidgetData(emptyList(), null, null)
            }
        }
    }
}

class RefreshWidgetAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        DeparturesWidget.refreshAll(context)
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
    }
}

suspend fun updateAllWidgets(context: Context) = DeparturesWidget.refreshAll(context)

// ---------------------------------------------------------------- UI

private fun fixed(c: Color) = ColorProvider(day = c, night = c)

@Composable
private fun WidgetContent(target: WidgetTarget?, data: WidgetData?, texts: WidgetTexts) {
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
    Column(
        GlanceModifier
            .fillMaxSize()
            .background(colors.widgetBackground)
            .cornerRadius(20.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .clickable(actionStartActivity(open)),
    ) {
        if (target == null) {
            Text(texts.tapToSetup, style = TextStyle(color = colors.onSurface, fontSize = 14.sp))
            return@Column
        }
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(GlanceModifier.defaultWeight()) {
                Text(
                    target.fromName,
                    maxLines = 1,
                    style = TextStyle(color = colors.onSurface, fontWeight = FontWeight.Bold, fontSize = 15.sp),
                )
                target.toName?.let {
                    Text("→ $it", maxLines = 1, style = TextStyle(color = colors.onSurfaceVariant, fontSize = 12.sp))
                }
            }
            Image(
                provider = ImageProvider(R.drawable.ic_widget_refresh),
                contentDescription = texts.refresh,
                colorFilter = ColorFilter.tint(colors.onSurfaceVariant),
                modifier = GlanceModifier.size(28.dp).padding(2.dp).clickable(actionRunCallback<RefreshWidgetAction>()),
            )
        }
        Spacer(GlanceModifier.height(6.dp))

        val rows = data?.rows.orEmpty()
        val heightDp = LocalSize.current.height.value
        val reserved = if (target.toName != null) 78f else 64f
        val maxRows = ((heightDp - reserved) / 24f).toInt().coerceIn(1, 6)
        if (rows.isEmpty()) {
            Text(
                if (data?.source == null) texts.noData else texts.noDepartures,
                style = TextStyle(color = colors.onSurfaceVariant, fontSize = 13.sp),
            )
        }
        rows.take(maxRows).forEach { r -> RowLine(r, data?.source == Source.LIVE) }

        Spacer(GlanceModifier.defaultWeight())
        val footer = when (data?.source) {
            Source.LIVE -> texts.live(data.fetchedAt?.hm().orEmpty())
            Source.OFFLINE -> texts.offline + " · " + data.fetchedAt?.hm().orEmpty()
            null -> ""
        }
        if (footer.isNotEmpty()) {
            Text(
                footer,
                style = TextStyle(
                    color = if (data?.source == Source.LIVE) fixed(Color(0xFF2E9E57)) else colors.onSurfaceVariant,
                    fontSize = 11.sp,
                ),
            )
        }
    }
}

@Composable
private fun RowLine(r: WidgetRow, live: Boolean) {
    val colors = GlanceTheme.colors
    val late = r.estimated != null && r.estimated != r.planned && live
    Row(GlanceModifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            r.effective.hm(),
            style = TextStyle(
                color = if (late) fixed(Color(0xFFD93025)) else colors.onSurface,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                textDecoration = if (r.cancelled) TextDecoration.LineThrough else null,
            ),
        )
        if (r.arrival != null) {
            Text(" → " + r.arrival.hm(), style = TextStyle(color = colors.onSurface, fontSize = 14.sp))
        }
        Spacer(GlanceModifier.width(8.dp))
        Box(
            GlanceModifier
                .background(fixed(lineColor(r.line, r.mode)))
                .cornerRadius(6.dp)
                .padding(horizontal = 6.dp, vertical = 1.dp),
        ) {
            Text(r.line.ifBlank { "•" }, maxLines = 1, style = TextStyle(color = fixed(Color.White), fontWeight = FontWeight.Bold, fontSize = 12.sp))
        }
        Spacer(GlanceModifier.width(8.dp))
        Text(
            r.text,
            maxLines = 1,
            style = TextStyle(
                color = colors.onSurfaceVariant,
                fontSize = 13.sp,
                textDecoration = if (r.cancelled) TextDecoration.LineThrough else null,
            ),
            modifier = GlanceModifier.defaultWeight(),
        )
    }
}
