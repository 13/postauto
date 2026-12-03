package app.postauto.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.lifecycle.lifecycleScope
import app.postauto.PostautoApp
import app.postauto.R
import app.postauto.core.Station
import app.postauto.ui.AppIcons
import app.postauto.ui.PostautoTheme
import app.postauto.ui.StationRow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Shown when a widget is placed (and on "reconfigure"): pick what it shows — a saved stop or route, or any stop. */
class WidgetConfigActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appWidgetId = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        // Backing out must not leave a half-configured widget.
        setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        val app = application as PostautoApp
        val prefs = app.prefs
        // Addresses and places have no departure board and no timetable fallback: not offered.
        val saved: List<WidgetTarget> = prefs.favorites.value.filter { it.fitsWidget }.map(WidgetTarget::of).distinctBy { it.key }
        val recents = (listOfNotNull(prefs.lastSearch?.takeIf { it.fitsWidget }?.let(WidgetTarget::of)) +
            prefs.recents.value.filterNot { it.isPlace }.map { WidgetTarget(it.id, it.name, null, null) })
            .distinctBy { it.key }
            .filter { r -> saved.none { it.key == r.key } }
        // An id that is not one of our widgets (foreign or removed) has no GlanceId.
        val glanceId = runCatching { GlanceAppWidgetManager(this).getGlanceIdBy(appWidgetId) }.getOrElse {
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        fun choose(t: WidgetTarget?) = lifecycleScope.launch {
            DeparturesWidget.configure(this@WidgetConfigActivity, glanceId, t)
            WidgetUpdateWorker.schedule(this@WidgetConfigActivity)
            setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
            finish()
        }

        enableEdgeToEdge()
        setContent {
            val prefs = (application as app.postauto.PostautoApp).prefs
            val theme by prefs.theme.collectAsStateWithLifecycle()
            val dynamicColor by prefs.dynamicColor.collectAsStateWithLifecycle()
            PostautoTheme(theme, dynamicColor) {
                var q by rememberSaveable { mutableStateOf("") }
                var results by remember { mutableStateOf(emptyList<Station>()) }
                // Reconfiguring: mark what the widget shows now ("" = automatic).
                var current by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(Unit) { current = DeparturesWidget.chosen(this@WidgetConfigActivity, glanceId)?.key ?: "" }
                LaunchedEffect(q) {
                    if (q.isBlank()) {
                        results = emptyList()
                    } else {
                        delay(100)
                        app.repository.awaitReady()
                        results = app.repository.search(q)
                    }
                }
                val check = "✓"

                Scaffold(topBar = { TopAppBar(title = { Text(stringResource(R.string.widget_config_title)) }) }) { padding ->
                    LazyColumn(Modifier.padding(padding).fillMaxSize().imePadding()) {
                        item {
                            OutlinedTextField(
                                value = q,
                                onValueChange = { q = it },
                                placeholder = { Text(stringResource(R.string.widget_config_search)) },
                                leadingIcon = { Icon(Icons.Default.Search, null) },
                                trailingIcon = {
                                    if (q.isNotEmpty()) IconButton(onClick = { q = "" }) { Icon(Icons.Default.Clear, stringResource(R.string.clear)) }
                                },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                        if (q.isNotBlank()) {
                            items(results, key = { "s" + it.id }) { s ->
                                StationRow(s, Icons.Default.Place) { choose(WidgetTarget(s.id, s.name, null, null)) }
                            }
                            if (results.isEmpty()) {
                                item {
                                    Text(
                                        stringResource(R.string.no_stop_found),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(24.dp),
                                    )
                                }
                            }
                        } else {
                            item {
                                StationRow(
                                    Station("", stringResource(R.string.widget_auto), stringResource(R.string.widget_auto_hint)),
                                    AppIcons.History,
                                    trailing = check.takeIf { current == "" },
                                ) { choose(null) }
                            }
                            if (saved.isNotEmpty()) {
                                item { SectionTitle(stringResource(R.string.favorites)) }
                                items(saved, key = { "f" + it.key }) { t ->
                                    val name = if (t.toName != null) "${t.fromName} → ${t.toName}" else t.fromName
                                    StationRow(Station(t.fromId, name), Icons.Default.Star, trailing = check.takeIf { current == t.key }) { choose(t) }
                                }
                            }
                            if (recents.isNotEmpty()) {
                                item { SectionTitle(stringResource(R.string.recent)) }
                                items(recents, key = { "r" + it.key }) { t ->
                                    val name = if (t.toName != null) "${t.fromName} → ${t.toName}" else t.fromName
                                    StationRow(Station(t.fromId, name), AppIcons.Bus, trailing = check.takeIf { current == t.key }) { choose(t) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}
