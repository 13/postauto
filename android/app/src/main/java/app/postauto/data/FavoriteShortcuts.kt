package app.postauto.data

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.postauto.MainActivity
import app.postauto.R
import app.postauto.core.Log
import app.postauto.presentation.favoriteShortcuts

/**
 * Launcher shortcuts (long-press the app icon) for the first favourites, in their order. Each opens the favourite
 * through [MainActivity]'s from/to extras, like a disruption notification. Called at app start and whenever the
 * favourites change.
 */
object FavoriteShortcuts {
    fun update(context: Context, favorites: List<Favorite>) {
        try {
            val max = ShortcutManagerCompat.getMaxShortcutCountPerActivity(context).coerceAtLeast(1)
            val icon = IconCompat.createWithResource(context, R.mipmap.ic_shortcut_favorite)
            val shortcuts = favoriteShortcuts(favorites, minOf(max, app.postauto.presentation.MAX_SHORTCUTS)).mapIndexed { rank, s ->
                ShortcutInfoCompat.Builder(context, s.id)
                    .setShortLabel(s.shortLabel)
                    .setLongLabel(s.longLabel)
                    .setIcon(icon)
                    .setRank(rank)
                    .setIntent(
                        Intent(Intent.ACTION_VIEW, null, context, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            .putExtra(MainActivity.EXTRA_SHORTCUT, true)
                            .putExtra(MainActivity.EXTRA_FROM_ID, s.fromId)
                            .apply { s.toId?.let { putExtra(MainActivity.EXTRA_TO_ID, it) } },
                    )
                    .build()
            }
            ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
        } catch (e: Exception) {
            // Rate limiting or a launcher refusing them: shortcuts are an extra.
            Log.w("shortcuts", "update failed: ${e::class.simpleName}: ${e.message}")
        }
    }
}
