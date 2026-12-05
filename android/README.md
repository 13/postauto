# postauto — Android and iOS

Next departures from your stop, and arrival times when you add a destination, for all of South Tyrol (STA: bus, train, cable car).
Live data with delays when online, and the on-device timetable when offline.

Kotlin Multiplatform with **native UIs**: the data layer, offline timetable, journey planner and the view model are
shared Kotlin; Android draws them with Jetpack Compose (Material 3), iOS with SwiftUI. Android is the main target.
The iOS app is written but **not yet built** — Swift needs a Mac (see `iosApp/README.md`).

## How it works

| | Online | Offline |
|---|---|---|
| Departures from a stop | EFA live data (südtirolmobil backend), incl. delays and cancellations | GTFS timetable on the device |
| From → To | EFA trip planner, incl. changes | On-device planner, incl. changes and short walks between nearby stops |
| Stop list of a trip | EFA (for journeys) / timetable | Timetable |
| Stop search | Bundled German/Italian names (`shared/bundled/stations.tsv`) | same |

- The offline timetable is the official STA GTFS feed (CC0) from Open Data Hub. It downloads automatically on Wi-Fi the first time (about 155 MB, or tap "Download now"), then refreshes weekly through WorkManager. While the timetable ends within 10 days the server is asked daily (a size request; the feed is only downloaded once it changed), as the provider may publish the next timetable late: in December 2026 it dropped the next year from the feed a week before the change. Once its last day has passed the start screen says "Offline timetable ended Sat, Dec 12…" (shared `presentation/TimetableEnd.kt`). It's imported into a compact SQLite database (about 41 MB; ~69 MB with the current feed). A download you start yourself (and any retry) runs as a foreground job with a "Downloading timetable…" notification, so Android doesn't stop it after 10 minutes. A new feed only replaces the working timetable after checks: required files and columns present, stations and trips not empty, not more than half smaller than the current one, not already expired, and an intact database. A rejected feed keeps the old timetable, shows the reason in Settings, and isn't downloaded again automatically until its size changes. A feed that is only rejected for shrinking is accepted on the third "Download now", or once the current timetable has expired.
- The timetable result is shown **instantly**; live data replaces it as soon as it arrives (header: "Offline timetable · live data loading…"). Live requests have a hard 10 s deadline, so a weak signal never means a long spinner. The header always shows the source: "Live · 15:27" or "Offline timetable". If a refresh of live data fails, the old live result stays and is marked "not current".
- **Home-screen widget** ("Departures"): place as many as you like, each showing its own stop or route. It is live when possible and falls back to the timetable. It loads every 15 min while the screen is on (at most hourly while it is off) and via its ↻ button (with a spinner), and opens the app on that search when tapped. Departed buses drop off on the minute without any network use, and a failed update keeps the last rows and says so. Text stays at its base size (and respects the system font size); a bigger widget shows more rows as a scrolling list, and only a widget too small for the text shrinks it a little. At 1 row tall it shows the next bus very large plus "then …".
- The app reopens on your last search. You can star stops or From→To pairs and reach them with one tap.

- **Offline map** (Android, optional): Settings → Data → Offline map → Download stores South Tyrol (W 10.38, S 46.22, E 12.48, N 47.10; zoom 0–14, about 7,600 vector tiles plus fonts and icons) for the ride map, about 105 MB to download and 112 MB on the device (measured Dec 2026; the app estimates 110 MB). The data is OpenFreeMap's "liberty" map, © OpenMapTiles © OpenStreetMap contributors (the ⓘ on the map shows it, also offline). The download asks first: "Wi-Fi only" is on by default (on mobile data the dialog says so, and the download waits for Wi-Fi unless you untick it). It runs as a WorkManager foreground job ("Downloading offline map…" notification with progress and Pause), so it goes on when you leave Settings or the app; if the network goes, it stops and continues by itself when the network is back, keeping what it has. Settings shows progress, Pause/Cancel while downloading, Resume/Delete when paused, and the download date and size once complete, with Update and Delete. OpenFreeMap publishes a new map build about weekly; Update downloads the current build next to the map in use and replaces it only when complete (if the build hasn't changed it finishes at once without downloading). Delete removes the map and MapLibre's map cache and frees the space.
  - How: a MapLibre offline region (`OfflineTilePyramidRegionDefinition` of the ride map's own style URL, so fonts, icons and the shaded relief come along) in MapLibre's database. Without network the ride map loads a copy of the style whose vector source names the downloaded build's tile URLs directly (`files/offline-map/style.json`): the style's TileJSON is refreshed hourly whenever the map is used online and would soon point at a newer build that isn't on the device. Code: `app/.../map/` (`OfflineMaps`, `OfflineMapWorker`), `ui/OfflineMapCard.kt`, shared `core/OfflineMap.kt` (area, size estimate, pinned style, card state; tested in `OfflineMapTest`).
  - iOS: the iOS ride map is MapKit, which has no offline regions for its own map, so there is no offline map setting on iOS.
- **Walking instead**: when From and To are at most a 20 min walk apart, the connections start with a "Walk · 12 min · 798 m" row (EFA's own footpath journey with its street distance and way when online; offline an estimate, straight line × 1.3 at 80 m/min, shown with "~"; for "arrive by" with "leave by hh:mm"). Connections that do not get there at least 3 min sooner than walking (for "arrive by": let you leave at least 3 min later) are left out, and next to the walk "Later" (for "arrive by": "Earlier") only shows rows already loaded, as further pages cannot beat walking; when no bus does, the board says "Walking is quicker than any bus." Tapping the row opens the walk with its map. Logic: `presentation/Walk.kt` (tested in `WalkTest`, `WalkViewModelTest`).
- **Walks at the ends**: a journey may end (or start) on foot from a stop near the destination, as the official STA app plans it: Dorf Tirol → Meran Theaterplatz is "221 › 🚶 3 min" (bus to Rennweg, 174 m on foot), "direct", not 221 and a change at Meran station. Live: EFA's proximity footpaths (`ptOptionsActive=1&useProxFootSearch=1` in every trip request; EFA chooses the stops and radius, the `trIT…` walking limits change nothing for stops). Offline: the planner's walks at the ends (above). A walk is never a change; the details sheet shows it as "Walk · 3 min · 174 m → Meran, Theaterplatz" with EFA's way on the map.
- **Stops near me**: "Nearest stop" on the start screen and a "Nearby" list in the stop picker. One-shot location while the app is open; only stops with a departure in the next 24 h.
- **Service notices** from the live data (diversions, closed stops, strikes) as a collapsible card; affected departures get a ⚠.
- **Share as an image**: ⋮ → Share in the details sheet, and the Share button next to the star on the start screen (departure board or connections, with the line filter), send a picture (PNG, 1080 px wide) with the same content as text for the caption. The picture is always light, whatever the app's theme: it is looked at in other apps whose background the sender does not know. Content and words come from shared `presentation/ShareCard.kt` (tested in `ShareCardTest`); Android draws it with the plain Canvas (`ui/ShareImage.kt`, no composition needed, off the main thread) into `cache/share/` and shares it through a `FileProvider`; iOS draws it with SwiftUI's `ImageRenderer` (`Views/ShareImage.swift`).
- **Departure reminders**: "Remind me 5 min before" in the details sheet. Re-checks the live time, follows delays, announces cancellations, survives reboots. Uses `USE_EXACT_ALARM`; review this against the Play Store exact-alarm policy before publishing there.
- **Widget**: when you place it, pick a favourite, a recent stop, any stop via search, or "automatic" (first favourite, else last search); long-press → reconfigure. Live delays older than 30 min are labelled "Updated hh:mm" instead of "Live". On Android 15+ the widget picker shows a rendered preview.
- **Realtime extras** (from the südtirolmobil GTFS-RT feeds, no key needed):
  - *Tracked marking*: the timetable knows which trips the live feed controls. A tracked departure without a delay is on time; an untracked one due within 15 min shows "No live data" instead of looking punctual (not on boards for a chosen time).
  - *Platform changes*: "Platform 5 (instead of 3)" in the warning colour, on rows and in the stop list.
  - *Bus position*: in the details sheet, "Bus is 2 stops away" / "is at …" / "is heading to …" and a vehicle marker on the line; polled while the sheet is open.
  - *Stored alerts*: stop-level service alerts are kept on the device (and refreshed in the background) and shown under the stop in the picker, with "until <date>" when they end soon.
  - *Backup delays*: when the EFA live request fails, the offline timetable is shown with GTFS-RT delays applied ("Offline timetable · delays hh:mm"); the widget does the same.
  - **One-time re-download**: the offline timetable database format changed to carry the trip/route identifiers these features need, so the first start after updating downloads the timetable again (about 155 MB).
- **Languages**: German, Italian (stop names Italian-first), English.
- **Backups** contain only settings and favourites; the timetable is re-downloaded. Scheduled updates skip the 155 MB download when the feed size is unchanged.
- **Release signing**: `keystore.properties` (gitignored) points to `~/.config/postauto/release.jks`. Without it `assembleRelease`/`bundleRelease` fail ("keystore.properties missing: release builds must be signed with the release key"); the debug key is never used for release. CI passes `-Ppostauto.allowUnsignedRelease=true` to build an unsigned APK instead.

## Releases and in-app update

The sideloaded Android app updates itself from this repo's GitHub releases (About → Updates; a card on Home when one
is found). It asks `api.github.com/…/releases/latest` at most once a day while online (switch in About), downloads only
when you tap "Update", and installs through Android's package installer after these checks; any failure deletes the
file and says why:

- the APK's SHA-256 equals its line in the release's `SHA256SUMS` (no line = refused, fetched before the APK);
- same package name, higher `versionCode`, and the same signing certificate as the installed app.

Cut a release with `tools/release.sh vX.Y.Z` (after bumping the version fallbacks in `android/app/build.gradle.kts` and
`MARKETING_VERSION`/`CURRENT_PROJECT_VERSION` in `android/iosApp/project.yml`, and committing). It refuses a dirty tree,
a HEAD without a green CI run (python, build, macos, emulator), a tag that differs from versionName / MARKETING_VERSION
and a versionCode that did not increase; then it builds the APK and the Play bundle, checks them, and prints the
`gh release create` command without running it. CI builds the Play variant too and runs the device tests.

So every release needs:

- tag `v<versionName>` (e.g. `v0.5.0`; drafts and pre-releases are ignored), with a higher `versionCode`;
- the asset `postauto-<versionName>.apk`, signed with the same release key;
- the asset `SHA256SUMS` in `sha256sum` format (`sha256sum postauto-0.5.0.apk … > SHA256SUMS`).

0.4.0 has no updater: the first version with it must be installed by hand once. For a Play Store build pass
`-Ppostauto.selfUpdate=false`: no update check or UI, and no `REQUEST_INSTALL_PACKAGES` in the manifest
(`src/noSelfUpdate/AndroidManifest.xml`).

Testing locally (debug builds, same debug key): build the "new" APK with `-Ppostauto.versionCode=5
-Ppostauto.versionName=0.5.0`, serve it, a `SHA256SUMS` and a `latest.json` in the GitHub format from this machine,
then install the old one built with `-Ppostauto.updateUrl=http://localhost:8000/latest.json` and run
`adb reverse tcp:8000 tcp:8000` (debug builds allow plain HTTP to localhost and 10.0.2.2 only).

## Modules

| Module | What it is |
|---|---|
| `shared` | No UI toolkit. `core/` (GTFS import, offline queries, journey planner, EFA client), `data/` (timetable store, repository, prefs, reminders), `presentation/` (the view model, display values, a small bridge for Swift). Platform code in `androidMain` and `iosMain`; the `jvm` target only runs the fast test suite. |
| `shared/strings` | **The one source of every text** (Android XML, `values`, `values-de`, `values-it`). The app uses it as a resource folder; `:shared:generateIosStrings` writes the iOS String Catalogs (texts and the location prompt). |
| `app` | Android app: Jetpack Compose screens (`ui/`), `MainActivity`, WorkManager updates, exact-alarm reminders, Glance widget. |
| `iosApp` | SwiftUI app (XcodeGen `project.yml`); first-build steps in its README. |
| `buildSrc` | `XcStrings`: Android strings → Apple String Catalog. |

## Build

```sh
./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease      # minified (~3 MB)
./gradlew :shared:jvmTest           # all tests on the JVM (shared ones in commonTest + JVM-only ones in jvmTest)
./gradlew :app:testDebugUnitTest      # app JVM tests (widget model)
./gradlew :shared:connectedAndroidDeviceTest   # commonTest + androidDeviceTest on a running emulator/device
./gradlew :app:connectedDebugAndroidTest       # app device tests (bundled stop names)
./gradlew -p buildSrc test                     # String Catalog generator
./gradlew :shared:iosSimulatorArm64Test        # commonTest on the iOS simulator (Mac only)
./gradlew :shared:jvmTest --tests '*GtfsIntegrationTest*' -Dgtfs.zip=/path/to/sta-time-tables.zip
./gradlew :shared:jvmTest --tests '*EfaLiveSmokeTest*' -Defa.live=1   # hits the real live API

./gradlew :shared:generateIosStrings          # after editing shared/strings: refresh the iOS .xcstrings (a test fails if forgotten)
./gradlew :shared:compileKotlinIosArm64       # iOS Kotlin check; building the app needs a Mac (iosApp/README.md)
```

## Code map

- `shared/.../core/`: platform-free Kotlin.
  - `GtfsRt.kt` (GTFS-RT feeds: trip updates, vehicle positions, alerts; parser and client), `Realtime.kt` (matching feed data to departures and trips: tracked marking, backup delays, vehicle position), `GtfsImporter` loads a GTFS zip (own ZIP64-capable `ZipArchive`) into SQLite; `OfflineTimetable` runs departures, connections and trip stops; `JourneyPlanner` finds journeys with changes (Connection Scan Algorithm: 2 min to change, walks ≤ 400 m between rides, and at each end a walk from or to one of the 6 nearest stops within 500 m at the walking estimate; latest departure for each arrival).
  - `EfaClient`/`EfaParser` handle the live API over Ktor; `StationIndex` does German/Italian stop search (accent-insensitive); `ServiceCalendar` applies GTFS calendar rules; times are kotlinx-datetime in Europe/Rome.
- `shared/.../data/`: `TimetableStore` handles download, import and atomic swap; `Repository` decides live vs. offline; `AlertStore` keeps service alerts on the device and refreshes them with back-off; `Prefs` holds favorites and recents; `Reminders` plans reminders. Each platform supplies a `Platform` (folders, settings, language) and `ReminderAlarms`.
- `shared/.../presentation/`: `MainViewModel` (all screen logic), display values each UI puts into words (`countdownMinutes`, `DurationParts`, `DayKind`, `lineColorArgb` so a line has the same colour everywhere), `RealtimeText.kt` (decisions behind the realtime texts: no live data, platform change, vehicle line, alert end date). `iosMain` adds `IosApp` (entry point) and `Bridge`/typed `watch…` functions for Swift.
- `app/.../ui/`: Jetpack Compose with Material 3, dynamic colour (Android 12+) and dark mode.
- `iosApp/iosApp/`: SwiftUI views over an `@Observable` mirror of the view model.
- `app/.../map/`: the optional offline map (MapLibre offline region and its download job, see above).
- `app/.../update/`: in-app update (package checks, PackageInstaller session, result receiver); the check, download and state live in `shared/.../data/Updater.kt` and `core/AppUpdate.kt`.
- `app/.../widget/`: Glance widget (`DeparturesWidget`). Each widget's last data lives in its own Glance state (`WidgetModel`, unit-tested in `app/src/test`). `WidgetUpdateWorker` loads every 15 min or on demand; `WidgetTicker` sets a non-waking alarm for the next departure so departed rows drop off without a load. `app/.../data/UpdateWorker` runs the weekly background refresh.

## Refreshing bundled stop names

```sh
python3 ../sta.py update
python3 ../tools/harvest_names.py ../data/sta.sqlite shared/bundled/stations.tsv
```
