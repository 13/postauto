package app.postauto.presentation

import app.postauto.data.Favorite

/**
 * A home-screen shortcut (Android launcher shortcut, iOS quick action) that opens a favourite. [id] is the favourite's
 * key; [fromId]/[toId] go into the shortcut and come back to [MainViewModel.openFavoriteByIds].
 */
data class FavoriteShortcut(val id: String, val fromId: String, val toId: String?, val longLabel: String, val shortLabel: String)

/** At most this many: Android shows four shortcuts in the launcher menu, iOS four quick actions. */
const val MAX_SHORTCUTS = 4

/** Shortcuts for the first [max] favourites, in their order. Labels: "From → To" (or the stop) and a ~10-char one. */
fun favoriteShortcuts(favorites: List<Favorite>, max: Int = MAX_SHORTCUTS): List<FavoriteShortcut> =
    favorites.take(max).map { f ->
        FavoriteShortcut(
            id = f.key,
            fromId = f.from.id,
            toId = f.to?.id,
            longLabel = f.from.name + (f.to?.let { " → " + it.name } ?: ""),
            // A route is told apart by where it goes.
            shortLabel = ellipsize((f.to ?: f.from).name, SHORT_LABEL_MAX),
        )
    }

internal const val SHORT_LABEL_MAX = 10

internal fun ellipsize(s: String, max: Int): String = if (s.length <= max) s else s.take(max - 1).trimEnd(' ', ',', '-') + "…"
