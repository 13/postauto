# Production Hardening, Round 2: Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Fix the verified integrity, stability, battery and security defects that the 2026-12-03 re-audit found after round 1 (`2026-12-02-production-hardening.md`), and extend CI so that iOS and Python 3.9 are built and tested too.

**Architecture:** No new subsystems. Every task hardens one existing unit with a failing test first, then the smallest change that makes the test pass. Round 1's audit table (A1–E5) is still in force. Where round 2 found a round-1 fix incomplete, it says so ("B1 incomplete").

**Tech Stack:** Kotlin Multiplatform 2.4.21, AGP 9.5.3, ktor 3.6.2, androidx.sqlite 2.7.1, okio 3.18.2, kotlinx-coroutines 1.11.0, JUnit 6, WorkManager 2.12.0, Glance 1.2.0. Python ≥3.9, stdlib only (`sta.py`).

**Spec:** There is no design spec. The audit table below is the requirement list. Non-goals from `docs/superpowers/specs/2026-12-01-kmp-design.md`, `2026-12-01-native-ui-design.md` and `2026-12-02-realtime-design.md` still apply. In particular, publishing to Play or the App Store is not part of this plan.

## What "production ready" means here (exit criteria)

No plan can *guarantee* reliability. This one makes it measurable and enforced by CI. The branch is done when all of these hold:

1. Every finding in the table below has a test that failed before the fix and passes after it. The only exceptions are the rows marked *manual*, and each of those has a named manual check in its task.
2. `./gradlew :shared:jvmTest :app:testDebugUnitTest :app:lintRelease :app:assembleRelease` is green, with 0 lint errors.
3. `python3 -m unittest discover -s tests` is green on Python 3.9 **and** 3.12, and `test_idle_connection_closed` actually runs (it is not skipped).
4. The new macOS CI job (Task 12) builds `:shared` for iOS and the Swift app, and runs `:shared:iosSimulatorArm64Test`.
5. The round-1 manual smoke checklist (round-1 Task 12) passes on the minified release APK, together with the manual checks added in Tasks 5–7 below.

**Baseline at `05f1460`:** 243 JVM tests (0 failed, 3 skipped), 13 Python tests (1 skipped), `lintRelease` green.

## Audit findings (source of the tasks)

Severity: C = crash or data loss, H = high, M = medium, L = low. V = verified by reading the full code path (and reproduced where marked "repro"). S = suspected.

| # | Sev | Where | Defect | Task |
|---|---|---|---|---|
| D1 | H·V | `GtfsImporter.kt:143` | A duplicate `trip_id` in `trips.txt` shifts every later trip's route, service and headsign by one row. The integrity gate passes, so the wrong timetable goes live. | 1 |
| D2 | H·V | `GtfsImporter.kt:43,175-180` | **B1 incomplete.** `REQUIRED` has no time column. A feed without `arrival_time`/`departure_time` imports every stop time with no time and passes the gate, so every board is empty. | 1 |
| D3 | M·V | `GtfsImporter.kt:118,127,174`, `Csv.kt:82` | **B6 incomplete.** A blank or non-numeric int field, or a PK violation, throws an exception that is not `FeedRejected`. The feed is retried 3× and downloaded again every week (70 MB each time). | 1 |
| D4 | M·V | `TimetableStore.kt:245-247,117` | Between `swap(null)` and `openLocked()` finishing, `read{}` returns null, so a board or widget loaded during the weekly swap shows "no timetable". The `queriesDuringUpdatesNeverFail` test counts null as success. | 2 |
| D5 | L·V | `ZipArchive.kt:38-42,117,153-184` | On error paths a source is left open, so `FileHandle.close()` does nothing. The deleted 70 MB zip keeps its disk space. | 2 |
| D6 | L·V | `TimetableStore.kt:124` | When the `OfflineTimetable` constructor throws, the `openSql` connection is leaked. | 2 |
| N1 | M·V | `TwoPhaseLoad.kt:35,47-53` | With live data on screen, an empty live answer replaces it. That breaks the function's own documented rule. At 23:46 the board goes blank even though the timetable knows the 06:00 bus. | 3 |
| N2 | M·V | `MainViewModel.kt:275-277` | `autoRefresh` ignores `loadingMore` and replaces the paged list with page 1 every 30 s, so the scroll jumps and "more" gets cancelled. | 3 |
| N5 | L·V | `MainViewModel.kt:413` | `loadMore` uses `catch (_: Exception) {}`. It swallows cancellation and logs nothing. | 3 |
| N3 | L·V | `Reminders.kt:117-139` | `check()` notifies after a 9 s network wait without checking that the reminder still exists. | 4 |
| A1 | M·V | `PostautoApp.kt:30-42` | Reminder alarms are only rescheduled on boot, update or time-change broadcasts. After a force-stop or an OEM task killer, a reminder never fires, yet the UI still shows "Reminder set". | 4 *(+manual)* |
| N4 | L·V | `Realtime.kt:26` | Vehicle freshness compares the server timestamp with the device clock. If the phone's clock is more than 5 min fast, no bus position is ever shown. | 5 |
| N6 | L·V | `Repository.kt:114-123`, `MainViewModel.kt:488` | `station()` can rebuild the index under the global store lock on the main thread (after a language change), which risks jank or an ANR. | 5 |
| A2 | M·V | `WidgetModel.kt:81`, `DeparturesWidget.kt:280-285` | **D2 incomplete.** `runningLow` is true for a board with 0–2 rows, and the ticker → `redrawAll` → `refreshNow` path skips `shouldFetchLive`. A quiet stop is then fetched every 30 min, around the clock. | 6 |
| A3 | M·S | `UpdateWorker.kt:34-41`, `TimetableStore.kt:302` | **D1 incomplete on API 31+.** A retried update cannot be promoted to a foreground service, so it hits the 10-min job limit. The zip is deleted and the next try starts again from byte 0, forever. | 7 *(measure first)* — NOT FIXED: upstream sends no validator and ignores Range (checked 2026-12-03; feed now ~155 MB). Resume code is dormant until it does; follow-up: notification 'update paused, tap to continue' when a retry cannot run in the foreground. |
| A4 | L·V | `MainActivity.kt:26,50` | The exported launcher trusts `from_id`/`from_name` extras from any app and saves them to prefs, so another app can spoof the home board and widget title. | 8 |
| F1 | H·V repro | `sta.py:152-155,195-198` | `update` has no integrity gate. A zip without `stop_times.txt` replaces the good DB. This is the `sta.py` twin of B1. | 9 |
| F2 | H·V repro | `sta.py:138-148,198` | Overlapping `update` runs (cron plus a manual run) share fixed temp paths, so a half-built DB is published. | 9 |
| F3 | L·S | `sta.py:149,195-198` | `synchronous=OFF` and no fsync before the rename, so a power loss can leave a torn `sta.sqlite`. | 9 |
| F4 | M·V repro | `sta.py:229-233` | `/stops?q=` puts no cap on the number of words. 9000 words take 1.9 s of CPU, and 20000 words give a 502. | 10 |
| F5 | L·V repro | `sta.py:261,454-458` | `date=0001-01-01` raises `OverflowError`, which comes back as 502 "upstream unavailable" with a traceback. | 10 |
| F6 | L·V | `sta.py:396-404,422` | `self.con` runs outside the `try` (a missing DB means no response at all), and connections are never closed (ResourceWarnings). | 10 |
| I1 | M·V | `IosPlatform.kt:23,40-45` | The 41 MB `timetable.db` is not excluded from iCloud backup. That breaks App Store guideline 2.23 and uses the user's iCloud quota. | 11 |
| I2 | L·S | `IosReminderAlarms.kt:47,58-72` | `post()` runs asynchronously while `cancel()` runs immediately, so a cancel can run before the add and a removed reminder still fires. | 11 |
| I3 | L·S | `IosApp.kt:30-45` | The first 70 MB download has no `beginBackgroundTask`. Switching apps fails it, and it restarts from 0. | 11 |
| I4 | L·V | `IosPlatform.kt:32` | `isOnline()` is always true, so every live load waits for the 10 s deadline when there is no network. | 11 |
| G1 | M·V | `ci.yml` | No macOS job: `iosMain`, `SwiftBridge` and the Swift app are never compiled. | 12 |
| G2 | L·V | `ci.yml`, `gradle-wrapper.properties` | Actions are pinned to mutable tags, there is no dependabot, and there is no `distributionSha256Sum`. | 12 |
| G3 | L·V | `ci.yml`, `tests/test_sta.py`, `tools/check_tests_ran.py:14` | Python runs only on 3.12 (the README claims ≥3.9). The E3 timeout test is always skipped. The test guard skips `buildSrc` and `open`/`protected` tests. | 12 |

**Deliberately not fixed:**
- **`findTrip` on the evening before spring-forward** (`OfflineTimetable.kt:238`): about one hour per year, the same class as round-1 B10.
- **`MAX_BODY_BYTES` 8 MB → 2 MB:** speculative, and the feeds are HTTPS from a trusted host.
- **Android captive portal (`NET_CAPABILITY_VALIDATED`):** the only cost is a timeout wait.
- **Pre-API-31 Recents replaying the widget intent:** cosmetic.
- **Swapping `WidgetTicker`'s exact alarm for `set()`:** this is a Play-policy matter, already noted in the README, and publishing is out of scope.

## Global Constraints

- Catch `CancellationException` and rethrow it before any `catch (e: Exception)`. Never use bare `runCatching` in suspend code. Use the existing `quietly(...)` helper in `MainViewModel` where it fits.
- `FeedRejected` means the feed itself is bad: the size is remembered and the feed is not downloaded again automatically. An `IOException` means a local or transient failure and is retried. Keep that split.
- `sta.py` stays a single stdlib-only file that runs on Python ≥3.9. That rules out `match`, `X | Y` at runtime, and `str.removeprefix` in code paths that 3.9 executes without a guard. (`removeprefix` itself exists in 3.9; `match` does not.)
- No new dependencies, except the GitHub Actions SHAs and dependabot config in Task 12.
- One commit per task. Commit messages follow the repo style `Area: what changed`.

## Review Focus

The input classes most likely to bite a user that no task's tests cover yet:

1. **A feed that is valid GTFS but unusual** (duplicate ids, a missing optional file, CRLF line endings, a BOM) must import correctly or be rejected as `FeedRejected`. It must never be imported wrong. → The Task 1 tests cover duplicates and missing times. Task 1 Step 1 also adds a CRLF+BOM feed test.
2. **A load that runs at the moment of the weekly swap** must show either the old timetable or the new one, never "no timetable". → Task 2.
3. **The 23:30–00:30 boundary with live data on screen** must keep showing the next bus. → Task 3 (N1 test at 23:46).
4. **The device clock is wrong by minutes** (manual time, no NTP), so live features must use server time. → Task 5.
5. **The process is killed without a broadcast** (force-stop, OEM killer): reminders must still fire on the next app start. → Task 4 (unit test of the reschedule decision plus a manual `adb` check).

---

### Task 1: The importer rejects, never misimports (D1, D2, D3)

**Files:**
- Modify: `android/shared/src/commonMain/kotlin/app/postauto/core/GtfsImporter.kt` (`REQUIRED`, trips/routes/calendar loops, stop_times loop, `import()` wrapper)
- Test: `android/shared/src/jvmTest/kotlin/app/postauto/data/TimetableStoreTest.kt` (reuse `baseFiles()`, `feed()`, `rejected()`)

**Interfaces:**
- Produces: the `GtfsImporter.REQUIRED` entry `"stop_times.txt"` stays `listOf("trip_id","stop_id","stop_sequence")`, and new `REQUIRED_ANY: Map<String, List<String>> = mapOf("stop_times.txt" to listOf("arrival_time","departure_time"))` means at least one of these columns must be present. `import()` throws only `FeedRejected` for feed content errors.

- [ ] **Step 1: Write the failing tests** in `TimetableStoreTest`:
  - `duplicateTripIdRejected`: `baseFiles()` with a second identical `T1` row appended to `trips.txt`. Call `rejected(...)` and assert that the message contains `"duplicate trip_id"` and that `lines()` still returns the old line.
  - `duplicateRouteIdRejected`: the same, for `routes.txt`, asserting `"duplicate route_id"`.
  - `timelessStopTimesRejected`: rename the `stop_times.txt` header columns to `arr,dep`. `rejected(...)` must name `arrival_time`.
  - `blankIntFieldRejected`: blank `start_date` in `calendar.txt`. Assert a `FeedRejected` (not `NumberFormatException`) and that a following `update(force=false)` sends no GET (copy the pattern of `rejectedFeedNotDownloadedAgainAutomatically`).
  - `crlfAndBomFeedImports`: every file in `baseFiles()` gets `\r\n` line endings and a `﻿` prefix. `update()` succeeds and `lines()` equals the result from the plain feed.
- [ ] **Step 2: Run them and confirm they fail.** Run `./gradlew :shared:jvmTest --tests '*TimetableStoreTest*'`. Expected: the 4 rejection tests FAIL. `crlfAndBomFeedImports` may already pass; keep it as a guard.
- [ ] **Step 3: Implement.**
  - On a repeated `trip_id`/`route_id`/`service_id`, throw `FeedRejected("trips.txt: duplicate trip_id <id>")` (and the equivalent message for routes and calendar). Rejecting is chosen over silently de-duplicating, because a duplicate means the provider's export is broken.
  - Check `REQUIRED_ANY` next to `REQUIRED`.
  - Wrap the body of `import()` as `catch (e: NumberFormatException) → FeedRejected("<file>: bad number: ${e.message}")`, and map a SQLite constraint error to `FeedRejected` too. Track the current file name in a local `var` to build the message.
- [ ] **Step 4: Run the tests.** Same command. Expected: PASS, and the full `:shared:jvmTest` is still green.
- [ ] **Step 5: Commit** with `Importer: reject duplicate ids, timeless stop_times and bad numbers as FeedRejected`.

### Task 2: The swap never shows "no timetable", and nothing leaks (D4, D5, D6)

**Files:**
- Modify: `android/shared/src/commonMain/kotlin/app/postauto/data/TimetableStore.kt:117-130,245-247`, `android/shared/src/commonMain/kotlin/app/postauto/core/ZipArchive.kt:38-42,117,153-184`
- Test: `TimetableStoreTest.kt`, `android/shared/src/jvmTest/kotlin/app/postauto/core/ZipArchiveTest.kt`

- [ ] **Step 1: Write the failing tests.**
  - In `queriesDuringUpdatesNeverFail`, count `read{} == null` results that happen after the first successful update, and `assertEquals(0, nullsAfterFirst)`.
  - Add `ZipArchiveTest.corruptCentralDirectoryClosesFile`: on okio `FakeFileSystem`, write a zip with a truncated central directory. Assert that `ZipArchive.open` throws, then `fs.checkNoOpenFiles()`.
  - Add `ZipArchiveTest.unsupportedCompressionClosesFile`: set method 12 in the local header and assert the same.
- [ ] **Step 2: Run them and confirm they fail.** Run `./gradlew :shared:jvmTest --tests '*TimetableStoreTest*' --tests '*ZipArchiveTest*'`. Expected: all 3 FAIL.
- [ ] **Step 3: Implement.**
  - Do the swap as one locked step: `lock.withLock { swap(null); fs.atomicMove(tmp, dbFile); openLocked() }`. The lock is reentrant. Keep closing the old connection before the move (Android `-shm`).
  - In `openLocked`, `val sql = openSql(...)`, then `try { OfflineTimetable(sql) } catch (e: Throwable) { sql.close(); throw e }`.
  - In `ZipArchive`, use `use {}` for the central-directory source, and `try { … } catch (e: Throwable) { raw.close(); throw e }` in `read()`.
- [ ] **Step 4: Run the tests.** Same command. Expected: PASS.
- [ ] **Step 5: Commit** with `Timetable store: swap under the read lock; close zip sources and connections on error paths`.

### Task 3: The board never blanks or jumps on auto-refresh (N1, N2, N5)

**Files:**
- Modify: `android/shared/src/commonMain/kotlin/app/postauto/core/TwoPhaseLoad.kt:47-53`, `android/shared/src/commonMain/kotlin/app/postauto/presentation/MainViewModel.kt:275-277,381-417`
- Test: `android/shared/src/commonTest/kotlin/app/postauto/core/TwoPhaseLoadTest.kt`, `android/shared/src/jvmTest/kotlin/app/postauto/presentation/RealtimeViewModelTest.kt`

**Interfaces:**
- `loadTwoPhase` keeps its signature. New rule: if `liveOnScreen` is true and the live answer is empty, it calls `offline()`. When that returns items, it publishes them and returns `LoadOutcome.Offline`. When it returns nothing, it publishes the empty live answer and returns `Live`.

- [ ] **Step 1: Write the failing tests.**
  - `TwoPhaseLoadTest.emptyLiveDoesNotBlankLiveOnScreen`: `loadTwoPhase(liveOnScreen=true, online=true, offline={listOf("06:00")}, live={emptyList()}, publish={shown+=it.joinToString()}, isEmpty={it.isEmpty()})` must return `Offline` with `shown == ["06:00"]`.
  - `TwoPhaseLoadTest.emptyLiveAndEmptyOfflinePublishesEmpty`: must return `Live` with `shown == [""]`.
  - `RealtimeViewModelTest.autoRefreshKeepsLoadedMore`: show a live board, `loadMore()`, settle, record `n = departures.size`, `autoRefresh()`, settle. Assert `departures.size >= n`.
  - `RealtimeViewModelTest.autoRefreshSkippedWhileLoadingMore`: hold the "more" response on a `CompletableDeferred` and call `autoRefresh()`. Assert no new `load` reached the fake repo, then complete the deferred and assert the rows were appended.
  - `RealtimeViewModelTest.loadMoreFailureIsLoggedAndClearsFlag`: the repo throws `IllegalStateException`. Assert `loadingMore == false` and that one log line was recorded (use the test logger the existing VM tests use).
- [ ] **Step 2: Run them and confirm they fail.** Run `./gradlew :shared:jvmTest --tests '*RealtimeViewModelTest*' --tests '*TwoPhaseLoadTest*'` (commonTest runs on the JVM target). Expected: FAIL.
- [ ] **Step 3: Implement.**
  - `autoRefresh` returns early while `s.loadingMore`.
  - On a silent publish, keep the earlier rows that are planned after the new first page's last row, de-duplicated with the same keys `loadMore` uses. Extract `mergeDepartures(old, new)` / `mergeConnections(old, new)` private helpers that both paths share.
  - Replace the `loadMore` `catch (_: Exception) {}` with `quietly("load more") { … }`.
- [ ] **Step 4: Run the tests.** Same command. Expected: PASS.
- [ ] **Step 5: Commit** with `Board: empty live answer falls back to the timetable; auto-refresh keeps loaded pages`.

### Task 4: Reminders fire exactly when they should (N3, A1)

**Files:**
- Modify: `android/shared/src/commonMain/kotlin/app/postauto/data/Reminders.kt:110-139`, `android/shared/src/commonMain/kotlin/app/postauto/data/Platform.kt` (the `ReminderAlarms` interface), `android/app/src/main/java/app/postauto/data/AndroidReminderAlarms.kt`, `android/app/src/main/java/app/postauto/PostautoApp.kt:35-40`, `android/shared/src/iosMain/kotlin/app/postauto/data/IosReminderAlarms.kt`
- Test: `android/shared/src/commonTest/kotlin/app/postauto/data/RemindersTest.kt`

**Interfaces:**
- Produces: `ReminderAlarms.isScheduled(key: String): Boolean`. On Android this is `PendingIntent.getBroadcast(..., FLAG_NO_CREATE or FLAG_IMMUTABLE) != null`; on iOS it is always `true`, because pending notifications survive app kills. Also `Reminders.restoreMissing()`, which calls `schedule` for each stored, still-future reminder where `!alarms.isScheduled(key)`.

- [ ] **Step 1: Write the failing tests.**
  - `RemindersTest.removedDuringCheckDoesNotNotify`: the fake EFA call suspends on a `CompletableDeferred`. Start `check(key)`, call `remove(key)`, then complete the deferred. Assert `fakeAlarms.notified.isEmpty()`.
  - `RemindersTest.restoreMissingReschedulesOnlyLostAlarms`: two stored reminders, where the fake `isScheduled` returns true for A and false for B. After `restoreMissing()`, `fakeAlarms.scheduled == [B]`.
- [ ] **Step 2: Run them and confirm they fail.** Run `./gradlew :shared:jvmTest --tests '*RemindersTest*'`. Expected: FAIL (`restoreMissing` does not compile yet, and `notified` is non-empty).
- [ ] **Step 3: Implement.**
  - In `check`, after the network call: `if (find(key) == null) return`.
  - Add `isScheduled` and `restoreMissing`.
  - In `PostautoApp.onCreate`, call `reminders.restoreMissing()` after `repository.init()`.
- [ ] **Step 4: Run the tests.** Same command. Expected: PASS.
- [ ] **Step 5: Manual check (A1).** Set a reminder, run `adb shell am force-stop app.postauto` and open the app. `adb shell dumpsys alarm | grep -A3 REMINDER_CHECK` must show the alarm again.
- [ ] **Step 6: Commit** with `Reminders: never notify a removed reminder; restore alarms lost to a force-stop at startup`.

### Task 5: Live features use server time, and the main thread never takes the store lock (N4, N6)

**Files:**
- Modify: `android/shared/src/commonMain/kotlin/app/postauto/core/Realtime.kt:22-27`, `android/shared/src/commonMain/kotlin/app/postauto/presentation/RealtimeText.kt:142`, `android/shared/src/commonMain/kotlin/app/postauto/data/Repository.kt:114-125`
- Test: `android/shared/src/commonTest/kotlin/app/postauto/core/RealtimeTest.kt`, `android/shared/src/jvmTest/kotlin/app/postauto/data/RealtimeRepositoryTest.kt`

- [ ] **Step 1: Write the failing tests.**
  - `RealtimeTest.vehicleFreshnessUsesFeedTime`: `feed.at = T`, `v.at = T-1min`, `now = T+10min`. `vehicleOn(...)` must return non-null.
  - `RealtimeTest.staleRelativeToFeedIsDropped`: `v.at = T-6min`, `now = T`, which must return null (this keeps the existing behaviour).
  - `RealtimeRepositoryTest.stationDoesNotWaitForStoreLock`: switch the fake `Platform.language()` to `"it"`. Another thread holds `store.read { latch.await() }`. `station(id)` must return within 100 ms (`withTimeout`).
- [ ] **Step 2: Run them and confirm they fail.** Run `./gradlew :shared:jvmTest --tests '*RealtimeTest*' --tests '*RealtimeRepositoryTest*'`. Expected: FAIL.
- [ ] **Step 3: Implement.**
  - In `vehicleOn`, compare `between(v.at, feed.at) > MAX_VEHICLE_AGE`, and make `positionIsOld` use the same reference.
  - `station()` reads only the current index. `ensureLanguage()` moves into the `search()`/`load()` paths, which already run on `Dispatchers.Default`/IO.
- [ ] **Step 4: Run the tests.** Same command. Expected: PASS.
- [ ] **Step 5: Commit** with `Realtime: vehicle age against feed time; station lookup never blocks on the store lock`.

### Task 6: The widget does not poll quiet stops all night (A2)

**Files:**
- Modify: `android/app/src/main/java/app/postauto/widget/WidgetModel.kt:81`, `android/app/src/main/java/app/postauto/widget/DeparturesWidget.kt:275-286`
- Test: `android/app/src/test/java/app/postauto/widget/WidgetModelTest.kt`

- [ ] **Step 1: Write the failing tests.**
  - `emptyBoardIsNotRunningLow`: `WidgetData(k, emptyList(), LIVE, now-31min).runningLow(now) == false`.
  - `departedRowsMakeItRunLow`: 3 rows, 2 of them departed, fetched 6 min ago, which must give `true`.
  - `redrawSkipsLiveFetchWhenScreenOff`: extract `internal fun needsLoad(data: WidgetData?, target: WidgetTarget?, loading: Boolean, interactive: Boolean, now: LocalDateTime): Boolean` and assert it is `false` when `interactive=false` and `data != null`.
- [ ] **Step 2: Run them and confirm they fail.** Run `./gradlew :app:testDebugUnitTest --tests '*WidgetModelTest*'`. Expected: FAIL.
- [ ] **Step 3: Implement.**
  - `runningLow = upcoming(now).size < LOW_ROWS && upcoming(now).size < rows.size && between(fetchedAt, now) > 5.minutes`.
  - `redrawAll` uses `needsLoad(..., interactive = pm.isInteractive, ...)`. A widget with `data == null` still loads.
- [ ] **Step 4: Run the tests.** Same command. Expected: PASS.
- [ ] **Step 5: Commit** with `Widget: no repeat fetches for quiet stops; redraw path respects screen-off`.

### Task 7: A timetable download that is stopped resumes instead of restarting (A3, measure first)

**Files:**
- Modify: `android/shared/src/commonMain/kotlin/app/postauto/data/TimetableStore.kt:207-330` (`update`, `download`)
- Test: `TimetableStoreTest.kt`

- [ ] **Step 1: Measure.** On an API 34+ emulator with `emu network speed gsm`, trigger the periodic job with `adb shell cmd jobscheduler run -f app.postauto <id>` after one failed attempt. Then check logcat for `cannot run timetable update in the foreground` and a restart from 0 %. If the update completes, mark A3 "not reproduced" in this table and skip to Step 6.
- [ ] **Step 2: Write the failing test** `TimetableStoreTest.cancelledDownloadResumesWithRange`. The MockEngine serves half the body and then the test cancels the job. A second `update()` must send `Range: bytes=<half>-` and `If-Range: <etag>`. The MockEngine answers 206 and the import succeeds. A companion test, `rangeIgnoredRestartsCleanly`, has the server answer 200 to the Range request, and the file must be rewritten from 0, not appended.
- [ ] **Step 3: Run it and confirm it fails.** Run `./gradlew :shared:jvmTest --tests '*TimetableStoreTest*'`. Expected: FAIL.
- [ ] **Step 4: Implement.**
  - On `CancellationException`, keep `gtfs.zip.part` plus a stored `KEY_PART_ETAG`, and stop deleting the partial zip in `finally`.
  - Delete the partial zip on any non-cancel failure, on a 200 answer to a Range request, and on an ETag mismatch.
  - On success, rename `.part` → `gtfs.zip` before the import, as now.
- [ ] **Step 5: Run the tests.** Same command. Expected: PASS.
- [ ] **Step 6: Commit** with `Timetable store: resume a stopped download with Range/If-Range`.

### Task 8: The launcher ignores foreign station extras (A4)

**Files:**
- Modify: `android/app/src/main/java/app/postauto/MainActivity.kt:26-60`
- Test: `android/app/src/test/java/app/postauto/MainActivityExtrasTest.kt` (create)

- [ ] **Step 1: Write the failing test.** Extract `internal fun stationFromExtras(id: String?, name: String?, lookup: (String) -> Station?): Station?`. Test `unknownIdIgnored` (the lookup returns null, so the result is null) and `nameComesFromIndexNotExtra` (the lookup returns `Station(id,"Bozen")` and the extra name is `"<spoof>"`, so the result's name is `"Bozen"`).
- [ ] **Step 2: Run it and confirm it fails.** Run `./gradlew :app:testDebugUnitTest --tests '*MainActivityExtrasTest*'`. Expected: FAIL (it does not compile yet).
- [ ] **Step 3: Implement.** `MainActivity` uses `stationFromExtras(..., repository::station)` and ignores `from_name`.
- [ ] **Step 4: Run the tests.** Same command. Expected: PASS. Then do the manual check: `adb shell am start -n app.postauto/.MainActivity --es from_id x --es from_name spoof` must leave the board unchanged.
- [ ] **Step 5: Commit** with `MainActivity: resolve launch station from the index, never trust extras`.

### Task 9: `sta.py update` is gated, exclusive and durable (F1, F2, F3)

**Files:**
- Modify: `sta.py:131-198`, `README.md:57-60` (cron line)
- Test: `tests/test_sta.py`

**Interfaces:**
- Produces: `class FeedRejected(Exception)`, `UpdateRunning(Exception)`, and `verify_db(con, previous_stop_times: int | None) -> None`, which raises `FeedRejected`. `update()` now raises `FeedRejected`/`UpdateRunning`. The CLI prints the message and exits 1 for `FeedRejected`, and exits 75 (`EX_TEMPFAIL`) for `UpdateRunning`.

- [ ] **Step 1: Write the failing tests.** Reuse the test module's existing `build_db` and zip helpers.
  - `test_update_missing_stop_times_keeps_db`: `update(zip_path=<zip without stop_times.txt>)` raises `FeedRejected`, and the old DB still counts 600 `stop_times`.
  - `test_update_shrunk_feed_rejected`: a feed with fewer than 50 % of the old stop_times raises `FeedRejected`.
  - `test_update_expired_feed_rejected`: `calendar.end` before today raises `FeedRejected`.
  - `test_concurrent_update_refused`: hold `fcntl.flock` on `DATA_DIR/.update.lock` from the test, so `update()` raises `UpdateRunning` and the DB is unchanged.
- [ ] **Step 2: Run them and confirm they fail.** Run `python3 -m unittest tests.test_sta -v`. Expected: the 4 new tests FAIL.
- [ ] **Step 3: Implement.**
  - `rows()` raises `FeedRejected` for missing `stops.txt`, `routes.txt`, `trips.txt` or `stop_times.txt`, and when both `calendar.txt` and `calendar_dates.txt` are missing.
  - The whole of `update()` runs under `fcntl.flock(LOCK_EX|LOCK_NB)`.
  - Use per-process temp names via `tempfile.mkstemp(dir=DATA_DIR)`.
  - `verify_db` runs: non-empty `stops`/`routes`/`trips`/`stop_times`, ≥50 % of the old `stop_times`, `valid_to >= today`, `PRAGMA quick_check == "ok"`.
  - Then `os.fsync` the tmp file, `os.replace`, and fsync the directory.
  - In the README, keep the cron line unchanged. Below it, add one sentence: a second `update` started while one runs exits with code 75, and a rejected feed exits with code 1 and keeps the old database.
- [ ] **Step 4: Run the tests.** Run `python3 -m unittest discover -s tests`. Expected: PASS. Also run `/tmp/claude-1000/-home-ben-repo-postauto/4943bbbb-7721-4c7e-ab80-b3f24308f1e8/scratchpad/t/r2.py`; the live DB must stay intact. This scratchpad script may be gone; Step 1's test covers the same case.
- [ ] **Step 5: Commit** with `sta.py update: integrity gate, single-runner lock, fsync before publish`.

### Task 10: `sta.py serve` bounds its inputs and never drops a request (F4, F5, F6)

**Files:**
- Modify: `sta.py:225-235` (`stops`), `sta.py:390-460` (handler)
- Test: `tests/test_sta.py`

- [ ] **Step 1: Write the failing tests.**
  - `test_stops_too_many_words_400`: `GET /stops?q=` with 50 × `"o "` returns 400.
  - `test_stops_too_long_400`: `q` of 101 characters returns 400.
  - `test_departures_absurd_date_400`: `/departures?stop=it:22021:1&date=0001-01-01` returns 400 (today it is 502).
  - `test_missing_db_503`: rename the DB, then `GET /` returns 503 with a JSON body.
  - `test_no_unclosed_connections`: run under `warnings.catch_warnings(record=True)` with `simplefilter("always", ResourceWarning)`, make 5 requests, and assert no `ResourceWarning` mentions `sqlite3`.
- [ ] **Step 2: Run them and confirm they fail.** Run `python3 -m unittest tests.test_sta -v`. Expected: FAIL.
- [ ] **Step 3: Implement.**
  - Set `MAX_Q_LEN = 100` and `MAX_Q_WORDS = 8`, and raise `ValueError` beyond either.
  - Dates outside today ±2 years raise `ValueError`.
  - Add `OverflowError` and `sqlite3.OperationalError` to the 400 tuple.
  - Open the connection inside the `try`. A missing DB gives 503 `{"error":"timetable not installed; run sta.py update"}`. Close the connection in `finally`.
- [ ] **Step 4: Run the tests.** Same command. Expected: PASS.
- [ ] **Step 5: Commit** with `sta.py serve: bound stop search and dates, 503 without DB, close connections`.

### Task 11: iOS storage, reminders, first download, connectivity (I1–I4)

**Files:**
- Modify: `android/shared/src/iosMain/kotlin/app/postauto/data/IosPlatform.kt`, `android/shared/src/iosMain/kotlin/app/postauto/data/IosReminderAlarms.kt`, `android/shared/src/iosMain/kotlin/app/postauto/IosApp.kt`
- Test: `android/shared/src/iosTest/kotlin/app/postauto/data/IosPlatformTest.kt` (create; it runs in the Task 12 macOS job)

- [ ] **Step 1: Write the failing test.** `appDirExcludedFromBackup`: after `IosPlatform().dataDir`, read back `NSURLIsExcludedFromBackupKey` on that URL and expect `true`.
- [ ] **Step 2: Run it and confirm it fails** (macOS only). Run `./gradlew :shared:iosSimulatorArm64Test`. Expected: FAIL. If no Mac is available locally, the first CI run of Task 12 is the red run, so commit the test first.
- [ ] **Step 3: Implement.**
  - **I1:** `setResourceValue(true, NSURLIsExcludedFromBackupKey)` on the `postauto` app-support directory.
  - **I2:** `post` adds the request synchronously, with no `scope.launch`, so post and cancel are ordered.
  - **I3:** wrap the first `update()` in `UIApplication.sharedApplication.beginBackgroundTaskWithExpirationHandler` and end the task in `finally`.
  - **I4:** `isOnline()` returns the last `nw_path_monitor` status, updated by a monitor started in `IosPlatform` init. The default is `true` until the first callback.
- [ ] **Step 4: Run the tests.** Same command (or CI). Expected: PASS. Manual check on a simulator: Settings → Developer → Network Link Conditioner "100% Loss". The board must show the timetable at once, with no 10 s wait.
- [ ] **Step 5: Commit** with `iOS: exclude timetable from backup, ordered reminder posting, background task for first download, real connectivity`.

### Task 12: CI covers iOS, Python 3.9 and the skipped test; the supply chain is pinned (G1, G2, G3)

**Files:**
- Modify: `.github/workflows/ci.yml`, `android/gradle/wrapper/gradle-wrapper.properties`, `tests/test_sta.py` (`test_idle_connection_closed`), `tools/check_tests_ran.py:14` + `TEST_RE`
- Create: `.github/dependabot.yml`
- Test: `tests/test_check_tests_ran.py`

- [ ] **Step 1: Write the failing tests** in `test_check_tests_ran.py`:
  - `test_open_and_protected_tests_counted`: `TEST_RE` matches `@Test open fun a()` and `@Test protected fun b()`.
  - `test_buildsrc_included`: the scanned roots include `android/buildSrc/src/test`.
- [ ] **Step 2: Run them and confirm they fail.** Run `python3 -m unittest tests.test_check_tests_ran -v`. Expected: FAIL.
- [ ] **Step 3: Implement.**
  - Fix `TEST_RE` and the roots.
  - In `test_idle_connection_closed`, patch the server timeout to 1 s instead of gating on `SLOW`.
  - Python job: add `strategy.matrix.python: ["3.9", "3.12"]`.
  - Add a `macos` job on `macos-15` with `timeout-minutes: 60`: setup-java 25, `./gradlew :shared:iosSimulatorArm64Test`, then `brew install xcodegen && cd android/iosApp && xcodegen && xcodebuild build -scheme iosApp -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO`.
  - Pin every `uses:` to a full commit SHA with a `# vX.Y.Z` comment. Resolve them with `gh api repos/<owner>/<repo>/git/ref/tags/<tag>`.
  - Add `distributionSha256Sum` for the wrapper's distribution. Take it from `https://services.gradle.org/distributions/<file>.sha256`.
  - In `dependabot.yml`, set weekly updates for `github-actions` (`/`) and `gradle` (`/android`).
- [ ] **Step 4: Run the tests.** Run `python3 -m unittest discover -s tests` (the idle test now runs and is not skipped) and `python3 -I tools/check_tests_ran.py`. Expected: PASS. Then push the branch and confirm that both CI jobs are green.
- [ ] **Step 5: Commit** with `CI: macOS/iOS job, Python 3.9 matrix, SHA-pinned actions, dependabot, wrapper checksum`.

---

## Final verification (after Task 12)

- [ ] Run `cd android && ./gradlew clean :shared:jvmTest :app:testDebugUnitTest :app:lintRelease :app:assembleRelease -Ppostauto.allowUnsignedRelease=true`. Expected: BUILD SUCCESSFUL, with more than 243 tests and 0 failures.
- [ ] Run `python3 -m unittest discover -s tests`, then `python3 -I tools/check_tests_ran.py`. Expected: OK, with 0 skipped except the network-only live test.
- [ ] Install the release APK and do the round-1 Task 12 smoke checklist, plus the manual checks from Task 4 Step 5, Task 7 Step 1 and Task 8 Step 4.
- [ ] Update `README.md` / `android/README.md` where behaviour changed: the `sta.py update` exit codes and lock, and resumable downloads.
