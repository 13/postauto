# Design: realtime extras (tracked status, platform changes, bus position, stored alerts, backup delays)

Date: 2026-12-02 · Status: draft for approval

## Why

postauto shows departures for all of South Tyrol, live from EFA when possible and from the on-device GTFS timetable otherwise. The data sources carry more than the app uses. Riders should be able to see:

1. whether a time is **tracked** or only the timetable, and whether the **platform changed**;
2. **where their bus is right now** ("at Algund Mitte", "3 stops away");
3. **service alerts even offline**, and closed stops while picking a stop;
4. **delays even when EFA fails**, from a second source.

Ticket prices were considered and dropped (the user doesn't want them).

## Goals

- G1 Live boards show "no live data" on departures that are not realtime-tracked, so a bare time no longer looks like "on time".
- G2 A changed platform/track is visibly marked ("Platform 3, instead of 1").
- G3 The details sheet of a ride shows the vehicle's current position relative to the stop list, refreshed while open.
- G4 Service alerts from the GTFS-RT feed are cached on the device: offline boards show them, and the stop picker marks stops with an active stop-level alert.
- G5 When EFA fails and the timetable is shown, delays from the GTFS-RT trip-updates feed are applied (app and widget).

## Non-goals

- No map, no route geometry, no ticket prices, no push notifications for alerts, no protobuf (feeds are JSON).
- No own server/proxy (approach B rejected, see below).
- Widget layout does not change for G1–G3. For G5 it gets per-row delays and a footer text (see 5).

## Anti-goals (a failure even if it "works")

- Realtime must **never delay the first result**: the timetable still shows instantly, EFA still replaces it. All new fetches run beside, not before.
- **Never show the wrong bus.** A position is only shown for an exact GTFS `trip_id` + `start_date` match. Otherwise show nothing.
- **No surprise mobile data.** Vehicle positions only while a details sheet is open. Alerts at most hourly. Trip updates only after EFA failed.
- The existing timetable must keep working while the new format is pending (no "Offline timetable missing" after the app update).

## Data sources (verified 2026-12-02)

Base `https://gtfs.api.opendatahub.com/v1/realtime/sta-time-tables/` (JSON, GTFS-RT 2.0, FULL_DATASET):

| Feed | Size (compressed) | Content |
|---|---|---|
| `vehicle-positions` | ~70 KB | ~120 vehicles: `vehicle.trip.trip_id`, `trip.start_date` (YYYYMMDD), `position.latitude/longitude`, `stop_id` (stop point, e.g. `it:22021:47:1:1564`), `current_status` (`STOPPED_AT` / `IN_TRANSIT_TO`), `timestamp` (epoch s) |
| `trip-updates` | ~240 KB | ~65 trips: `trip_update.trip.trip_id/start_date`, `stop_time_update[]` with `stop_sequence`, `stop_id`, `arrival.delay` / `departure.delay` (s) |
| `service-alerts` | ~190 KB | ~66 alerts: `active_period[] {start,end}` (epoch s), `informed_entity[] {stop_id | route_id | trip…}`, `cause`, `effect` (`NO_SERVICE`, `DETOUR`, `UNKNOWN_EFFECT`, …), `header_text` / `description_text` `.translation[] {text, language}` |

Feed `trip_id`s use the static GTFS IDs (e.g. `12.TA.84-274-26a-2.5.H`). EFA `stopEvents` IDs (`AVMSTripID`) do **not** match them, so a live departure is matched to a timetable trip with the existing `OfflineTimetable.findTrip` (station + scheduled departure + line).

EFA fields (already in the DM response, unused): `stopEvents[].isRealtimeControlled` (true exactly when `departureTimeEstimated` is present in samples), `location.properties.plannedPlatformName` next to `platformName`. Trip legs carry the same on `origin`/`destination`/`stopSequence[]`.

A station ID is the first three `:`-parts of a stop ID (`it:22021:47`).

## Approaches

- **A. App reads the GTFS-RT feeds directly (chosen).** Nothing to host. The cost is bigger downloads than strictly needed, kept small by fetching only on demand (see anti-goals).
- B. Filtering proxy (`sta.py serve` extended). The phone gets small answers, but it needs hosting and the app stops being standalone. Rejected.
- C. Match vehicles without GTFS IDs (line + distance to route). No database change, but it shows the wrong bus when two buses of the same line are near each other. Rejected (anti-goal).

The user chose A.

## Design

### 1. Timetable database keeps GTFS IDs

- `GtfsImporter`: `trip` gets `gid TEXT` (GTFS `trip_id`), `route` gets `gid TEXT` (GTFS `route_id`). The `SCHEMA_VERSION` stays `"1"` (so old databases are still accepted). A new meta key `rt_ids = "1"` marks a database that has them. Index on `trip(gid)` is not needed (lookups go ref → gid; alerts go route gid → short name over ~few hundred routes).
- `OfflineTimetable` detects `rt_ids`. Without it, all realtime ID functions return null/empty and the features silently stay off.
- `TimetableStore`: a database without `rt_ids` counts as **stale** (`isStale()` true) and the "feed size unchanged" shortcut is skipped once. The existing weekly WorkManager job (Wi-Fi-only setting respected) therefore fetches the new format on its next run. On app start with such a database, enqueue that update once (same constraints) so it doesn't wait a week. Cost: one ~70 MB download per user.
- New `OfflineTimetable` functions: `tripGid(ref): String?` and `routeShortByGid(gid): String?`. Stop sequences come from `tripStops`.

### 2. Tracked status and platform changes (G1, G2)

- `Departure` gains `tracked: Boolean` (from `stopEvents[].isRealtimeControlled == true`) and `plannedPlatform: String?` (only set when different from `platform`). `Leg` gains `tracked: Boolean` from the **leg's own** `isRealtimeControlled` (in trip responses `origin.departureTimeEstimated` is filled even on untracked legs, so estimates there are no signal). `StopTime` gains `plannedPlatform: String?`. Offline items: `tracked = false`, `plannedPlatform = null`.
- EFA only reports realtime for a bus shortly before it leaves (in samples: everything in the next ~50 min at Meran, only the next bus at a rural stop). So "untracked" is only meaningful for departures leaving soon.
- Display (Android + iOS, rows and details sheet):
  - On a **live** board for "now" (no time chosen), a non-cancelled departure with `tracked == false` that leaves within the next **15 min** shows a muted "no live data" label where the delay would be. Later departures show nothing, as today. Connections: same rule on the first ride leg. (Builder's call, taken in review: the window avoids labelling almost every row.)
  - A platform change shows the new platform in the "late" colour plus "(instead of 1)", with the same in the accessibility text.
- Widget: unchanged.

### 3. Where is the bus (G3)

- New `RealtimeClient` (shared, Ktor, same timeouts style as `EfaClient`): `vehiclePositions()`, `tripUpdates()`, `alerts()`, each parsed by a pure `GtfsRtParser` (unit-tested with trimmed real samples in test resources).
- `Repository.vehicleFor(ref: OfflineTripRef): VehicleState?`: resolves `tripGid(ref)` and the trip's route gid, fetches positions (cache the whole feed result for 20 s so several legs share one download), picks the entity with equal `trip_id`, equal `route_id` and `start_date == ref.serviceDay`. The route check guards against a trip ID reused for another trip in a newer feed (checked 2026-12-02: a one-day-old timetable matched 98/98 live vehicles by trip and route ID). The same three-part match is used for trip updates. Returns `VehicleState(stationGid, status, at: LocalDateTime)` where `stationGid` comes from the entity's `stop_id`. A position older than 5 min → null.
- Matching rides: a departure uses `offlineRef ?: findTrip(...)` (as `stopsOf` already does). A connection's ride leg uses `offlineRef ?: findTrip(leg.from.stationId, line, mode, leg.from.depPlanned)`.
- `MainViewModel`: while `details` is non-null and the device is online, poll every 30 s (only when the ride is today or crosses midnight, i.e. a position can exist). `Details` gains `vehicles: Map<Int /*leg index*/, VehicleState>`. Stopping: on `hideDetails()` or a new details request.
- Display in the details sheet, per leg:
  - In the stop list, the stop the vehicle is at (`STOPPED_AT`) or heading to (`IN_TRANSIT_TO`) gets a vehicle icon (bus/train by mode), placed on the stop row or between it and the previous row.
  - A one-line summary above the list: before the boarding stop → "Bus is N stops away" (N = boarding seq − vehicle's stop seq, counting the target stop for IN_TRANSIT_TO); otherwise "Bus is at X" / "Bus is heading to X". Followed by "· h:mm" of the position time when older than 2 min.
  - The stop list today starts at the boarding stop. To count stops before it, `tripStops` must also be able to return earlier stops; only the count and the vehicle's current stop name before the boarding stop are shown, not the full earlier list.
  - No position → nothing (no "unknown" text).

### 4. Stored service alerts (G4)

- `AlertStore` (data layer): saves the raw `service-alerts` JSON to the data folder plus fetch time. `refreshIfOld()` fetches when online and older than 60 min. Called (fire-and-forget, never awaited by a board) from app foreground/each `load()`, and from `WidgetUpdateWorker` and `UpdateWorker`.
- `Alert(id, start, end, stationGids: Set, routeGids: Set, effect, title, text)` with title/text chosen in app language, fallback de → it → first. Expired alerts (end < now) are dropped when parsed. Missing `end` = open-ended.
- Offline boards (`Source.OFFLINE`, including backup-delay boards): `Board.notices` = alerts active at the board's time that inform the board's station or any route of a shown departure/leg. Converted to the existing `Notice(title, text, lines)`, `lines` = route short names via `routeShortByGid`; a stop-level alert gets the lines of all departures shown (so the ⚠ marks them). The existing notice card and ⚠ rows then work unchanged.
- Live boards keep EFA's notices only (merging would duplicate the same disruptions in two wordings).
- Stop picker (search results, nearby, favourites, recents): a station with an alert active **now** that names one of its stop points shows a second muted line "⚠ <title>". If the alert has an end within 60 days: "· until <date>". Route-level alerts are not shown there.

### 5. Backup delays (G5)

- `Repository.backupDelays(board: Board<Departure|Connection>): Board` — fetches trip updates (own 5 s deadline), and for each departure / ride leg with a resolvable trip gid and matching `start_date` applies the delay for that stop: the `stop_time_update` for the stop's sequence, else the last update with a lower sequence (GTFS-RT propagation rule). Departure delay preferred, arrival delay otherwise. Sets `estimated` and `tracked = true` on those items only. A trip with `schedule_relationship: CANCELED`, or the item's stop marked `SKIPPED`, sets `cancelled = true` (builder's call: cheap and avoids showing a dead bus as running).
- `Board` gains `delaysAt: LocalDateTime?` (feed header timestamp). Header text: "Offline timetable · delays hh:mm".
- Used where EFA failed and the timetable is shown: `MainViewModel.loadTwoPhase` failure path (after publishing the timetable, run backup delays and publish again if any applied), `Repository.departures/connections` fallback (widget, load more).
- Rows on such boards render delays like a live board, but per item: `live = board is live || item.tracked`.
- **Widget** (this was the original point of item 4, so it is in scope): `WidgetRow` gets `tracked`, `WidgetData` gets `delaysAt`; both go into the stored encoding (old stored data decodes with defaults). `RowLine` shows delays when the source is live **or** the row is tracked. The footer says "Timetable · delays hh:mm" for such data. Backup delays age out like live data: older than 30 min → labelled "Updated hh:mm" via the existing staleness rule, applied to `delaysAt`.

### Strings (en, de, it; regenerate iOS catalogs)

"no live data", "Platform %1$s (instead of %2$s)" / "Track …", "%1$s is %2$d stops away" (plural), "%1$s is at %2$s", "%1$s is heading to %2$s" (bus/train word by mode), "Offline timetable · delays %1$s", "Timetable · delays %1$s" (widget), "until %1$s".

### iOS

The SwiftUI views mirror every UI change (rows, details sheet, picker line), through the existing bridge/`Watch` mirror. iOS still can't be built here; it must at least compile on the Kotlin side (`compileKotlinIosArm64`) and the Swift changes follow existing patterns.

### Testing

- Parser tests with trimmed real feed samples (all three feeds + EFA fields).
- Importer test: `gid` columns and `rt_ids`; store test: old database stays usable and counts as stale, size shortcut skipped.
- Matching tests: vehicle → stop seq, stale position dropped, wrong `start_date` ignored; delay propagation; alerts filtering by station/route/time and language fallback.
- View-model tests: polling starts/stops with the sheet; backup delays only after EFA failure and never before the timetable is shown.
- Opt-in live smoke test for the three feeds (like `EfaLiveSmokeTest`).

## Left to the builder

Exact icons and spacing, class/file names, cache structure inside `RealtimeClient`, how polling is wired into the existing coroutine style, test fixture trimming.
