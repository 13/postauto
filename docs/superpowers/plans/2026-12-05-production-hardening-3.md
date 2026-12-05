# Production Hardening, Round 3: Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Fix the verified integrity, battery, stability and release-process defects that the 2026-12-05 audit found in the ~25k lines added since round 2 (`6e11a66`). Also make CI actually run: it has never run successfully.

**Architecture:** No new subsystems and no new dependencies. Every task hardens one existing unit: first a failing test, then the smallest change that makes it pass. Round 1's audit table (A1–E5) and round 2's (D1–G3) are still in force. The audit re-checked both, and nothing has regressed.

**Tech Stack:** Kotlin Multiplatform 2.4.21, AGP 9.5.3, ktor 3.6.2 (MockEngine in tests), androidx.sqlite 2.7.1, okio 3.18.2, kotlinx-coroutines 1.11.0, JUnit 6, WorkManager 2.12.0, Glance 1.2.0, MapLibre Android 13.8.0, SwiftUI/WidgetKit/ActivityKit/BGTaskScheduler. Python ≥3.9 stdlib (`sta.py`, unchanged in this round).

**Spec:** There is no design spec. The audit table below is the requirement list. Non-goals from `docs/superpowers/specs/2026-12-01-*.md` and `2026-12-02-realtime-design.md` still apply.

## What "production ready" means here (exit criteria)

No plan can *guarantee* enterprise reliability. What it can do is make every known failure class tested, gated by CI, and checked before each release. The branch is done when all of these hold:

1. Every finding below has a test that failed before the fix and passes after it. The exceptions are rows marked *manual* or *measure*, and each of those has a named check in its task.
2. **GitHub Actions is enabled, and the `python`, `build` and `macos` jobs are green on the merge commit** (`gh run list --commit <sha>` shows `success` for all three). Before this round, CI had never run.
3. `./gradlew :shared:jvmTest :app:testDebugUnitTest :app:lintRelease :app:assembleRelease` is green locally, and the new `noSelfUpdate` bundle step (Task 12) is green too.
4. `tools/release.sh` (Task 12) refuses to release from a dirty tree, from a commit without green CI, or with a non-increasing `versionCode`.
5. The round-1 manual smoke checklist passes on the minified release APK, together with the manual checks in Tasks 6, 7 and 11.

**Baseline at `10ee668`:** 670 JVM tests (0 failed, 3 skipped), 31 Python tests OK, `lintRelease` green. GitHub Actions is disabled (`gh api repos/{owner}/{repo}/actions/permissions` → `"enabled":false`), and the last two pushes ended in `startup_failure`.

**Urgency:** Task 1 touches the yearly timetable change. Today's feed ends 2026-12-12, and STA publishes the next one any day now. Task 1 goes first. After it lands, a 0.5.6 release would be worth doing ahead of the rest. That release still needs the user's explicit "Go" (see the memory rule *Release only on explicit Go*).

## Audit findings (source of the tasks)

Severity: C = crash or data loss, H = high, M = medium, L = low. V = verified by reading the full code path (and reproduced where marked "repro"). S = suspected.

| # | Sev | Where | Defect | Task |
|---|---|---|---|---|
| DAT1 | H·V | `TimetableStore.kt:199-200,247` | A pending format upgrade (`needsShapes`/`needsRealtimeIds`/`needsTripAccess`) makes `isStale()` always true and skips `unchangedOnServer()`, which is the only check for the remembered rejected size. Every user upgrading from ≤0.5.3 has `needsShapes`. A rejected 155 MB feed is then downloaded again on every Android cold start on Wi-Fi, every daily job, and every iOS foreground (on any network). Each automatic shrink rejection also counts toward `KEY_SHRINK_REJECTS`, so the third *automatic* run accepts a feed less than half the size. That can replace a timetable valid until 2027-12 with one that ends 2026-12-12. (This also covers the battery auditor's BAT3.) | 1 |
| DAT4 | L·V | `TimetableStore.kt:204-206` | A clock that was fast when the timetable was imported leaves a future `imported_at`/`checked_at`. `between(last, now)` is then negative, so `isStale()` stays false until the timetable expires, and the daily "ends soon" check is skipped. | 1 |
| REL1 | H·V | repo setting, `.github/workflows/ci.yml` | Actions is disabled on the repo. No commit or release since round 2 (0.5.0–0.5.5) has been through CI, and the Swift app has never been compiled anywhere. | 2 |
| DAT5 | L·V | `Shapes.kt:369-371` | `shape_pt_lat="NaN"` throws `IllegalArgumentException` from `roundToInt()`. That is not a `FeedRejected`, so the feed is retried and downloaded again. `"Infinity"` and integer-only values of 9+ digits wrap silently and draw a spike on the map. | 3 |
| DAT6 | L·V | `Shapes.kt:221-224,247,294` | A `shapes.txt` that is valid GTFS but not grouped by `shape_id` produces runs of 1 point each. They hit `m < 2 → return`, so every shape is lost; longer interleaved runs make the import quadratic. | 3 |
| DAT2 | H·V | `LineFilter.kt:14-23` | The filter key is line + *displayed* destination. Live departures (EFA, `"Bahnhof Untermais"`) and offline ones (index name, `"Meran, Bahnhof Meran Untermais"`) do not match. A filtered favourite or widget therefore goes empty whenever the board falls back to the timetable, which happens exactly when the user is offline. | 4 |
| DAT3 | L·V | `Repository.kt:190`, `OfflineTimetable.kt:108` | `covers()` checks the calendar date of the query, not the service day. A `24:05:00` trip on the last feed day is reported as `OutOfRange` at 00:00 on the following day. | 5 |
| BAT1 | H·V (measured) | `GtfsRt.kt:87-95`, `Repository.kt:588,785` | The open ride map downloads the full vehicle feed (≈139 KB) every 10 s and trip-updates (≈638 KB) every 60 s. That is ≈86 MB/h on mobile data. The feeds change about every 30 s, and the server answers `If-None-Match` with `304` and 0 bytes (verified 2026-12-05), but the client never sends that header. | 6 |
| BAT6 | L·S | `Repository.kt:385` | At 638 KB, trip-updates no longer fits the 5 s deadline below ≈1 Mbit/s. The result is cut off, cached as a failure and retried every 60 s. | 6 |
| BAT8 | L·V | `Disruptions.kt:76-80` | The hourly job fetches the alerts feed (≈119 KB) before checking favourites. With no matchable favourite that is 24 wake-ups and ≈2.9 MB/day for nothing. | 6 |
| BAT2 / STB1 | M·V | `DetailsSheet.kt:142`, `MainViewModel.kt:1008-1024` | Rotating, a theme or language change, or resizing with the map open recreates the Activity. `showMap` (`remember`) becomes false, but `vm.mapOpen` stays true, so map-rate polling (≈86 MB/h) continues with no map on screen until the sheet closes. | 7 |
| BAT7 | L·V | `MainViewModel.kt:911-912,930-963` | The details sheet polls vehicles every 30 s for any ride "planned today", even 3 h ahead or long finished (≈16 MB/h). `vehicleOn` cannot match outside [−30 min, +40 min] anyway. | 7 |
| BAT5 / PERF1 / PERF2 | M·V | `DetailsSheet.kt:144-150`, `RideMap.kt:161-170`, `RidePath.kt:91-106`, `RideMapDialog.kt:377-433` | `rideMap(d, tick)` rebuilds all static geometry (paths, `PathMeasure`s, stop placement O(stops×path)) on the main thread every second. Each moved marker restarts a 1 s glide that calls `setGeoJson` on *both* sources every frame. The map renders at ≈60 fps for as long as it is open. | 8 *(measure)* |
| STB2 | M·S | `DeparturesWidget.kt:253-281` | Each line-chip tap or favourite change starts an unserialised `refreshAutomatic`. An older result that finishes last is stored under a stale key, `data()` rejects it, and the widget stays blank until the 15-min worker. | 9 |
| STB3 | L·S | `Repository.kt:135-142` | `ensureLanguage()` rebuilding the index can throw (SQL or asset I/O) into the picker's `LaunchedEffect`, the widget config, or `setStopNames`, none of which have a handler, so the app crashes. | 10 |
| STB4 | L·S | `ShareCard.kt:296-301,344-346,430-432` | `canShareBoard` is true when the only shown connections have no planned time. `shareConnections()` drops them all, and `cons.first()` crashes on tap. | 10 |
| STB5 | L·V/S | `OfflineMapCard.kt:66-72,118-121,151-155` | `catch (e: Exception)` swallows `CancellationException` (breaks the global constraint). `scope.launch { OfflineMaps.delete/cancelPending }` has no catch, and it runs in the composition scope, so leaving Settings in the middle of a delete aborts the cleanup. | 10 |
| SEC1 | M·S | `OfflineMaps.kt:110-150,290-300`, `OfflineMapWorker.kt:57-60` | No free-space check before the ≈110 MB map download (≈2× during an update). With 80 MB free, internal storage fills to 0, the watchdog reports `SERVER`, and the download is retried 5×. | 11 |
| IOS2 / BAT4 | M·V | `IosApp.kt:62-93,221-236` | iOS ignores `wifiOnly` and has no metered or Low Data Mode check. The automatic 155 MB update runs on cellular at launch and on resume, possibly inside a BG-refresh launch. | 12a |
| IOS1 | M·S | `DisruptionRefresh.swift:41-45` | `expirationHandler` only cancels the Swift `Task`, and Kotlin/Native suspend functions ignore that. `setTaskCompleted` comes late, so iOS kills the app and reduces future refresh budget. | 12a *(manual)* |
| IOS3 | L·V | `HomeWidgets.swift:173-232` | A Live Activity only ends while the app process is alive. If the app is never reopened, "Departed" stays on the lock screen for up to 8–12 h. | 12a *(manual)* |
| REL2 | M·V | release commits, `app/build.gradle.kts:50-51`, `iosApp/project.yml:11-12` | Releases are hand-edited version fallbacks plus a local build, uploaded about 1 min after the commit. Nothing checks for a clean tree, green CI, versionCode > previous, or tag == versionName == MARKETING_VERSION. A forgotten versionCode makes every client download 21 MB daily and fail with `NOT_NEWER`. | 12b |
| REL3 | M·V | `ci.yml:56-62` | CI builds only the selfUpdate APK. The shipped `noSelfUpdate` AAB, its manifest, and the connected tests (framework SQLite driver) never run. | 12b |

**Deliberately not fixed (decided, with reasons):**
- **SEC2 (MapLibre requires Vulkan): false positive.** The merged release manifest has `android.hardware.vulkan.version` with `required="false"`, checked 2026-12-05.
- **GTFS-RT as protobuf (≈5× smaller than JSON):** this needs a protobuf decoder, which means a new dependency or a hand-written wire parser. ETag/304 (Task 6) already removes ≈2/3 of the map traffic. Revisit if the measurement after Task 6 is still above 25 MB/h.
- **PERF3 baseline profile:** it is an optimisation, not a defect, and it needs the `androidx.baselineprofile` plugin plus a macrobenchmark module (new dependencies). It is a candidate for a separate plan.
- **Security:** the updater (full signer-set check, downgrade, SHA256SUMS, private cache dir, explicit mutable PendingIntent), FileProvider, backup rules, exported components, log scrubbing and iOS entitlements were all re-audited and found clean. No task is needed.

## Global Constraints

- Catch `CancellationException` and rethrow it before any `catch (e: Exception)`. Never use bare `runCatching` in suspend code. Use `quietly(...)` in `MainViewModel` where it fits.
- `FeedRejected` means the feed itself is bad: its size is remembered and the feed is not downloaded again automatically. `IOException` means a local or transient failure and is retried. Keep that split. An invalid value in a feed row (NaN, overflow) is skipped or rejected, and it never throws anything else.
- Only a `force = true` (user) update may count toward `KEY_SHRINK_REJECTS`, as the `shouldRetry` doc already says.
- No new dependencies. Tests use the existing ktor `MockEngine`, the fake repository/timetable helpers in `jvmTest`, and Compose `StateRestorationTester` (already on the androidTest classpath via `ui-test-junit4`).
- `sta.py` is not touched in this round.
- One commit per task, message style `Area: what changed`. Finish the branch by merging locally to `main`, verifying, and deleting the branch (memory rule *Finish branches by merging locally*). Release only on the user's explicit "Go".

## Review Focus

The inputs most likely to bite a user that no audit row names. Each one gets its test in the owning task:

1. **A feed that is valid but odd during a format upgrade:** an old DB plus a feed of the *same size* as the installed one. That must stay a HEAD-only no-op only when no format upgrade is pending. With `needsShapes` set it must download once. → Task 1 Step 1, `formatUpgradeDownloadsOnceWhenFeedUnchanged`.
2. **A server that drops the ETag or sends 200 with a different ETag** after a 304 must replace the cached feed. A stale feed must never stick. → Task 6 Step 1, `newEtagReplacesCachedFeed`.
3. **A favourite filter whose destination text now matches *two* offline destinations** (e.g. "Bozen" vs "Bozen, Bahnhof" and "Bozen, Waltherplatz") must not widen the filter to the whole line. → Task 4 Step 1, `fallbackMatchIsTokenSubsetNotPrefix`.
4. **Rapid chip taps on a widgeted favourite** (A, B, A within 1 s): the final widget state must equal the last selection. → Task 9 Step 1.
5. **iOS on Wi-Fi with Low Data Mode on** counts as constrained: no automatic 155 MB download. → Task 12a Step 1, `constrainedPathSkipsAutoUpdate`.

---

### Task 1: A format upgrade never re-downloads a rejected feed, and never auto-accepts a shrink (DAT1, DAT4)

**Files:**
- Modify: `android/shared/src/commonMain/kotlin/app/postauto/data/TimetableStore.kt:199-206` (`isStale`), `:247` (`update` guard), `:222-230` (`unchangedOnServer`), the `catch` block that increments `KEY_SHRINK_REJECTS`
- Test: `android/shared/src/jvmTest/kotlin/app/postauto/data/TimetableStoreTest.kt`

**Interfaces:**
- Produces: `private suspend fun unchangedOnServer(url: String, formatUpgrade: Boolean): Boolean`. With `formatUpgrade = true` it returns true only for the remembered *rejected* size and ignores the "same size as current" shortcut.

- [ ] **Step 1: Write the failing tests** in `TimetableStoreTest`, using the existing `requests`, `meta(...)`, `storeWithBigHistory()` and `store()` helpers:
  - `formatUpgradeDoesNotRedownloadRejectedFeed`: `val s = storeWithBigHistory()`; `assertThrows<FeedRejected> { s.update(force = true) }`. Then use `meta` to delete the shapes marker (`DELETE FROM meta WHERE key='shapes'` via `openSql`), reopen with `store().also { it.open() }`, and run `requests.clear(); repeat(3) { runCatching { s2.update(force = false) } }`. Assert `requests.count { it == HttpMethod.Get } == 0`, `s2.lines() == listOf("221")` (old DB kept), and `s2.lastError.value` either null or contains `"shrank"`.
  - `automaticUpdatesNeverCountShrinkRejects`: `storeWithBigHistory()`; three `runCatching { update(force = false) }` calls with `isStale` forced by `meta("imported_at" to "<now − 7 days>")`. Assert `lines() == listOf("221")` after all three (today the third one accepts).
  - `formatUpgradeDownloadsOnceWhenFeedUnchanged` (Review Focus 1): good feed imported, shapes marker deleted, same feed served. `update(force = false)` → exactly 1 GET, and `needsShapes == false` afterwards.
  - `futureImportTimeIsStale` (DAT4): `store().update(force = true)`, `meta("imported_at" to "<now + 400 days, same format as written by the importer>")`, reopen → `assertTrue(s.isStale())`.
- [ ] **Step 2: Run them and confirm they fail.** `./gradlew :shared:jvmTest --tests '*TimetableStoreTest*'` → the first, second and fourth tests FAIL. The third may already pass; keep it as a guard.
- [ ] **Step 3: Implement.** In `update`, replace the `!needs*` guard with `if (!force && unchangedOnServer(url, formatUpgrade = needsRealtimeIds || needsTripAccess || needsShapes))`. In the `catch` block, increment `KEY_SHRINK_REJECTS` only when `force` (still record `KEY_REJECTED_SIZE` and `KEY_SHRINK_SIZE` in both cases). In `isStale`, `if (last > now) return true` before the age check.
- [ ] **Step 4: Run** `./gradlew :shared:jvmTest` → all PASS.
- [ ] **Step 5: Commit** `Timetable: format upgrade honours rejected feed; only user retries count toward shrink acceptance; future import time is stale`

### Task 2: CI actually runs (REL1)

**Files:**
- Modify: `.github/workflows/ci.yml` (only what the first real run requires), and whatever source files the first runs show to be broken (expected: Swift compile errors, because the Swift app has never been built)
- No new tests: the CI jobs *are* the test.

- [ ] **Step 1: Ask the user** before changing repo settings, because it is outward-facing. Then run `gh api -X PUT repos/{owner}/{repo}/actions/permissions -F enabled=true -f allowed_actions=all`.
- [ ] **Step 2: Diagnose the old `startup_failure`.** `gh run view 47039945831` shows the reason (likely the disabled setting, or a SHA pin of an action that is not allowed). Fix `ci.yml` if needed.
- [ ] **Step 3: Push the branch** and run `gh run watch`. Fix each failure at its root, with one commit per root cause (`CI: …` or `iOS: …`). Scope rule: a failure that needs more than a compile or test fix becomes a new row in this plan's table, not a quick hack.
- [ ] **Step 4: Verify.** `gh run list --branch <branch> -L 1` → `success` for `python`, `build` and `macos`.
- [ ] **Step 5: Ask the user** whether to add branch protection on `main` requiring those three checks: `gh api -X PUT repos/{owner}/{repo}/branches/main/protection …`. Do not apply it without a yes.

### Task 3: Shapes import skips bad points and handles interleaved files (DAT5, DAT6)

**Files:**
- Modify: `android/shared/src/commonMain/kotlin/app/postauto/core/Shapes.kt:221-299` (`ShapeCollector.read` run handling), `:355-372` (coordinate parser)
- Test: `android/shared/src/jvmTest/kotlin/app/postauto/core/ShapesTest.kt`

- [ ] **Step 1: Write the failing tests:**
  - `nanPointIsSkipped`: `ShapeCollector(setOf("s"))` reads the header plus `s,NaN,11.1,1`, `s,46.0,11.0,2`, `s,46.1,11.1,3`. Expect no exception, and `ShapeCodec.decode(c.geometries[c.shapeIndex["s"]!!]).size == 2`.
  - `infiniteAndOverflowingPointsAreSkipped`: the rows `Infinity` and `123456789` (as lat) are skipped the same way, and every decoded lat is in `-90.0..90.0`.
  - `interleavedShapesAreKept`: `s1,46.0,11.0,1 / s2,46.2,11.2,1 / s1,46.01,11.0,2 / s2,46.21,11.2,2` → `shapeIndex.keys == setOf("s1","s2")`, and each decodes to 2 points.
- [ ] **Step 2: Run** `./gradlew :shared:jvmTest --tests '*ShapesTest*'` → FAIL (an exception or an empty index).
- [ ] **Step 3: Implement.** The coordinate parser returns null unless the value is finite and `abs(v) <= 180.0`, and it range-checks `v` before `.toInt()`. When a run starts for an id already in `shapeIndex` or already in the pending set, keep the raw points of short runs per id in a `HashMap<String, MutableList<…>>` and simplify each pending id once at end of file. Grouped files (the real feed) keep today's one-pass path, so memory stays flat.
- [ ] **Step 4: Run** `./gradlew :shared:jvmTest` → PASS. Also run `GtfsIntegrationTest`, which re-imports the fixtures, to confirm unchanged output.
- [ ] **Step 5: Commit** `Shapes: skip non-finite or out-of-range points; keep shapes from interleaved files`

### Task 4: A line filter set on a live board also matches the offline board (DAT2)

**Files:**
- Modify: `android/shared/src/commonMain/kotlin/app/postauto/presentation/LineFilter.kt` (`filterDepartures`)
- Test: `android/shared/src/commonTest/kotlin/app/postauto/presentation/LineFilterTest.kt`

**Interfaces:**
- Consumes: `fold(s: String): String` from `core/Text.kt`.
- Produces: `fun destinationMatches(stored: String, shown: String): Boolean`, internal to `LineFilter.kt`. It returns true when the folded word sets of the two strings are in a subset relation in either direction and the smaller set is non-empty.

- [ ] **Step 1: Write the failing tests:**
  - `liveFilterKeyMatchesOfflineDeparture`: `filterDepartures(listOf(dep(line="201", destination="Meran, Bahnhof Meran Untermais")), setOf(lineKey("201","Bahnhof Untermais"))).size == 1`.
  - `offlineFilterKeyMatchesLiveDeparture`: the reverse direction, which also gives size 1.
  - `fallbackMatchIsTokenSubsetNotPrefix` (Review Focus 3): key `lineKey("10A","Bozen, Bahnhof")`; departures with destinations `"Bozen, Waltherplatz"` and `"Bahnhof Bozen"`. Only the second matches.
  - `otherLineSameDestinationNotMatched`: key `201|Bahnhof Untermais` with a departure of line `211` to the same destination gives size 0.
  - The existing exact-match tests stay unchanged.
- [ ] **Step 2: Run** `./gradlew :shared:jvmTest --tests '*LineFilterTest*'` → the first two and the third FAIL.
- [ ] **Step 3: Implement.** A departure passes if its exact key is in `lines`, or if some key in `lines` has the same `lineOfKey` and `destinationMatches(storedDest, d.destination)`. Words come from `fold()`, split on non-letters and non-digits. `lineChips` is unchanged: a stored chip with no exact row still shows as selected.
- [ ] **Step 4: Run** `./gradlew :shared:jvmTest :app:testDebugUnitTest` → PASS. `WidgetModelTest` uses the same function.
- [ ] **Step 5: Commit** `Line filter: a direction chosen on the live board also matches the offline board`

### Task 5: The night after the last feed day is still covered (DAT3)

**Files:**
- Modify: `android/shared/src/commonMain/kotlin/app/postauto/core/OfflineTimetable.kt:108` (`covers`), `android/shared/src/commonMain/kotlin/app/postauto/data/Repository.kt:190`
- Test: `android/shared/src/jvmTest/kotlin/app/postauto/data/RealtimeRepositoryTest.kt`

**Interfaces:**
- Produces: `fun covers(t: LocalDateTime): Boolean` in `OfflineTimetable`. It is true when `t.date` is in range, or when `t.date == validTo + 1 day` and the time of day in seconds is below `maxGtfsSeconds − 86_400` (read once from `MAX(departure_time)` at open). The old `covers(date)` stays for date-only callers.

- [ ] **Step 1: Write the failing test** `offlineBoardAfterMidnightOfLastDay`: a calendar ending `20261212` and a trip departing `24:05:00` at stop A. `offlineDepartures(A, LocalDateTime(2026,12,13,0,0)).items.map { it.planned } == listOf(LocalDateTime(2026,12,13,0,5))`. Add `offlineBoardLaterThatDayIsOutOfRange`: at `2026-12-13T08:00` it throws `NoDataException.OutOfRange`.
- [ ] **Step 2: Run it and confirm it FAILS.**
- [ ] **Step 3: Implement** the signature above, and call `tt.covers(t)` in `Repository.kt:190`.
- [ ] **Step 4: Run** `./gradlew :shared:jvmTest` → PASS.
- [ ] **Step 5: Commit** `Offline board: buses after midnight of the timetable's last day still show`

### Task 6: GTFS-RT is fetched conditionally; slow links finish; alerts only when needed (BAT1, BAT6, BAT8)

**Files:**
- Modify: `android/shared/src/commonMain/kotlin/app/postauto/core/GtfsRt.kt:76-96` (`RealtimeClient`), `android/shared/src/commonMain/kotlin/app/postauto/data/Repository.kt:385` (`TRIP_UPDATES_DEADLINE_MS`), `android/shared/src/commonMain/kotlin/app/postauto/data/Disruptions.kt:76-80`
- Create: `android/shared/src/jvmTest/kotlin/app/postauto/core/RealtimeClientTest.kt`
- Test: `android/shared/src/jvmTest/kotlin/app/postauto/data/DisruptionsTest.kt`

**Interfaces:**
- Produces: `RealtimeClient` keeps `private val cache = HashMap<String, Pair<String /*etag*/, Any /*parsed Feed or raw String*/>>()` guarded by a `Mutex`. The public signatures `vehicles()`, `tripUpdates()` and `alertsRaw()` are unchanged. On `304` it returns the cached parsed value; on `200` with an `ETag` header it replaces the entry; on `200` without one it clears the entry.

- [ ] **Step 1: Write the failing tests** (MockEngine; the engine records request headers):
  - `RealtimeClientTest.secondFetchSendsIfNoneMatchAndReusesFeedOn304`: the 1st response is 200 with `ETag: W/"a"` and the `vehicle-positions.json` fixture; the 2nd is 304. Assert the 2nd request carries `If-None-Match: W/"a"` and that `vehicles().items` is equal to the first result.
  - `RealtimeClientTest.newEtagReplacesCachedFeed` (Review Focus 2): 200/`"a"`, then 200/`"b"` with a different body, then 304. The 3rd result equals the 2nd body.
  - `RealtimeClientTest.notModifiedWithoutCacheIsAnError`: a 304 on the first call throws `IOException`.
  - `DisruptionsTest.checkWithoutMatchableFavoritesDoesNotFetch`: alerts on, only address favourites; after `check()` the fake client's `alertsRaw` count is 0.
- [ ] **Step 2: Run** `./gradlew :shared:jvmTest --tests '*RealtimeClientTest*' --tests '*DisruptionsTest*'` → FAIL.
- [ ] **Step 3: Implement** the conditional GET above. In `Disruptions.check`, return before the fetch when no favourite has a station id. Raise `TRIP_UPDATES_DEADLINE_MS` to `12_000L` (638 KB at 0.5 Mbit/s ≈ 10 s). The 304 path makes repeat fetches cheap, so the longer deadline costs nothing in the common case.
- [ ] **Step 4: Run** `./gradlew :shared:jvmTest` → PASS.
- [ ] **Step 5: Measure manually.** Debug build, ride map open for 5 min on a live ride, then `adb shell dumpsys netstats detail | grep -A3 app.postauto` (or Android Studio Network Inspector). Expect ≤ 30 MB/h extrapolated (was ≈86). Record the number in the commit message.
- [ ] **Step 6: Commit** `Realtime: conditional GET with ETag (304 reuses feed); longer trip-updates deadline; no alert fetch without favourites`

### Task 7: Polling follows what is on screen and when the bus can be seen (BAT2/STB1, BAT7)

**Files:**
- Modify: `android/app/src/main/java/app/postauto/ui/DetailsSheet.kt:142-174`, `android/shared/src/commonMain/kotlin/app/postauto/presentation/MainViewModel.kt:905-965,1008-1024`
- Test: `android/shared/src/jvmTest/kotlin/app/postauto/presentation/RealtimeViewModelTest.kt`; create `android/app/src/androidTest/java/app/postauto/ui/DetailsSheetMapTest.kt`

**Interfaces:**
- Produces: `internal fun pollWindow(d: Details): OpenEndRange<LocalDateTime>?` in `MainViewModel.kt`. It returns `[first planned departure − 30 min, last planned arrival + 40 min)`, or null when there are no times. These are the same bounds as `Realtime.kt:36-37`; reuse those constants and do not copy the numbers.

- [ ] **Step 1: Write the failing tests:**
  - `RealtimeViewModelTest.detailsForRideThreeHoursAheadDoesNotPoll`: open details for a ride departing now + 3 h and advance 5 virtual minutes → the fake repo's `vehicleFor` count is 0. Then advance to departure − 29 min → count ≥ 1.
  - `RealtimeViewModelTest.finishedRideStopsPolling`: last arrival was now − 41 min → count 0.
  - `DetailsSheetMapTest.recreationWithMapOpenStopsMapPolling` (androidTest, `StateRestorationTester`): show the sheet, tap Map, `emulateSavedInstanceStateRestore()` → the map dialog is shown again *and* `onMapOpened` was called again, or it is not shown and `onMapClosed` was called. Either way, the fake VM's `mapOpen` equals whether the dialog is visible.
- [ ] **Step 2: Run** the JVM tests → FAIL. Then run `./gradlew :app:connectedDebugAndroidTest --tests '*DetailsSheetMapTest*'` on an emulator → FAIL.
- [ ] **Step 3: Implement.** Make `showMap` a `rememberSaveable`, and add `DisposableEffect(showMap) { if (showMap) onMapOpened(); onDispose { if (showMap) onMapClosed() } }` as the single source of open/close calls; remove the inline calls at lines 153 and 174. The details poll loop waits until `pollWindow` opens (`delay` until start) and ends when it closes.
- [ ] **Step 4: Run** both tests → PASS. Then `./gradlew :shared:jvmTest :app:testDebugUnitTest` → PASS.
- [ ] **Step 5: Commit** `Details: map polling follows the dialog across recreation; vehicle polling only around the ride`

### Task 8: The ride map recomputes only what moves (BAT5, PERF1, PERF2), measured first

**Files:**
- Modify: `android/shared/src/commonMain/kotlin/app/postauto/presentation/RideMap.kt:161-170`, `RidePath.kt:91-106` (`place`), `android/app/src/main/java/app/postauto/ui/DetailsSheet.kt:144-150`, `android/app/src/main/java/app/postauto/ui/RideMapDialog.kt:377-433`
- Test: `android/shared/src/commonTest/kotlin/app/postauto/presentation/RideMapTest.kt`

**Interfaces:**
- Produces: `data class RideGeometry(val lines: …, val stops: …, val measures: …)` and `fun rideGeometry(d: Details): RideGeometry`. Split `rideMap(d, now)` into `rideMap(g: RideGeometry, d: Details, now: LocalDateTime)`, keeping the old signature as a wrapper so existing tests stay valid. Use the existing return type's field types for `lines` and `stops`.

- [ ] **Step 1: Measure the baseline.** Debug build on a mid-range device or emulator, ride map open on a live ride with a moving bus: `adb shell dumpsys gfxinfo app.postauto reset`, wait 10 s, then `dumpsys gfxinfo app.postauto`. Write down the total frames (the audit predicts ≈600). Also add a JVM timing loop in a throwaway test: 1000× `rideMap(d, now)` with the `trip_meran_walk.json` and `stopseq_meran_1.json` fixtures plus a 3000-point path. Note the ms per call. **If frames ≤ 60 and the call takes < 2 ms, stop here and record "not needed" in the table.**
- [ ] **Step 2: Write the failing test** `RideMapTest.splitGeometryEqualsFullRebuild`: for 3 fixture rides at 5 times each, `rideMap(rideGeometry(d), d, t) == rideMap(d, t)`. It fails to compile until the API exists.
- [ ] **Step 3: Implement.**
  - `DetailsSheet` computes `val geometry = remember(d.legs, d.paths, d.runs) { rideGeometry(d) }` off the main thread (`produceState` on `Dispatchers.Default`). Only `rideMap(geometry, d, tick)` runs per tick.
  - `place()` keeps a running minimum instead of building a candidate list.
  - `RideMapDialog` sets the OTHERS source only when its markers changed, and glides only markers whose point changed, capped at 30 fps via `withFrameNanos` skipping.
- [ ] **Step 4: Run** `./gradlew :shared:jvmTest` → PASS. Repeat the Step 1 measurement and expect ≤ 60 frames per 10 s with one moving bus. Record both numbers in the commit message, and delete the throwaway timing test.
- [ ] **Step 5: Commit** `Ride map: static geometry computed once; only moved markers glide (frames/10 s: X → Y)`

### Task 9: Widget refreshes are serialised and never store a stale filter (STB2)

**Files:**
- Modify: `android/app/src/main/java/app/postauto/widget/DeparturesWidget.kt:138,253-281`
- Test: `android/app/src/test/java/app/postauto/widget/WidgetModelTest.kt`, or create `DeparturesWidgetRefreshTest.kt` beside it if `refresh` needs a fake repo seam

**Interfaces:**
- Produces: `private val refreshMutex = Mutex()` in the widget companion. Every `refresh(...)` runs inside `refreshMutex.withLock`. `setResult(p, data)` writes only if `data.targetKey == resolve(p).key`; otherwise it keeps the old data and clears loading.

- [ ] **Step 1: Write the failing test** `staleRefreshDoesNotOverwriteNewerFilter`: the fake repo delays filter A's load by 2 s and returns A+B immediately. Start refresh(A), then refresh(A+B). After both, `WidgetState.data(p, resolve(p))` is non-null and its key is the A+B key. Add `rapidChipTapsEndOnLastSelection` (Review Focus 4): refreshes A, B, A → the final key is A.
- [ ] **Step 2: Run** `./gradlew :app:testDebugUnitTest --tests '*Widget*'` → FAIL.
- [ ] **Step 3: Implement** the Interfaces block.
- [ ] **Step 4: Run** `./gradlew :app:testDebugUnitTest` → PASS.
- [ ] **Step 5: Commit** `Widget: refreshes run one at a time; a result for an old filter never replaces the current one`

### Task 10: Three crash paths closed (STB3, STB4, STB5)

**Files:**
- Modify: `android/shared/src/commonMain/kotlin/app/postauto/data/Repository.kt:135-142` (`ensureLanguage`/`refreshNames`), `android/shared/src/commonMain/kotlin/app/postauto/presentation/ShareCard.kt:296-301,344-346,430-432`, `android/app/src/main/java/app/postauto/ui/OfflineMapCard.kt:66-72,118-121,151-155`
- Test: `android/shared/src/jvmTest/kotlin/app/postauto/data/RealtimeRepositoryTest.kt`, `android/shared/src/commonTest/kotlin/app/postauto/presentation/ShareCardTest.kt`

- [ ] **Step 1: Write the failing tests:**
  - `RealtimeRepositoryTest.searchSurvivesIndexRebuildFailure`: the fake timetable's `stations()` throws `IllegalStateException` after the first call. Flip `nameLanguage`; `repo.search("bozen")` returns the old index's non-empty result, and `refreshNames()` does not throw.
  - `ShareCardTest.boardWithOnlyUntimedConnectionsIsNotShareable`: a `UiState` with `to` set and connections whose first leg has no planned times → `!s.canShareBoard` and `boardCard(...) == null`.
- [ ] **Step 2: Run them and confirm they FAIL.**
- [ ] **Step 3: Implement.**
  - The rebuild in `ensureLanguage` and `refreshNames` catches `Exception`, rethrows `CancellationException`, logs `Log.w("index", …)` and keeps the old index.
  - `canShareBoard` uses the same timed filter as `shareConnections()`, and `boardCard` returns null when the filter leaves nothing.
  - `OfflineMapCard`: add `catch (e: CancellationException) { throw e }` before the existing catch. Move `delete`/`cancelPending` into `appScope.launch { try … catch (e: Exception) { rethrow cancel; Log.w; state = failed } }` so leaving Settings no longer aborts them.
- [ ] **Step 4: Run** `./gradlew :shared:jvmTest :app:testDebugUnitTest :app:lintRelease` → PASS.
- [ ] **Step 5: Commit** `Stability: index rebuild failure keeps the old index; untimed board not shareable; offline-map delete survives leaving Settings`

### Task 11: The offline map never fills the disk (SEC1)

**Files:**
- Modify: `android/shared/src/commonMain/kotlin/app/postauto/core/OfflineMap.kt` (add the pure helper), `android/app/src/main/java/app/postauto/map/OfflineMaps.kt:110-150,290-300`, `android/app/src/main/java/app/postauto/map/OfflineMapWorker.kt:57-60`
- Test: `android/shared/src/jvmTest/kotlin/app/postauto/core/OfflineMapTest.kt`

**Interfaces:**
- Produces: `fun offlineMapSpaceError(usableBytes: Long, estimateBytes: Long, updating: Boolean): OfflineMapError?` in `OfflineMap.kt`. It returns `OfflineMapError.STORAGE` when `usableBytes < estimateBytes * (if (updating) 2 else 1) + 200_000_000`, and null otherwise.

- [ ] **Step 1: Write the failing test** `OfflineMapTest.refusesDownloadWithoutSpace`: `(80_000_000, OfflineMapArea.estimatedBytes, false) == STORAGE`; `(500_000_000, …, false) == null`; `(300_000_000, …, true) == STORAGE`.
- [ ] **Step 2: Run it and confirm it FAILS** (the function does not exist yet).
- [ ] **Step 3: Implement** the helper. Call it in `OfflineMaps` before `create()`/resume with `context.filesDir.usableSpace`, and fail with `STORAGE` without retrying. In the watchdog, report a stall as `STORAGE` when the same helper fails at stall time. In `OfflineMapWorker`, do not overwrite `STORAGE` with `SERVER`, and return `Result.failure()` for `STORAGE`.
- [ ] **Step 4: Run** `./gradlew :shared:jvmTest :app:testDebugUnitTest` → PASS.
- [ ] **Step 5: Manual check:** on an emulator, fill storage to about 80 MB free (`adb shell fallocate`, or a large file under `/sdcard`), then start the map download. Settings must say "storage", and `adb shell df /data` must never reach 0.
- [ ] **Step 6: Commit** `Offline map: needs free space up front; a full disk is reported as storage, not retried`

### Task 12a: iOS: no cellular timetable download, prompt BG completion, Live Activities end (IOS2/BAT4, IOS1, IOS3)

Do this task after Task 2, because it needs the macOS CI job to compile the Swift code.

**Files:**
- Modify: `android/shared/src/iosMain/kotlin/app/postauto/IosApp.kt:62-93,221-236`, `android/shared/src/iosMain/kotlin/app/postauto/data/IosPlatform.kt` (add the metered check), `android/shared/strings/values*/strings.xml` (`wifi_only_body`), `android/iosApp/iosApp/Views/SettingsView.swift` (Wi-Fi-only toggle, the existing string `wifi_only` from `strings.xml`), `android/iosApp/iosApp/Model/DisruptionRefresh.swift:41-45`, `android/iosApp/iosApp/Model/HomeWidgets.swift:173-232`
- Test: `android/shared/src/iosTest/kotlin/app/postauto/IosAutoUpdateTest.kt` (create; it runs in `:shared:iosSimulatorArm64Test` on the macOS job)

**Interfaces:**
- Produces: `fun isExpensiveNetwork(): Boolean` on `IosPlatform` only. Do not add it to the common `Platform` interface: Android already enforces Wi-Fi-only through WorkManager's `UNMETERED` constraint. It reads the latest path from an `nw_path_monitor` (started once): `nw_path_is_expensive || nw_path_is_constrained`. Also `internal fun shouldAutoUpdate(force: Boolean, wifiOnly: Boolean, expensive: Boolean, background: Boolean): Boolean = force || (!background && !(wifiOnly && expensive))`. `start()` and `resumed()` in `IosApp.kt:62,90` gain a parameter `background: Boolean`, which Swift passes. The `wifi_only_body` copy ("About 70 MB") is stale, so change it to "About 155 MB" in all three `strings.xml`.

- [ ] **Step 1: Write the failing tests** in `IosAutoUpdateTest`, each a pure call of `shouldAutoUpdate`: `cellularSkipsAutoUpdate` (false, true, true, false) → false; `constrainedPathSkipsAutoUpdate` (Review Focus 5; constrained ⇒ expensive=true) → false; `forcedUpdateAlwaysRuns` → true; `backgroundLaunchSkips` (false, false, false, true) → false; `wifiRuns` → true.
- [ ] **Step 2: Run** the macOS CI job → FAIL (it does not compile yet).
- [ ] **Step 3: Implement.**
  - `start(background)`/`resumed(background)` call `store.update(false)` only if `shouldAutoUpdate(...)`. Swift passes `UIApplication.shared.applicationState == .background`.
  - Add the toggle to `SettingsView`, bound to `prefs.wifiOnly`.
  - `DisruptionRefresh.expirationHandler` calls `task.setTaskCompleted(success: false)` behind a `once` flag that the normal path also checks.
  - `RideActivities.sync()`: whenever an activity is running, submit a `BGAppRefreshTaskRequest` (the existing identifier) with `earliestBeginDate = expected + 2 min`, whatever the alerts setting. The handler always calls `RideActivities.sync()` before the disruption check.
- [ ] **Step 4: Run** the macOS CI job → PASS (tests + Swift build).
- [ ] **Step 5: Manual checks on a device** (record each result in the commit body):
  - (a) On cellular with a stale timetable, a proxy shows at most a HEAD request.
  - (b) In Xcode, `e -l objc -- (void)[[BGTaskScheduler sharedScheduler] _simulateLaunchForTaskWithIdentifier:@"<id>"]`, then `_simulateExpirationForTaskWithIdentifier` with Network Link Conditioner at 100 % loss. "completed" is logged right away.
  - (c) Set a reminder, kill the app, and wait past departure: the activity is dismissed when BG refresh runs.
- [ ] **Step 6: Commit** `iOS: Wi-Fi-only honoured, no download in background launches; BG task completes on expiry; Live Activity ended after the ride`

### Task 12b: Releases are gated; the shipped variant is built in CI (REL2, REL3)

**Files:**
- Create: `tools/release.sh`, `tools/check_versions.py`
- Modify: `.github/workflows/ci.yml` (add a step and a job), `README.md` (release section: "use tools/release.sh")
- Test: `tests/test_check_versions.py`

**Interfaces:**
- Produces: `tools/check_versions.py --tag vX.Y.Z --previous-tag vA.B.C`. It parses the `versionCode`/`versionName` fallbacks in `android/app/build.gradle.kts` and `MARKETING_VERSION`/`CURRENT_PROJECT_VERSION` in `android/iosApp/project.yml`, both at HEAD and at the previous tag (via `git show <tag>:<path>`). It exits 1 with a message unless tag == versionName == MARKETING_VERSION and versionCode > previous versionCode. It uses stdlib only, so it runs on Python ≥3.9.

- [ ] **Step 1: Write the failing tests** in `tests/test_check_versions.py`, calling the module's `check(head: dict, prev: dict, tag: str) -> list[str]` (the returned errors) on literal dicts:
  - `test_ok`: no errors.
  - `test_same_version_code`: 1 error mentioning `versionCode`.
  - `test_tag_mismatch`: 1 error mentioning `tag`.
  - `test_ios_marketing_mismatch`: 1 error mentioning `MARKETING_VERSION`.
  - `test_parses_real_files`: parsing the repo's real files returns `versionName == "0.5.5"`.
- [ ] **Step 2: Run** `python3 -m unittest tests.test_check_versions` → FAIL (no module).
- [ ] **Step 3: Implement** `check_versions.py`, then `release.sh` (bash, `set -euo pipefail`):
  - Refuse a dirty tree (`git status --porcelain`).
  - Refuse unless `gh run list --commit HEAD --json conclusion,name` shows `success` for `python`, `build` and `macos`.
  - Run `check_versions.py` against `git describe --tags --abbrev=0 HEAD^`.
  - Build with `./gradlew :app:assembleRelease` and `:app:bundleRelease -Ppostauto.selfUpdate=false`.
  - Check that `aapt2 dump badging` shows the expected versionCode and that BuildConfig `GIT_COMMIT` has no `+dirty`.
  - Print the `gh release create` command. **It does not run it.** Publishing stays a human step, after an explicit "Go".
- [ ] **Step 4: CI.** Add a step to `build`: `./gradlew :app:bundleRelease :app:lintRelease -Ppostauto.selfUpdate=false -Ppostauto.allowUnsignedRelease=true`, then fail if the merged manifest of that variant contains `REQUEST_INSTALL_PACKAGES`. Add a job `emulator` (reactivecircus/android-emulator-runner, pinned by SHA like the others, API 34 x86_64) that runs `:shared:connectedAndroidDeviceTest :app:connectedDebugAndroidTest`; this also runs Task 7's `DetailsSheetMapTest`. Also add `tests/test_check_versions.py` to the Python job; it is picked up by `discover` automatically.
- [ ] **Step 5: Run** `python3 -m unittest discover -s tests` → PASS. Push and run `gh run watch` → all four jobs green.
- [ ] **Step 6: Commit** `Release: tools/release.sh gates on clean tree, green CI and increasing version; CI builds the Play bundle and runs device tests`

## Final verification (after Task 12b)

- [ ] `./gradlew :shared:jvmTest :app:testDebugUnitTest :app:lintRelease :app:assembleRelease` and `python3 -m unittest discover -s tests` are green. The test count is higher than the 670 baseline, and there are still only 3 skips.
- [ ] `gh run list --commit $(git rev-parse HEAD)` → `python`, `build`, `macos` and `emulator` are all `success`.
- [ ] The round-1 smoke checklist passes on the minified release APK, plus the manual checks from Tasks 6, 8, 11 and 12a.
- [ ] Run a whole-branch review (superpowers:requesting-code-review), fix what it finds, then merge locally to `main`, verify, and delete the branch.
- [ ] Ask the user for "Go" before running `tools/release.sh` for 0.5.6 / 0.6.0.
