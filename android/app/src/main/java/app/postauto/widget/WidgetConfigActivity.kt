package app.postauto.widget

import app.postauto.core.*
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.postauto.resources.Res
import app.postauto.resources.widget_auto
import app.postauto.resources.widget_auto_hint
import app.postauto.resources.widget_config_empty
import app.postauto.resources.widget_config_title
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.lifecycle.lifecycleScope
import app.postauto.PostautoApp
import app.postauto.core.Station
import app.postauto.ui.AppIcons
import app.postauto.ui.PostautoTheme
import app.postauto.ui.StationRow
import kotlinx.coroutines.launch

/** Shown when a widget is placed (and on "reconfigure"): pick what it shows. */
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
        val prefs = (application as PostautoApp).prefs
        val choices: List<WidgetTarget> = (
            prefs.favorites.value.map(WidgetTarget::of) +
                listOfNotNull(prefs.lastSearch?.let(WidgetTarget::of)) +
                prefs.recents.value.map { WidgetTarget(it.id, it.name, null, null) }
            ).distinct()

        fun choose(t: WidgetTarget?) = lifecycleScope.launch {
            val glanceId = GlanceAppWidgetManager(this@WidgetConfigActivity).getGlanceIdBy(appWidgetId)
            DeparturesWidget.configure(this@WidgetConfigActivity, glanceId, t)
            WidgetUpdateWorker.schedule(this@WidgetConfigActivity)
            setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
            finish()
        }

        enableEdgeToEdge()
        setContent {
            PostautoTheme {
                Scaffold(topBar = { TopAppBar(title = { Text(stringResource(Res.string.widget_config_title)) }) }) { padding ->
                    LazyColumn(Modifier.padding(padding).fillMaxSize()) {
                        item {
                            StationRow(Station("", stringResource(Res.string.widget_auto), stringResource(Res.string.widget_auto_hint)), AppIcons.History) {
                                choose(null)
                            }
                        }
                        items(choices) { t ->
                            val name = if (t.toName != null) "${t.fromName} → ${t.toName}" else t.fromName
                            StationRow(Station(t.fromId, name), if (t.toName != null) Icons.Default.Star else AppIcons.Bus) { choose(t) }
                        }
                        if (choices.isEmpty()) {
                            item {
                                Text(
                                    stringResource(Res.string.widget_config_empty),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(24.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
