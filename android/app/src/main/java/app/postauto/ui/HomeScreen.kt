package app.postauto.ui

import app.postauto.presentation.*
import app.postauto.R
import app.postauto.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.material.icons.filled.Place
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.postauto.core.Source
import app.postauto.core.Station
import app.postauto.data.Favorite
import app.postauto.data.TimetableStore
import app.postauto.data.Updater
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import app.postauto.core.Notice
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(vm: MainViewModel, updater: Updater?) {
    val s by vm.state.collectAsStateWithLifecycle()
    val now by vm.now.collectAsStateWithLifecycle()
    val favorites by vm.favorites.collectAsStateWithLifecycle()
    val recents by vm.recents.collectAsStateWithLifecycle()
    val dataStatus by vm.dataStatus.collectAsStateWithLifecycle()
    val progress by vm.dataProgress.collectAsStateWithLifecycle()
    val details by vm.details.collectAsStateWithLifecycle()
    val walkToFrom by vm.walkToFrom.collectAsStateWithLifecycle()
    val dismissedNotices by vm.dismissedNotices.collectAsStateWithLifecycle()
    // The notices of a tapped ⚠ or strike chip, shown in a dialog.
    var openNotices by remember { mutableStateOf<List<Notice>?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val hiddenText = stringResource(R.string.notices_hidden)
    val undoText = stringResource(R.string.undo)
    val update = updater?.banner?.collectAsStateWithLifecycle()?.value
    var showTime by remember { mutableStateOf(false) }
    var editFavorites by rememberSaveable { mutableStateOf(false) }

    // Live refresh every 30 s while the app is visible; bus positions are only polled then, too.
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            vm.setVisible(true)
            try {
                while (true) {
                    delay(30_000)
                    vm.autoRefresh()
                }
            } finally {
                vm.setVisible(false)
            }
        }
    }

    val scroll = TopAppBarDefaults.enterAlwaysScrollBehavior()
    val live = s.source == Source.LIVE
    val validTo = (dataStatus as? TimetableStore.Status.Ready)?.validTo?.shortDate()
    val share = rememberImageSharer()
    val shareWords = shareWords()
    val source = s.source?.let { sourceText(it, s.fetchedAt, validTo, s.liveLoading, s.stale, s.delaysAt) }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                // No title: the launcher already says which app this is; the bar only holds the settings button.
                title = {},
                // Only the button: a lower bar than a titled one, so the search card is not pushed down by empty space.
                expandedHeight = 48.dp,
                actions = {
                    IconButton(onClick = { vm.open(Screen.Settings) }) {
                        Icon(Icons.Default.Settings, stringResource(R.string.settings))
                    }
                },
                scrollBehavior = scroll,
            )
        },
    ) { padding ->
        PullToRefreshBox(
            // Not while live data follows the timetable board on screen: the source badge says "loading live data",
            // and a second spinner made opening the app look like it loaded twice.
            isRefreshing = s.loading && (s.departures.isNotEmpty() || s.connections.isNotEmpty()) &&
                !(s.liveLoading && s.source == Source.OFFLINE),
            onRefresh = vm::refresh,
            modifier = Modifier.padding(padding).fillMaxSize(),
        ) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
                item {
                    SearchCard(
                        from = s.from,
                        to = s.to,
                        walkToFrom = walkToFrom,
                        timeLabel = s.time?.let { dayLabel(it.toLocalDate(), now.toLocalDate()) + ", " + it.hm() }
                            ?.let { if (s.arriveBy) stringResource(R.string.arrive_by_time, it) else it }
                            ?: stringResource(R.string.now),
                        isFavorite = s.from != null && favorites.any { it.from.id == s.from?.id && it.to?.id == s.to?.id },
                        canFavorite = s.canFavorite,
                        onFrom = { vm.open(Screen.Picker(PickTarget.FROM)) },
                        onTo = { vm.open(Screen.Picker(PickTarget.TO)) },
                        onSwap = vm::swap,
                        onClearTo = vm::clearTo,
                        onTime = { showTime = true },
                        onFavorite = vm::toggleFavorite,
                        // What is on screen as an image, with the same rows as text.
                        onShare = if (s.canShareBoard) {
                            { val t = nowLocal(); share(boardCard(s, t, source, shareWords), boardShareText(s, t, shareWords)) }
                        } else {
                            null
                        },
                    )
                }
                if (favorites.isNotEmpty()) {
                    item { FavoritesRow(favorites, s.from, s.to, vm::openFavorite, onEdit = { editFavorites = true }) }
                }
                if (update != null) {
                    item {
                        UpdateBanner(
                            update,
                            onOpen = { vm.open(Screen.About) },
                            onDismiss = { updater.dismiss(update) },
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
                if (dataStatus is TimetableStore.Status.Missing) {
                    item { OfflineDataBanner(progress, vm::downloadTimetable) }
                }
                timetableEnd(dataStatus, now.date)?.let { end -> item(key = "timetable-end") { TimetableEndNote(end) } }
                if (s.from == null) {
                    item {
                        val nearby by vm.nearby.collectAsStateWithLifecycle()
                        val locate = rememberLocationAction(vm, PickTarget.FROM)
                        EmptyState(recents, nearby, locate) { vm.pick(PickTarget.FROM, it) }
                    }
                    return@LazyColumn
                }
                if (s.needsDestination) {
                    // A place has no departure board: say what is missing instead of an empty list.
                    item {
                        InfoCard(Icons.Default.LocationOn, stringResource(R.string.choose_destination_hint), null, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                    }
                    return@LazyColumn
                }
                item {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(if (s.to == null) R.string.departures else R.string.connections),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f),
                        )
                        SourceBadge(s.source, s.fetchedAt, validTo, liveLoading = s.liveLoading, stale = s.stale, delaysAt = s.delaysAt)
                    }
                }
                s.problem?.let { p ->
                    item { ProblemCard(p, vm::refresh) }
                }
                // Swiped-away notices stay hidden (until they change or expire); the rows keep their ⚠ and chips.
                val notices = undismissed(s.shownNotices, dismissedNotices)
                if (notices.isNotEmpty()) {
                    item(key = "notices") {
                        DismissibleNotices(notices, Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                            vm.dismissNotices(notices)
                            scope.launch {
                                snackbar.currentSnackbarData?.dismiss()
                                val r = snackbar.showSnackbar(hiddenText, actionLabel = undoText, withDismissAction = true, duration = SnackbarDuration.Long)
                                if (r == SnackbarResult.ActionPerformed) vm.undismissNotices(notices)
                            }
                        }
                    }
                }
                if (s.loading && s.departures.isEmpty() && s.connections.isEmpty()) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { DelayedProgress() }
                    }
                }
                val empty = s.departures.isEmpty() && s.connections.isEmpty()
                val chips = s.lineChips
                if (chips.size > 1 || s.lines.isNotEmpty()) {
                    item(key = "lines") { LineChipsRow(chips, allSelected = s.lines.isEmpty(), onAll = vm::clearLines, onToggle = vm::toggleLine) }
                }
                // Walking From → To when it is short: always the first row, above "Earlier" (it is not a timed row).
                if (s.to != null) s.walk?.let { w ->
                    item(key = "walk") {
                        WalkRow(w, arriveBy = s.arriveBy && s.time != null, onClick = vm::showWalk)
                        HorizontalDivider(Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    }
                }
                if (!empty && s.canLoadEarlier) {
                    // Earlier rows are inserted below this item: the list stays where it is, they appear under the button.
                    item(key = "earlier") {
                        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
                            if (s.loadingEarlier) {
                                CircularProgressIndicator(Modifier.size(28.dp))
                            } else {
                                TextButton(onClick = vm::loadEarlier) { Text(stringResource(R.string.earlier)) }
                            }
                        }
                    }
                }
                if (s.to == null) {
                    val shown = s.shownDepartures
                    val headers = s.departureDayHeaders
                    shown.forEachIndexed { i, d ->
                        headers[i]?.let { day -> stickyHeader(contentType = "day") { DayHeader(dayHeaderLabel(day, now.date)) } }
                        item(contentType = "row") {
                            DepartureRow(
                                d, now, live, s.time != null, notice = s.departureNotice(d),
                                onNotices = { openNotices = s.departureNotices(d).ifEmpty { null } },
                            ) { vm.showDetails(d) }
                            HorizontalDivider(Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        }
                    }
                    if (!empty && shown.isEmpty()) {
                        // Rows are loaded, just none of the chosen lines: "Later" below fetches more.
                        item {
                            Text(
                                stringResource(R.string.filter_no_match),
                                textAlign = TextAlign.Center,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 16.dp),
                            )
                        }
                    }
                } else {
                    val headers = s.connectionDayHeaders
                    s.shownConnections.forEachIndexed { i, c ->
                        headers[i]?.let { day -> stickyHeader(contentType = "day") { DayHeader(dayHeaderLabel(day, now.date)) } }
                        item(contentType = "row") {
                            ConnectionRow(
                                c, now, live, s.time != null, notice = s.connectionNotice(c),
                                onNotices = { openNotices = s.connectionNotices(c).ifEmpty { null } },
                            ) { vm.showDetails(c) }
                            HorizontalDivider(Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        }
                    }
                }
                if (!s.loading && empty && s.problem == null && s.source != null) {
                    item {
                        Text(
                            stringResource(
                                when {
                                    s.to == null -> R.string.no_departures
                                    s.walkOnly -> R.string.walk_quicker
                                    else -> R.string.no_connections
                                },
                            ),
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth().padding(32.dp),
                        )
                    }
                }
                if (!empty && s.canLoadLater) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                            if (s.loadingMore) {
                                CircularProgressIndicator(Modifier.size(28.dp))
                            } else {
                                OutlinedButton(onClick = vm::loadMore) { Text(stringResource(R.string.later)) }
                            }
                        }
                    }
                }
            }
        }
    }

    openNotices?.let { NoticesDialog(it) { openNotices = null } }

    if (editFavorites && favorites.isNotEmpty()) {
        EditFavoritesDialog(
            favorites,
            onMove = vm::moveFavorite,
            onRemove = { f ->
                vm.removeFavorite(f)
                if (favorites.size <= 1) editFavorites = false // the last one: nothing left to edit
            },
            onDone = { editFavorites = false },
        )
    }

    if (showTime) {
        TimeSheet(
            current = s.time ?: now,
            arriveBy = s.arriveBy,
            canArriveBy = s.to != null,
            onNow = {
                vm.setTime(null)
                showTime = false
            },
            onPick = { t, arriveBy ->
                vm.setTime(t, arriveBy)
                showTime = false
            },
            onDismiss = { showTime = false },
        )
    }
    val reminders by vm.reminders.collectAsStateWithLifecycle()
    details?.let { d ->
        val reminder = remember(d) { if (vm.remindersAvailable) vm.reminderFor(d) else null }
        val destination = remember(d) { if (vm.remindersAvailable) vm.destinationReminderFor(d) else null }
        DetailsSheet(
            d, now, live, vm::hideDetails,
            reminder = reminder,
            activeReminders = reminders,
            onToggleReminder = vm::toggleReminder,
            destinationReminder = destination,
            arrivalReminderFor = if (vm.remindersAvailable) { leg, stop -> vm.arrivalReminderFor(d, leg, stop) } else null,
            onMapOpened = vm::mapOpened,
            onMapClosed = vm::mapClosed,
            notices = s.notices,
            onDeparturesFrom = vm::departuresFrom,
        )
    }
}

/** The notices card, swiped away either way to hide it ([onDismiss]). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DismissibleNotices(notices: List<Notice>, modifier: Modifier = Modifier, onDismiss: () -> Unit) {
    val state = rememberSwipeToDismissBoxState()
    val scope = rememberCoroutineScope()
    val hide = stringResource(R.string.hide_notices)
    SwipeToDismissBox(
        state = state,
        modifier = modifier.semantics {
            // Swiping is not available to everyone: the same as an action.
            customActions = listOf(CustomAccessibilityAction(hide) { onDismiss(); true })
        },
        backgroundContent = {},
        onDismiss = {
            onDismiss()
            // Back to rest: should the card come back (undo), it is not still swiped off.
            scope.launch { state.snapTo(SwipeToDismissBoxValue.Settled) }
        },
    ) {
        NoticesCard(notices)
    }
}

@Composable
private fun SearchCard(
    from: Station?,
    to: Station?,
    /** Estimated minutes on foot to the From stop; null: unknown (nothing shown). */
    walkToFrom: Int?,
    timeLabel: String,
    isFavorite: Boolean,
    canFavorite: Boolean,
    onFrom: () -> Unit,
    onTo: () -> Unit,
    onSwap: () -> Unit,
    onClearTo: () -> Unit,
    onTime: () -> Unit,
    onFavorite: () -> Unit,
    /** Shares the board or connections on screen; null: nothing to share (no button). */
    onShare: (() -> Unit)?,
) {
    ElevatedCard(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(24.dp),
    ) {
        Row(Modifier.padding(start = 8.dp, top = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                StationField(
                    label = stringResource(R.string.from),
                    note = walkToFrom?.let { stringResource(R.string.walk_approx, it) },
                    noteDescription = walkToFrom?.let { stringResource(R.string.walk_approx_desc, it) },
                    value = from?.name,
                    placeholder = stringResource(R.string.from_placeholder),
                    leading = {
                        Box(Modifier.size(12.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
                    },
                    onClick = onFrom,
                )
                HorizontalDivider(Modifier.padding(start = 44.dp, end = 8.dp))
                StationField(
                    label = stringResource(R.string.to),
                    value = to?.name,
                    placeholder = stringResource(R.string.to_placeholder),
                    leading = { Icon(Icons.Default.LocationOn, null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(20.dp)) },
                    onClick = onTo,
                    trailing = if (to != null) {
                        { IconButton(onClick = onClearTo) { Icon(Icons.Default.Clear, stringResource(R.string.clear_destination)) } }
                    } else {
                        null
                    },
                )
            }
            IconButton(onClick = onSwap, enabled = from != null && to != null) {
                Icon(AppIcons.SwapVert, stringResource(R.string.swap))
            }
        }
        Row(Modifier.padding(start = 16.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            AssistChip(
                onClick = onTime,
                label = { Text(timeLabel) },
                leadingIcon = { Icon(AppIcons.Schedule, null, Modifier.size(AssistChipDefaults.IconSize)) },
            )
            Spacer(Modifier.weight(1f))
            if (onShare != null) {
                IconButton(onClick = onShare) {
                    Icon(Icons.Default.Share, stringResource(R.string.share), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            IconButton(onClick = onFavorite, enabled = canFavorite) {
                Icon(
                    if (isFavorite) Icons.Default.Star else AppIcons.StarBorder,
                    stringResource(if (isFavorite) R.string.unsave else R.string.save),
                    tint = if (isFavorite) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun StationField(
    label: String,
    value: String?,
    placeholder: String,
    leading: @Composable () -> Unit,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
    /** After the label: the estimated walk to the stop ("From · 🚶 ~6 min walk"). */
    note: String? = null,
    noteDescription: String? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .height(48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) { leading() }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (note != null) {
                    Text(" · ", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Icon(AppIcons.Walk, null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(
                        note,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        modifier = Modifier.semantics { contentDescription = noteDescription ?: note },
                    )
                }
            }
            Text(
                value ?: placeholder,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (value != null) FontWeight.Medium else FontWeight.Normal,
                color = if (value != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        trailing?.invoke()
    }
}

@Composable
private fun FavoritesRow(favorites: List<Favorite>, from: Station?, to: Station?, onOpen: (Favorite) -> Unit, onEdit: () -> Unit) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(favorites, key = { it.key }) { f ->
            val selected = f.from.id == from?.id && f.to?.id == to?.id
            FilterChip(
                selected = selected,
                onClick = { onOpen(f) },
                leadingIcon = { Icon(Icons.Default.Star, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.secondary) },
                label = {
                    Text(
                        f.from.name + (f.to?.let { " → " + it.name } ?: ""),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 260.dp),
                    )
                },
            )
        }
        item(key = "edit") {
            IconButton(onClick = onEdit) { Icon(Icons.Default.Edit, stringResource(R.string.edit_favorites)) }
        }
    }
}

/** Order and remove favourites: the first one is the widget's, the first four are the launcher shortcuts. */
@Composable
private fun EditFavoritesDialog(
    favorites: List<Favorite>,
    onMove: (from: Int, to: Int) -> Unit,
    onRemove: (Favorite) -> Unit,
    onDone: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(stringResource(R.string.edit_favorites)) },
        text = {
            LazyColumn {
                itemsIndexed(favorites, key = { _, f -> f.key }) { i, f ->
                    val name = f.from.name + (f.to?.let { " → " + it.name } ?: "")
                    Row(Modifier.fillMaxWidth().animateItem(), verticalAlignment = Alignment.CenterVertically) {
                        FromToText(f.from.name, f.to?.name, MaterialTheme.typography.bodyLarge, Modifier.weight(1f))
                        IconButton(onClick = { onMove(i, i - 1) }, enabled = i > 0) {
                            Icon(Icons.Default.KeyboardArrowUp, stringResource(R.string.move_up, name))
                        }
                        IconButton(onClick = { onMove(i, i + 1) }, enabled = i < favorites.lastIndex) {
                            Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.move_down, name))
                        }
                        IconButton(onClick = { onRemove(f) }) {
                            Icon(Icons.Default.Delete, stringResource(R.string.remove_named, name))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.done)) } },
    )
}

/** Line + direction filter of a departure board; nothing selected ("All lines") shows every row. */
@Composable
private fun LineChipsRow(chips: List<LineChip>, allSelected: Boolean, onAll: () -> Unit, onToggle: (String) -> Unit) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "all") {
            FilterChip(selected = allSelected, onClick = onAll, label = { Text(stringResource(R.string.all_lines)) })
        }
        items(chips, key = { it.key }) { c ->
            val description = stringResource(R.string.line_to, c.line, c.destination)
            FilterChip(
                selected = c.selected,
                onClick = { onToggle(c.key) },
                modifier = Modifier.semantics { contentDescription = description },
                leadingIcon = { LineBadge(c.line, c.mode, Modifier.clearAndSetSemantics {}) },
                label = {
                    Text(c.destination, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp).clearAndSetSemantics {})
                },
            )
        }
    }
}

/** One quiet line once the offline timetable has ended (see [timetableEnd]). */
@Composable
private fun TimetableEndNote(end: TimetableEnd) {
    val color = MaterialTheme.colorScheme.error
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.Top) {
        Icon(Icons.Default.Warning, null, Modifier.padding(top = 1.dp).size(16.dp), tint = color)
        Spacer(Modifier.width(8.dp))
        Text(
            stringResource(R.string.timetable_ended, end.lastDay.weekdayDate()),
            style = MaterialTheme.typography.bodySmall,
            color = color,
        )
    }
}

@Composable
private fun OfflineDataBanner(progress: TimetableStore.Progress?, onDownload: () -> Unit) {
    val m = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
    if (progress != null) {
        val pct = progress.fraction?.let { " ${(it * 100).toInt()} %" } ?: ""
        InfoCard(
            AppIcons.Download,
            stringResource(R.string.offline_loading_title),
            stringResource(
                if (progress.phase == TimetableStore.Phase.DOWNLOADING) R.string.offline_downloading else R.string.offline_importing,
            ) + pct,
            m,
        ) {
            val fraction = progress.fraction
            if (fraction != null) {
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    } else {
        InfoCard(AppIcons.CloudOff, stringResource(R.string.offline_missing_title), stringResource(R.string.offline_missing_body), m) {
            FilledTonalButton(onClick = onDownload) {
                Icon(AppIcons.Download, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.download_now))
            }
        }
    }
}

@Composable
private fun ProblemCard(p: Problem, onRetry: () -> Unit) {
    val m = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
    when (p) {
        Problem.NO_DATA_OFFLINE -> InfoCard(AppIcons.CloudOff, stringResource(R.string.problem_offline_title), stringResource(R.string.problem_offline_body), m) {
            TextButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
        }
        Problem.NEEDS_INTERNET -> InfoCard(AppIcons.CloudOff, stringResource(R.string.problem_internet_title), stringResource(R.string.problem_internet_body), m) {
            TextButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
        }
        Problem.OUT_OF_RANGE -> InfoCard(Icons.Default.Warning, stringResource(R.string.problem_range_title), stringResource(R.string.problem_range_body), m)
        Problem.FAILED -> InfoCard(Icons.Default.Warning, stringResource(R.string.problem_failed_title), null, m) {
            TextButton(onClick = onRetry) {
                Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.retry))
            }
        }
    }
}

@Composable
private fun EmptyState(recents: List<Station>, nearby: NearbyState, onNearest: (() -> Unit)?, onPick: (Station) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(88.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(AppIcons.Bus, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.empty_title), style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (onNearest != null) {
        Spacer(Modifier.height(20.dp))
        FilledTonalButton(onClick = onNearest, enabled = nearby != NearbyState.Locating) {
            if (nearby == NearbyState.Locating) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                Icon(Icons.Default.Place, null, Modifier.size(18.dp))
            }
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.nearest_stop))
        }
        if (nearby is NearbyState.Failed) {
            Spacer(Modifier.height(8.dp))
            Text(
                nearbyProblemText(nearby.reason),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
            )
        }
        }
    }
    if (recents.isNotEmpty()) {
        Text(
            stringResource(R.string.recent),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        recents.forEach { st -> StationRow(st, if (st.isPlace) placeIcon(st) else AppIcons.History) { onPick(st) } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeSheet(
    current: kotlinx.datetime.LocalDateTime,
    arriveBy: Boolean,
    /** Arrive-by needs a destination; without one the sheet only picks a departure time. */
    canArriveBy: Boolean,
    onNow: () -> Unit,
    onPick: (kotlinx.datetime.LocalDateTime, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val today = nowLocal().date
    var arrive by remember { mutableStateOf(arriveBy && canArriveBy) }
    var date by remember { mutableStateOf(current.toLocalDate()) }
    var showDate by remember { mutableStateOf(false) }
    val timeState = rememberTimePickerState(current.hour, current.minute, is24Hour = true)

    // Typing a time opens the keyboard: the sheet must be fully open and move its content above the keyboard,
    // or the time fields and "Apply" end up hidden behind it.
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text(stringResource(if (arrive) R.string.arrival_time else R.string.departure_time), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            if (canArriveBy) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf(false to R.string.depart_at, true to R.string.arrive_by).forEachIndexed { i, (value, label) ->
                        SegmentedButton(
                            selected = arrive == value,
                            onClick = { arrive = value },
                            shape = SegmentedButtonDefaults.itemShape(i, 2),
                        ) { Text(stringResource(label)) }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = false, onClick = onNow, label = { Text(stringResource(R.string.now)) })
                FilterChip(selected = date == today, onClick = { date = today }, label = { Text(stringResource(R.string.today)) })
                FilterChip(selected = date == today.plusDays(1), onClick = { date = today.plusDays(1) }, label = { Text(stringResource(R.string.tomorrow)) })
                FilterChip(
                    selected = date != today && date != today.plusDays(1),
                    onClick = { showDate = true },
                    label = {
                        Text(if (date != today && date != today.plusDays(1)) dayLabel(date, today) else stringResource(R.string.pick_date))
                    },
                )
            }
            Spacer(Modifier.height(16.dp))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { TimeInput(timeState) }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { onPick(date.atTime(timeState.hour, timeState.minute), arrive) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.apply)) }
        }
    }

    if (showDate) {
        val dps = rememberDatePickerState(
            initialSelectedDateMillis = date.atTime(0, 0).toInstant(TimeZone.UTC).toEpochMilliseconds(),
        )
        DatePickerDialog(
            onDismissRequest = { showDate = false },
            confirmButton = {
                TextButton(onClick = {
                    dps.selectedDateMillis?.let { date = Instant.fromEpochMilliseconds(it).toLocalDateTime(TimeZone.UTC).date }
                    showDate = false
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { showDate = false }) { Text(stringResource(R.string.cancel)) } },
        ) { DatePicker(dps) }
    }
}

/**
 * A spinner that only shows once loading has taken [SPINNER_DELAY_MS]: the timetable board usually comes sooner, and a
 * spinner flashing for a moment on every app start looks like a load of its own. Takes its room from the start.
 */
@Composable
private fun DelayedProgress() {
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(SPINNER_DELAY_MS)
        show = true
    }
    if (show) CircularProgressIndicator() else Spacer(Modifier.size(40.dp))
}

private const val SPINNER_DELAY_MS = 250L
