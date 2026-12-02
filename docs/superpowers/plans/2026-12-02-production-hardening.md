# Production Hardening Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Fix every verified crash, data-loss, integrity, resource and security defect found in the 2026-12-02 audit, and add the CI gate that keeps them fixed.

**Architecture:** No new subsystems. Each task hardens one existing unit (`MainViewModel`, `TimetableStore`/`GtfsImporter`, `Repository`/`Http`, Android workers/widget, `sta.py`). It does that with a failing test first, then the smallest change that makes the test pass. Store-publishing work is listed separately (Phase 8) because the existing specs name Play/App Store publishing as a non-goal.

**Tech Stack:** Kotlin Multiplatform 2.4.21, AGP 9.5.3, ktor 3.6.2, androidx.sqlite 2.7.1, okio 3.18.2, kotlinx-coroutines 1.11.0, JUnit 6, WorkManager 2.12.0, Glance 1.2.0. Also Python ≥3.9, stdlib only (`sta.py`).

**Spec:** There is no design spec. The audit below is the requirement list. Related designs: `docs/superpowers/specs/2026-12-01-kmp-design.md`, `2026-12-01-native-ui-design.md` and `2026-12-02-realtime-design.md` (their non-goals still apply).

## What "production ready" means here (exit criteria)

No plan can *guarantee* reliability. This one makes it measurable. The branch is done when all of these hold:

1. Every finding marked **Fix** in the audit table has a test that failed before and passes after.
2. `./gradlew :shared:jvmTest :app:testDebugUnitTest :app:lintRelease :app:assembleRelease` is green locally and in CI.
   - Lint must report 0 errors. The baseline has 1 (`StationPicker.kt:150` NonObservableLocale).
3. `python3 -m unittest discover -s tests` (new, for `sta.py`) is green.
4. A manual smoke test of the minified release APK passes, using the checklist in Task 12.

Baseline at `3fa6b21`: 191 JVM tests pass and 3 are skipped (live smoke tests and the GTFS integration test). `lintDebug` fails with 1 error.

## Audit findings (source of the tasks)

Severity: C = crash/data loss, H = high, M = medium, L = low. "V" = verified by reading the full code path; "S" = suspected.

| # | Sev | Where | Defect | Task |
|---|---|---|---|---|
| A1 | C·V | `MainViewModel.kt:338-345` | Second-phase `backupDepartures`/`backupConnections` has `try/finally` but no `catch`. A `NoDataException` thrown during a DB swap or at midnight crashes the app. | 1 |
| A2 | C·V | `MainViewModel.kt:448-451` | `openDetails` → `stops()` child launch is uncaught. | 1 |
| A3 | H·V | `MainViewModel.kt:381-409` | `loadMore` is not tied to `loadGeneration`, so station A's rows get appended to station B's board. | 2 |
| B1 | H·V | `TimetableStore.kt:177-195`, `GtfsImporter` | A feed with a missing file or column imports 0 rows and still replaces the good DB. The user sees empty boards and nothing retries for 6 days. | 3 |
| B2 | M·V | `TimetableStore.kt:106-127` | Any exception in `onOpened` (index rebuild) or a transient SQLite error **deletes** the valid 41 MB DB. | 4 |
| B3 | M·S | `TimetableStore.kt:186-194` | Import runs with `synchronous=OFF` and nothing checks it before the rename. A torn DB stays "Ready". | 3 |
| B4 | L·V | `TimetableStore.kt:167-181` | An orphaned `timetable.tmp.db` (≤41 MB) is never removed. | 4 |
| B5 | L·V | `GtfsImporter.kt:57-63,176` | Stops with blank coordinates count as 0.0 in the station average. | 5 |
| B6 | L·V | `GtfsImporter.kt:99,108,154` | `" 1"` in an int column aborts the whole import. | 5 |
| B7 | L·V | `ZipArchive.kt:38-43` | No CRC check, and no line-length cap on inflated data. | 5 |
| B8 | L·V | `OfflineTimetable.kt:219` | SQL is built by concatenating a network-supplied gid. | 5 |
| B9 | M·S | `JourneyPlanner.kt:143-180` | `COALESCE(st.dep, st.arr) BETWEEN` can't use an index (3 full `st` scans per load), and the sort boxes every index, all while holding the global store lock. | 6 |
| C1 | M·V | `Repository.kt:332-336` | A failed vehicle fetch isn't cached. Legs are polled serially at 10 s each, so a 3-leg ride stalls about 30 s per poll. | 7 |
| C2 | L·V | `Http.kt:13-21` | No `requestTimeoutMillis` and no body-size cap. A slow response holds the `AlertStore` mutex, and OOM is an `Error` that gets past every `catch (e: Exception)`. | 7 |
| C3 | L·V | `Efa.kt:35,46` | Each EFA body is parsed twice. | 7 |
| C4 | L·V | `Prefs.kt:76-89` | One bad entry → `emptyList()`, and that empty list is saved on the next write, so all favourites/recents are lost. | 8 |
| C5 | M·V | `IosReminderAlarms.kt:69` + `Time.kt:51` | The iOS reminder interval uses wall-clock arithmetic, so it fires 1 h off across DST. | 9 |
| C6 | M·V | `Reminders.kt` | Fired reminders are only pruned on Android, so the iOS list grows forever. | 9 |
| D1 | H·S | `UpdateWorker.kt` | The 70 MB download + import runs as plain background work with no foreground info. WorkManager stops it after about 10 min, the partial zip is deleted, and the user sees no error. | 10 |
| D2 | M·V | `WidgetUpdateWorker.kt:51-65`, `DeparturesWidget.kt:276-283` | 15-min live fetches run all night. ↻ uses plain `enqueue` (5 taps → 5 loads), and `redrawAll` double-loads. | 11 |
| D3 | L·S | `WidgetConfigActivity.kt:67` | The activity is exported, and a foreign widget id makes `getGlanceIdBy` throw. | 11 |
| D4 | M·V | `app/build.gradle.kts:54` | Release silently signs with the debug key when `keystore.properties` is missing. | 12 |
| D5 | L·V | `StationPicker.kt:150` | Lint error NonObservableLocale. | 12 |
| D6 | L·V | `AndroidReminderAlarms.kt:62` | The notification channel only exists after the first reminder fires. | 12 |
| D7 | L·S | `PostautoApp.kt:31` et al. | Main-thread disk reads. Add StrictMode in debug builds. | 12 |
| E1 | M·V | `sta.py:390,421` | The `/realtime/<x>` passthrough URL-decodes `x` and appends it to the upstream URL (`..%2F` → arbitrary upstream path, e.g. the 70 MB zip). | 13 |
| E2 | M·V | `sta.py:430` | `serve` keeps one connection open, so it serves the pre-update DB until restarted. | 13 |
| E3 | M·V | `sta.py:375,432` | No socket timeout and unbounded threads (slowloris when bound to the LAN). | 13 |
| E4 | L·V | `sta.py:399-408` | `limit` is unbounded (`-1` means all rows). | 13 |
| E5 | L·V | `sta.py:426` | Exception text leaks into 502 bodies. | 13 |
| E6 | L·V | `tools/harvest_names.py:18-35` | During an EFA outage it overwrites `stations.tsv` with blank names. | 13 |
| F1 | M·V | repo | No CI. | 14 |
| F2 | M·V | repo | No LICENSE. | 14 (user picks the license) |

**Deliberately not fixed (and why):**
- B3's power-loss window beyond the `quick_check` gate. okio has no fsync, and the gate already catches a torn tmp DB before the swap.
- B10: `findTrip` in the repeated autumn DST hour. It needs an instant-based API change for a ~1-hour-a-year edge.
- `sta.py` naive DST datetimes (sta.py is a personal CLI, and buses rarely run at 02:00–03:00).
- iOS background-task download (iOS is unbuilt).
- HTTP Range resume of the zip. Task 10's foreground service removes the 10-min stop that made resume necessary.

## Global Constraints

- `sta.py` stays a single stdlib-only file, Python ≥3.9, with no pip installs.
- No new runtime dependencies in `shared` or `app`. Test-only dependencies must already be in `libs.versions.toml`.
- Do not bump `GtfsImporter.SCHEMA_VERSION` ("1"). A bump forces every user to re-download 70 MB. The only exception is Task 6 Step 5, and only if its measurement gate trips.
- Every new `catch (e: Exception)` in a coroutine must rethrow `CancellationException` first (project convention: see `refreshAlerts()` in `MainViewModel.kt`).
- All user-visible strings go in `android/shared/strings/values{,-de,-it}/strings.xml`. iOS catalogs are regenerated via `./gradlew :shared:generateIosStrings`.
- Run commands from `android/` unless stated otherwise.
- Commit after each task. Commit messages follow the repo style ("Area: what changed").

## Review Focus

1. **A timetable update while the app is open.** Boards that are loading must neither crash nor go empty. Tasks 1 and 4 pin this with tests that swap the store mid-load.
2. **A bad weekly feed (renamed column or truncated zip).** The previous timetable keeps working, and the error shows in Settings. Task 3 pins it.
3. **Switching stations while "load more" or live data is in flight.** Rows never mix between stations. Task 2 pins it.
4. **Weak or no network for a long time.** No request outlives the 10 s / 20 s deadlines, no poll loop stacks up requests, and the battery isn't drained overnight. Tasks 7 and 11 pin it.
5. **Upgrading with corrupt or old-format prefs.** Favourites survive per entry. Task 8 pins it.

---

## Phase 1: Crash and correctness (view model)

### Task 1: No uncaught exceptions in `load()` phase 2 and `openDetails`

**Files:**
- Modify: `android/shared/src/commonMain/kotlin/app/postauto/presentation/MainViewModel.kt:336-345, 447-451`
- Test: `android/shared/src/jvmTest/kotlin/app/postauto/presentation/RealtimeViewModelTest.kt`

**Interfaces:**
- Produces: `private suspend fun <T> quietly(what: String, block: suspend () -> T): T?` in `MainViewModel`. It rethrows `CancellationException`, logs any other exception, and returns null. Behaviour: the second-phase backup publish becomes best-effort, and `Details.loading` turns false even when `stops()` throws (with `legs` unchanged).

- [ ] **Step 1: Write the failing test** `secondPhaseFailureKeepsFirstBoard` in `RealtimeViewModelTest`:
  1. EFA answers 500, and the trip-updates response is held on a `CompletableDeferred` (the second phase's `backupDepartures(cachedOnly = false)` downloads it).
  2. While it's held, delete `data/timetable.db` and `runBlocking { repo.store.open() }`. That gives status `Missing` and `read` returns null, so phase 2's `offline()` throws `NoDataException.Offline`.
  3. Release the deferred and `settle`.
  4. Assert `vm.state.value.departures` is non-empty, `loading == false`, and the test dispatcher saw no uncaught exception.

  A2 (`stops()` throwing) can only be reproduced with a SQL error on an open connection, which has no test hook. It's covered by using the same `quietly` wrapper; check it in review.
- [ ] **Step 2: Run it.** `./gradlew :shared:jvmTest --tests '*RealtimeViewModelTest*'`. Expected: FAIL with the uncaught `NoDataException.Offline`.
- [ ] **Step 3: Implement.** Wrap the `if (outcome == LoadOutcome.Offline && efaFailed) { … }` block in `quietly("backup delays") { … }`. In `openDetails`, use `val legs = quietly("stops") { stops() }`, and on null set only `loading = false`.
- [ ] **Step 4: Run them.** Expected: PASS, and the whole `:shared:jvmTest` is still green.
- [ ] **Step 5: Commit** `Main view model: second-phase and stop-list failures no longer crash`

### Task 2: "Load more" belongs to one board

**Files:**
- Modify: `MainViewModel.kt` (`loadMore`, `load`, `searchChanged`/`pick`)
- Test: `RealtimeViewModelTest.kt`

**Interfaces:**
- Produces: `private var loadMoreJob: Job?`, cancelled at the start of every `load()`.

- [ ] **Step 1: Write the failing test** `loadMoreDroppedAfterStationChange`:
  - Open the board for station A, then hold A's next EFA departures response on a `CompletableDeferred`.
  - Call `vm.loadMore()`, then `vm.pick(FROM, stationB)`, and let B's board settle. Then complete the deferred.
  - Assert every `departures[i].stationId` is B's and `loadingMore == false`.
- [ ] **Step 2: Run it.** Expected: FAIL (A's rows are appended).
- [ ] **Step 3: Implement.**
  - `loadMore` captures `val gen = loadGeneration` and `from.id`, assigns its job to `loadMoreJob`, and inside `_state.update` keeps `st` unchanged unless `gen == loadGeneration && st.from?.id == from.id && st.source == s.source`.
  - `load()` calls `loadMoreJob?.cancel()` and resets `loadingMore = false`.
- [ ] **Step 4: Run it.** Expected: PASS.
- [ ] **Step 5: Commit** `Main view model: load more is cancelled by a new search`

## Phase 2: Timetable data integrity

### Task 3: Never swap in a broken or empty timetable

**Files:**
- Modify: `android/shared/src/commonMain/kotlin/app/postauto/core/GtfsImporter.kt`
- Modify: `android/shared/src/commonMain/kotlin/app/postauto/data/TimetableStore.kt:177-195`
- Test: `android/shared/src/jvmTest/kotlin/app/postauto/data/TimetableStoreTest.kt`

**Interfaces:**
- Produces:
  - `class FeedRejected(message: String) : Exception(message)` in `GtfsImporter.kt`.
  - `GtfsImporter.Companion.REQUIRED: Map<String, List<String>>`:
    - `stops.txt` → `stop_id, stop_name`
    - `routes.txt` → `route_id`
    - `trips.txt` → `route_id, service_id, trip_id`
    - `stop_times.txt` → `trip_id, stop_id, stop_sequence`
  - `internal fun verifyImported(sql: Sql, previousStRows: Long?)` in `TimetableStore`.
  - Meta key `st_rows` written by the importer.

- [ ] **Step 1: Write failing tests** in `TimetableStoreTest`. Build the variant feeds by editing the existing `feed` map: extract a `feed(files: Map<String,String>)` helper from the `run {}` block.
  - `missingStopsKeepsOldTimetable`:
    1. `update` with the good feed.
    2. `update` with a feed lacking `stops.txt`. It throws `FeedRejected`.
    3. `s.read { departures(...) }` still returns `["221"]`.
    4. `s.lastError.value` contains `"stops.txt"`.
  - `renamedColumnRejected`: `stop_times.txt` header uses `stopid`. `update` throws `FeedRejected`, and the message names `stop_times.txt` and `stop_id`.
  - `shrunkFeedRejected`: write meta `st_rows = 1000` into the first DB (via `openSql` on `data/timetable.db`). The second update with the 2-row feed throws, because 2 < 50% of 1000.
  - `expiredFeedRejected`: a calendar ending yesterday makes `update` throw.
  - `calendarDatesOnlyFeedAccepted`: no `calendar.txt`, only `calendar_dates.txt`, imports fine. This guards against over-strictness, because `calendar.txt` is optional in GTFS.
- [ ] **Step 2: Run.** `./gradlew :shared:jvmTest --tests '*TimetableStoreTest*'`. Expected: the four rejection tests FAIL.
- [ ] **Step 3: Implement.**
  - Importer: before inserting, check every `REQUIRED` file exists and its header has every listed column. Otherwise throw `FeedRejected("<file>: missing column <col>")`. At the end, write `st_rows` to meta.
  - Store: after `import` and before `swap(null)`, run `verifyImported(sql, previous)`. It throws `FeedRejected` when any of these holds:
    - `SELECT count(*) FROM station` = 0
    - `SELECT count(*) FROM trip` = 0
    - `st_rows < 0.5 * previous`, where previous is the current DB's `st_rows`, if any
    - meta `valid_to` < today
    - `PRAGMA quick_check` ≠ `"ok"`

    The existing catch already keeps the old DB and sets `lastError`. Make sure `lastError` gets `e.message`.
- [ ] **Step 4: Run.** Expected: all `TimetableStoreTest` tests PASS. Also run `./gradlew :shared:jvmTest --tests '*GtfsIntegrationTest*' -Dgtfs.zip=…` with the real feed: download it with `curl -o /tmp/claude…/sta.zip https://gtfs.api.opendatahub.com/v1/dataset/sta-time-tables/raw`. Expected: PASS. The real feed must clear the gate.
- [ ] **Step 5: Commit** `Timetable store: reject empty, shrunk, expired or corrupt imports and keep the old database`

### Task 4: Opening the database never destroys a good one

**Files:**
- Modify: `TimetableStore.kt:96-127` (`openLocked`)
- Test: `TimetableStoreTest.kt`

**Interfaces:**
- Consumes: Task 3's `feed(...)` helper.
- Produces: `openLocked` deletes the DB only when (a) `meta.schema != SCHEMA_VERSION` or (b) the open/meta query throws an exception whose message contains `SQLITE_CORRUPT`, `SQLITE_NOTADB`, `malformed` or `not a database`. On any other exception it keeps the file, sets status `Missing`, and records `lastError`. `onOpened` runs after `Ready` is published, in its own try/catch, and its failure only logs.

- [ ] **Step 1: Write failing tests:**
  - `onOpenedFailureKeepsDatabase`: store with `onOpened = { error("index") }`. After `update`, the file `data/timetable.db` exists and status is `Ready`.
  - `garbageFileIsReplacedByMissing`: write 4 KB of `0x41` to `data/timetable.db`, then `open()`. The status is `Missing` and the file is deleted.
  - `orphanTmpRemovedOnOpen`: create `data/timetable.tmp.db` and `data/timetable.tmp.db-journal`, then `open()`. Both are gone.
- [ ] **Step 2: Run.** Expected: the first and third FAIL.
- [ ] **Step 3: Implement** as described in Interfaces. The tmp cleanup goes at the top of `openLocked`, guarded so it can't race with `update`: `openLocked` is called under `lock`, and `update` holds `mutex`. So delete tmp only when `!mutex.isLocked`.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** `Timetable store: keep the database when only the open callback fails; clean up orphaned temp files`

### Task 5: Importer and zip robustness

**Files:**
- Modify: `GtfsImporter.kt:57-63, 99, 108, 154, 176`, `ZipArchive.kt:38-43`, `OfflineTimetable.kt:217-219`
- Test: `android/shared/src/jvmTest/kotlin/app/postauto/core/ZipArchiveTest.kt`, `OfflineTimetableTest.kt`, `android/shared/src/commonTest/kotlin/app/postauto/core/CsvTest.kt`

**Interfaces:**
- Produces: `ZipArchive.read(name)` verifies CRC32 and declared size on `close()`/EOF, and throws `java.io.IOException`-compatible `okio.IOException("crc mismatch: <name>")`. It also caps lines at `MAX_LINE = 64 * 1024`.

- [ ] **Step 1: Write failing tests:**
  - `ZipArchiveTest.storedEntryCrcMismatchThrows`: build a STORED entry and flip one data byte in the bytes. Reading it to the end throws `IOException` with message containing `crc`.
  - `ZipArchiveTest.overlongLineThrows`: a 100 KB line without a newline throws.
  - `OfflineTimetableTest.blankCoordinatesIgnoredInStationAverage`: stops `it:1:10:0:1` (46.69, 11.17) and `it:1:10:0:2` with blank lat/lon. The station's lat/lon equal 46.69/11.17.
  - `OfflineTimetableTest.paddedIntegersImport`: `stop_sequence` `" 2"` imports, and the trip has 2 stops.
  - `OfflineTimetableTest.routeShortByGidIsBound`: `routeShortByGid("x' OR '1'='1")` returns `null`, and `routeShortByGid(realGid)` returns the short name.
- [ ] **Step 2: Run.** Expected: all FAIL except possibly `routeShortByGidIsBound`, which is a guard.
- [ ] **Step 3: Implement.**
  - Wrap the entry source in a CRC32-checking `ForwardingSource`. Okio has no CRC32 in common; use a small table-driven `Crc32` in `ZipArchive.kt`, about 15 lines.
  - Use `readUtf8LineStrict(MAX_LINE)`, treating `EOFException` at the true end as the last line.
  - Station average: only add coordinates that parse to non-zero values, with a separate counter.
  - `.trim().toInt()` on int columns.
  - `query("SELECT short FROM route WHERE gid = ?", listOf(gid))`.
- [ ] **Step 4: Run** `:shared:jvmTest`. Expected: PASS, including the real-feed `GtfsIntegrationTest` from Task 3.
- [ ] **Step 5: Commit** `GTFS import: CRC and line-length checks, tolerant numbers and coordinates, bound gid query`

### Task 6: Planner timeline load (measured first)

**Files:**
- Modify: `android/shared/src/commonMain/kotlin/app/postauto/core/JourneyPlanner.kt:143-175`
- Test: `android/shared/src/jvmTest/kotlin/app/postauto/core/JourneyPlannerTest.kt`, `GtfsIntegrationTest.kt`

**Interfaces:**
- Produces: the same `Timeline` constructor arguments. Only the query and the sort change.

- [ ] **Step 1: Measure the baseline.** Run `GtfsIntegrationTest` with the real feed and record the printed timeline-load ms and the peak heap (`-Xmx256m` must still pass). Paste both numbers into the commit message.
- [ ] **Step 2: Write the guard test** `JourneyPlannerTest.sameConnectionsAfterSortRewrite`. Plan 5 fixed queries on the synthetic network and assert the exact `Connection` lists (copy the current outputs as expectations before changing code).
- [ ] **Step 3: Implement.**
  - Replace `COALESCE(st.dep, st.arr) BETWEEN` with `st.dep BETWEEN`. The importer stores `dep = dep ?: arr`, so `dep` is null only when both are; check this in `GtfsImporter` and cite the line in a comment.
  - Replace the boxed `sortedWith` with one primitive `LongArray.sort()`. Hops are appended in `ORDER BY st.trip, st.seq` order, so for equal `dep` and `arr` the hop index already orders by `(trip, seqFrom)`. Ties therefore break on the index itself, and the result equals today's 4-key comparator.
  - Pack each hop's key as follows, with `base = lo - 3600` (the query's lower bound, plus `off`):

    ```kotlin
    key = ((dep - base).toLong() shl 43) or ((arr - base).toLong() shl 22) or index.toLong()
    ```

    `require` that `dep - base` and `arr - base` are in `0 until (1 shl 20)` (12 days of seconds) and `n < (1 shl 22)`. Recover each index with `(key and 0x3FFFFF).toInt()`.
- [ ] **Step 4: Measure again.** Expected: timeline load ≤ the baseline, and the guard test passes.
- [ ] **Step 5 (gate):** only if the post-change JVM load is still > 300 ms, add `CREATE INDEX st_dep ON st(dep)` and bump `SCHEMA_VERSION` to `"2"`. Measure the DB size delta and note it in the README's "about 41 MB". Otherwise skip, and note "gate not tripped: N ms" in the commit.
- [ ] **Step 6: Commit** `Journey planner: indexable time filter and unboxed sort (timeline load X → Y ms)`

## Phase 3: Network resilience and persisted state

### Task 7: Bounded HTTP, cached vehicle failures, single EFA parse

**Files:**
- Modify: `android/shared/src/commonMain/kotlin/app/postauto/core/Http.kt`, `Efa.kt:30-50`, `GtfsRt.kt:85-90`, `data/Repository.kt:328-336`
- Test: `android/shared/src/jvmTest/kotlin/app/postauto/data/RealtimeRepositoryTest.kt`, `core/EfaParserTest.kt`

**Interfaces:**
- Produces:
  - `const val MAX_BODY_BYTES = 8L * 1024 * 1024` and `suspend fun HttpResponse.boundedText(): String` in `Http.kt`, which throws `IOException("response too large")`. It checks `contentLength()` first, then reads at most `MAX_BODY_BYTES + 1` bytes via `bodyAsChannel()`.
  - `HttpTimeout.requestTimeoutMillis = 20_000`.
  - `vehicleCache: Pair<ValueTimeMark, Feed<VehiclePosition>?>?`, where a `null` feed means a failure cached for `VEHICLE_CACHE`.

- [ ] **Step 1: Write failing tests:**
  - `RealtimeRepositoryTest.vehicleFailureCached`: vehicle-positions answers 500 and counts requests. Two `vehicleFor(d)` calls give `count("vehicle-positions") == 1`.
  - `RealtimeRepositoryTest.oversizedBodyIsAFailureNotACrash`: service-alerts answers 9 MB of `[`. `refreshAlerts()` returns normally, and the stored alerts are unchanged.
  - `EfaParserTest.departuresAndNoticesFromOneParse`: call the new `Efa.parseDepartureResponse(body)`, which returns departures + notices, and assert both are equal to the previous two-call results for `dm_bozen_notices.json`.
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement** per Interfaces. Replace every `bodyAsText()` in `Efa.kt`, `GtfsRt.kt` and `AlertStore` with `boundedText()`. `TimetableStore.download` streams to a file and is excluded.
- [ ] **Step 4: Run** `:shared:jvmTest`. Expected: PASS.
- [ ] **Step 5: Commit** `Network: 20 s request deadline, 8 MB body cap, cached vehicle failures, one EFA parse`

### Task 8: Favourites and recents survive a bad entry

**Files:**
- Modify: `android/shared/src/commonMain/kotlin/app/postauto/data/Prefs.kt:70-89`
- Test: `android/shared/src/commonTest/kotlin/app/postauto/data/PrefsTest.kt`

- [ ] **Step 1: Write the failing test** `oneBrokenFavoriteKeepsTheRest`. Set `favorites` to `[{"from":{"id":"a","name":"A"}},{"from":{}},42]`. `prefs.favorites` has exactly one entry, with id `"a"`, and after `toggleFavorite(other)` the stored JSON still contains `"a"`. Write the same test for recents: `oneBrokenRecentKeepsTheRest`.
- [ ] **Step 2: Run** `./gradlew :shared:jvmTest --tests '*PrefsTest*'`. Expected: FAIL (empty list).
- [ ] **Step 3: Implement.** Parse each element on its own: `jsonArray.mapNotNull { runCatching { favFrom(it.jsonObject) }.getOrNull() }`. Keep the outer `runCatching` for non-array JSON only. Replace the `!!` uses with `?: error(...)` inside the per-element block.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** `Prefs: a corrupt favourite or recent no longer wipes the list`

### Task 9: Reminders: DST-correct iOS trigger, pruning on every platform

**Files:**
- Modify: `android/shared/src/commonMain/kotlin/app/postauto/core/Time.kt` (add a function), `data/Reminders.kt:51-95`, `android/shared/src/iosMain/kotlin/app/postauto/data/IosReminderAlarms.kt:69`
- Test: `android/shared/src/commonTest/kotlin/app/postauto/core/GtfsTimeTest.kt` (or a new `TimeTest.kt`), `data/RemindersTest.kt`

**Interfaces:**
- Produces:
  - `fun secondsUntil(now: Instant, at: LocalDateTime, zone: TimeZone = ZONE): Long` in `Time.kt`.
  - `Reminders.prunePast(now: LocalDateTime = nowLocal())`, which drops reminders whose `planned` (or `estimate`, if later) is more than 10 minutes past. It is called from `rescheduleAll()`.

- [ ] **Step 1: Write failing tests:**
  - `secondsUntilAcrossSpringForward`: `now` = 2026-03-28T22:00 Europe/Rome as an Instant, `at` = 2026-03-29T07:00. Expected `8 * 3600` (not 9 h).
  - `secondsUntilAcrossFallBack`: 2026-10-24T22:00 → 2026-10-25T07:00. Expected `10 * 3600`.
  - `RemindersTest.pastRemindersPrunedOnReschedule`: store one reminder planned 1 h ago and one in 1 h, then call `rescheduleAll()`. `active` holds only the future one, and the fake alarms saw `cancel` for the past key.
- [ ] **Step 2: Run.** Expected: FAIL (the function doesn't exist; past reminders are kept).
- [ ] **Step 3: Implement.** In `IosReminderAlarms`, replace `between(nowLocal(), it)` with `secondsUntil(Clock.System.now(), it)`. `between` stays for its existing (non-reminder) callers.
- [ ] **Step 4: Run** `:shared:jvmTest`. Expected: PASS. iOS compile is checked on a Mac only. Note in the commit that `:shared:compileKotlinIosSimulatorArm64` was not run, if no Mac is available.
- [ ] **Step 5: Commit** `Reminders: DST-correct iOS trigger interval; past reminders pruned on every platform`

## Phase 4: Android platform

### Task 10: The timetable download survives WorkManager's 10-minute limit

**Files:**
- Modify: `android/app/src/main/java/app/postauto/data/UpdateWorker.kt`, `android/app/src/main/AndroidManifest.xml`, `android/shared/strings/values{,-de,-it}/strings.xml`
- Test: `android/app/src/test/java/app/postauto/data/UpdateWorkerTest.kt` (new; Robolectric is **not** in the catalog, so test the pure part only. See Step 1.)

**Interfaces:**
- Produces:
  - `internal fun updateForegroundInfo(context: Context, id: Int, progress: Float?): ForegroundInfo`.
  - Notification channel id `"timetable"`.
  - New strings `update_channel` ("Timetable download" / "Fahrplan-Download" / "Download orario") and `update_notification` ("Downloading timetable…" / "Fahrplan wird geladen…" / "Scaricamento orario…").

- [ ] **Step 1: Write the failing test.** There's no Robolectric, so make the policy a pure function: `internal fun shouldRunInForeground(force: Boolean, attempt: Int): Boolean` (true when `force` or `attempt > 0`, because a retry means the previous run was stopped). Unit-test its truth table in `UpdateWorkerTest`.
- [ ] **Step 2: Run** `./gradlew :app:testDebugUnitTest`. Expected: FAIL to compile, then FAIL.
- [ ] **Step 3: Implement.**
  - In `doWork`, when `shouldRunInForeground(...)`, call `setForeground(updateForegroundInfo(...))` with `ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC` on API 29+. Catch `IllegalStateException` (the background-start restriction) and continue in the background.
  - Manifest: add `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, and `<service android:name="androidx.work.impl.foreground.SystemForegroundService" android:foregroundServiceType="dataSync" tools:node="merge"/>`.
  - `runNow(anyNetwork = true)`: add `.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)` and implement `getForegroundInfo()` (required for expedited work below API 31).
  - On `CancellationException` after a stop, set `store.lastError` to a "stopped, will retry" message: add a `TimetableStore.markInterrupted()`.
- [ ] **Step 4: Verify.**
  - `:app:testDebugUnitTest` passes.
  - On an emulator, run `emu network speed gsm`, tap "Download now", and wait. `adb shell dumpsys activity services app.postauto` lists `SystemForegroundService`, and the import completes after more than 10 min without `WM-WorkerWrapper ... stopped` in logcat.
- [ ] **Step 5: Commit** `Timetable update: foreground data-sync for explicit and retried downloads`

### Task 11: Widget: no overnight polling, no duplicate loads, no crash from foreign ids

**Files:**
- Modify: `android/app/src/main/java/app/postauto/widget/WidgetUpdateWorker.kt:45-65`, `DeparturesWidget.kt:270-285`, `WidgetConfigActivity.kt:60-70`
- Test: `android/app/src/test/java/app/postauto/widget/WidgetModelTest.kt`

**Interfaces:**
- Produces: `internal fun shouldFetchLive(interactive: Boolean, lastFetchAgeMin: Long?): Boolean` in `WidgetModel.kt`. It returns true when `interactive`, or when nothing has been fetched for ≥ 60 min, so a glance at wake-up isn't hours stale.

- [ ] **Step 1: Write the failing test** `liveFetchSkippedWhileScreenOffUnlessHourOld`. It covers the truth table: `(true, null)`, `(true, 5)`, `(false, 5)`, `(false, 60)` and `(false, null)` must give `true, true, false, true, true`.
- [ ] **Step 2: Run** `:app:testDebugUnitTest`. Expected: FAIL.
- [ ] **Step 3: Implement.**
  - The periodic worker returns `success()` without network when `!shouldFetchLive(pm.isInteractive, …)`. The existing `WidgetTicker` already redraws on wake.
  - `refreshNow` uses `enqueueUniqueWork("widget-now-$id", ExistingWorkPolicy.KEEP, …)`.
  - `redrawAll` sets the loading flag for each widget it puts into `low` before calling `update()`, so `provideGlance` doesn't start a second refresh.
  - `WidgetConfigActivity`: `runCatching { manager.getGlanceIdBy(id) }.getOrElse { setResult(RESULT_CANCELED); finish(); return }`.
- [ ] **Step 4: Verify.**
  - Tests pass.
  - `adb shell am start -n app.postauto/.widget.WidgetConfigActivity --ei appWidgetId 99999` finishes without a crash (`adb logcat -b crash` stays empty).
  - Five taps on ↻ produce one EFA request in `adb logcat -s postauto`.
- [ ] **Step 5: Commit** `Widget: no live fetch while the screen is off, one refresh per tap, foreign ids rejected`

### Task 12: Release build hygiene

**Files:**
- Modify: `android/app/build.gradle.kts:48-55`, `android/app/src/main/java/app/postauto/ui/StationPicker.kt:150`, `android/app/src/main/java/app/postauto/PostautoApp.kt`, `android/app/src/main/java/app/postauto/data/AndroidReminderAlarms.kt:55-70`, `android/README.md` (Release signing paragraph)

- [ ] **Step 1: Signing.** Make the release `signingConfig` the release config only. When it's missing, register a `gradle.taskGraph.whenReady` check that fails any `assembleRelease`/`bundleRelease` task with `"keystore.properties missing: release builds must be signed with the release key"`. Debug builds are unaffected, and so is CI's `assembleRelease`: CI passes `-Ppostauto.allowUnsignedRelease=true`, which produces an unsigned APK instead.
  - **Verify:** `mv keystore.properties /tmp/claude…/ && ./gradlew :app:assembleRelease` fails with that message. `-Ppostauto.allowUnsignedRelease=true` succeeds, and `apksigner verify` reports the APK unsigned. Restore the file.
- [ ] **Step 2: Lint.** In `StationPicker.kt:150`, use `LocalLocale.current.platformLocale.language` read in the composable and passed down. Add `lint { warningsAsErrors = false; abortOnError = true; checkReleaseBuilds = true }` explicitly.
  - **Verify:** `./gradlew :app:lintRelease` reports 0 errors.
- [ ] **Step 3: Startup.**
  - Move reminder-channel creation into `PostautoApp.onCreate` via `AndroidReminderAlarms.ensureChannel(context)`, which `schedule` still calls (idempotent).
  - In debug builds only (`BuildConfig.DEBUG`; enable `buildConfig = true`), enable `StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectNetwork().penaltyLog()` and `VmPolicy.Builder().detectLeakedClosableObjects().detectLeakedSqlLiteObjects().penaltyLog()`.
  - Fix any violations logged during a cold start, opening a board, the details sheet and the settings screen. Commit the list of fixed ones; violations that can't be fixed are documented in a comment.
- [ ] **Step 4: R8 smoke test.**
  - `./gradlew :app:assembleRelease`. Then `app/build/outputs/mapping/release/missing_rules.txt` is absent or empty.
  - Install the release APK and check this list by hand:
    1. A live board.
    2. An offline board in airplane mode.
    3. A From→To board.
    4. The details sheet with bus position.
    5. Placing a widget and tapping ↻.
    6. A reminder for a bus 6 min out fires.
    7. Settings → Download now completes.
    8. Rotating and killing the process (`adb shell am kill app.postauto`) restores the last search.
- [ ] **Step 5: Commit** `Release: fail instead of debug-signing, lint clean, reminder channel at start, StrictMode in debug`

## Phase 5: `sta.py` HTTP API

### Task 13: Harden `serve` and the name harvester

**Files:**
- Modify: `sta.py:375-435`, `tools/harvest_names.py`
- Create: `tests/test_sta.py` (stdlib `unittest`; it builds a tiny SQLite via `sta`'s own import from an in-memory zip, the same shape as `TimetableStoreTest`'s feed)

**Interfaces:**
- Produces:
  - `RT_FEEDS = {"trip-updates", "vehicle-positions", "service-alerts"}`.
  - `Api.timeout = 10`.
  - `MAX_LIMIT = 200`.
  - `def clamp_limit(v: str | None, default: int) -> int`.
  - A per-thread connection: `Api.con` becomes a `threading.local()`-backed property that reopens when `os.stat(DB).st_ino` or `st_mtime_ns` changed.
  - `BoundedThreadingHTTPServer(ThreadingHTTPServer)` with a `threading.BoundedSemaphore(32)` acquired in `process_request` (a 503 is returned when it can't be acquired within 1 s).
  - `--offline-only` flag for `serve`, which disables the EFA name fallback.

- [ ] **Step 1: Write failing tests** in `tests/test_sta.py`. Start `serve` in a thread on port 0 against the tiny DB and patch `sta.http_json` to record URLs. Cases:
  - `test_realtime_rejects_unknown_feed`: `GET /realtime/..%2F..%2Fdataset%2Fsta-time-tables%2Fraw` → 404, and `http_json` is not called.
  - `test_realtime_known_feed_passes`: `/realtime/service-alerts` → 200.
  - `test_limit_clamped`: `/departures?stop=…&limit=-1` returns ≤ default rows, and `limit=100000` returns ≤ 200 rows.
  - `test_server_sees_updated_db`: replace the DB file via `os.replace` with one whose meta `imported_at` differs. `GET /` shows the new value.
  - `test_502_body_is_generic`: `http_json` raises `RuntimeError("secret path /home/x")`. The body is `{"error": "upstream unavailable"}`.
  - `test_idle_connection_closed`: open a socket, send nothing, and wait 11 s. The server closed it (`recv` returns `b""`). Mark this `@unittest.skipUnless(os.environ.get("SLOW"))`.
- [ ] **Step 2: Run** `cd /home/ben/repo/postauto && python3 -m unittest discover -s tests -v`. Expected: FAIL.
- [ ] **Step 3: Implement** per Interfaces.
  - Log exception details to stderr with `traceback.print_exc()`, and swallow `BrokenPipeError`/`ConnectionResetError` on write.
  - `harvest_names.py`: write to `stations.tsv.tmp`, and `os.replace` only when ≥ 90% of rows that had a German name before still have one. Otherwise exit 1 with a message.
- [ ] **Step 4: Run** the tests and `python3 -m py_compile sta.py tools/harvest_names.py`. Expected: PASS.
- [ ] **Step 5: Update** `README.md`: realtime endpoint list (only the three feeds), `--offline-only`, and the cron line using `$HOME/repo/postauto/sta.py`. **Commit** `sta.py serve: feed allowlist, fresh DB after update, timeouts, bounded threads and limits`

## Phase 6: CI and repository

### Task 14: CI gate and license

**Files:**
- Create: `.github/workflows/ci.yml`, `LICENSE`

- [ ] **Step 1: Ask the user which license to use** (MIT, Apache-2.0 or GPL-3.0 are common choices for an app like this). Do not choose one yourself.
- [ ] **Step 2: Write `ci.yml`.**
  - Trigger on push and pull_request, on `ubuntu-latest`.
  - `actions/setup-java` (temurin, the JDK version from `android/gradle/gradle-daemon-jvm.properties` or `build.gradle.kts` toolchain; check which one the build uses) and `gradle/actions/setup-gradle`.
  - Steps, in `android/`:
    - `./gradlew :shared:jvmTest :app:testDebugUnitTest :app:lintRelease`
    - `./gradlew -p buildSrc test`
    - `./gradlew :app:assembleRelease -Ppostauto.allowUnsignedRelease=true`
  - Plus `python3 -m py_compile sta.py tools/harvest_names.py && python3 -m unittest discover -s tests`.
  - Upload lint and test reports with `actions/upload-artifact` on failure.
  - The live smoke tests stay skipped (they're already opt-in).
- [ ] **Step 3: Verify locally** with the same commands. Expected: all green. If the user wants a GitHub remote, push and check the run with `gh run watch`. Otherwise leave the workflow committed for later.
- [ ] **Step 4: Commit** `CI: tests, lint and release build on every push; LICENSE`

## Phase 7: Done-check

- [ ] Run the full exit-criteria list at the top of this plan and paste the outputs (test counts, lint summary, `missing_rules.txt` state, smoke checklist) into the final merge commit message.
- [ ] Update `android/README.md`:
  - The new foreground download notification.
  - That release builds require `keystore.properties`.
  - That the widget pauses while the screen is off.

## Phase 8 (deferred): only if you decide to publish to Play / App Store

The current specs list store publishing as a non-goal, so these are **not** part of this branch. Each one is a known blocker:

- **Play exact alarms.** Replace `USE_EXACT_ALARM` with `SCHEDULE_EXACT_ALARM` (no `maxSdkVersion`).
  - Add an in-app prompt to `ACTION_REQUEST_SCHEDULE_EXACT_ALARM`.
  - Handle `ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED` → `rescheduleAll()`.
  - The inexact fallback already exists (`AndroidReminderAlarms.kt:51`).
- **Play Data safety form:** location is used on-device only and never collected. No crash reporter until one is added (then ACRA, self-hosted, and declare it).
- **iOS:**
  - `PrivacyInfo.xcprivacy`: UserDefaults `CA92.1`, FileTimestamp `C617.1`, `NSPrivacyTracking=false`.
  - `Assets.xcassets/AppIcon` (1024 px).
  - `ITSAppUsesNonExemptEncryption=NO`.
  - `beginBackgroundTask` around the timetable download.
- Crash reporting, and a staged rollout through the Play internal track.
