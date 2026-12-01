# postauto — Android

Next departures from your stop, and arrival times when you add a destination, for all of South Tyrol (STA: bus, train, cable car).
Live data with delays when online, and the on-device timetable when offline.

## How it works

| | Online | Offline |
|---|---|---|
| Departures from a stop | EFA live data (südtirolmobil backend), incl. delays and cancellations | GTFS timetable on the device |
| From → To | EFA trip planner, incl. changes | On-device planner, incl. changes and short walks between nearby stops |
| Stop list of a trip | EFA (for journeys) / timetable | Timetable |
| Stop search | Bundled German/Italian names (`assets/stations.tsv`) | same |

- The offline timetable is the official STA GTFS feed (CC0) from Open Data Hub. It downloads automatically on Wi-Fi the first time (about 70 MB, or tap "Download now"), then refreshes weekly through WorkManager. It's imported into a compact SQLite database of about 41 MB.
- The timetable result is shown **instantly**; live data replaces it as soon as it arrives (header: "Offline timetable · live data loading…"). Live requests have a hard 10 s deadline, so a weak signal never means a long spinner. The header always shows the source: "Live · 15:27" or "Offline timetable". If a refresh of live data fails, the old live result stays and is marked "not current".
- **Home-screen widget** ("Departures"): shows the first favourite, or the last search if there are no favourites. It is live when possible and falls back to the timetable, refreshes every 15 min and via its ↻ button, and opens the app on that search when tapped.
- The app reopens on your last search. You can star stops or From→To pairs and reach them with one tap.

- **Stops near me**: "Nearest stop" on the start screen and a "Nearby" list in the stop picker. One-shot location while the app is open; only stops with a departure in the next 24 h.
- **Service notices** from the live data (diversions, closed stops, strikes) as a collapsible card; affected departures get a ⚠.
- **Departure reminders**: "Remind me 5 min before" in the details sheet. Re-checks the live time, follows delays, announces cancellations, survives reboots. Uses `USE_EXACT_ALARM`; review this against the Play Store exact-alarm policy before publishing there.
- **Widget**: each widget shows a stop or route chosen when it is placed (or "automatic"); long-press → reconfigure.
- **Languages**: German, Italian (stop names Italian-first), English.
- **Backups** contain only settings and favourites; the timetable is re-downloaded. Scheduled updates skip the 70 MB download when the feed size is unchanged.
- **Release signing**: `keystore.properties` (gitignored) points to `~/.config/postauto/release.jks`; without it the release build falls back to the debug key.

## Build

```sh
./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease      # minified, debug-signed (~2 MB)
./gradlew :app:testDebugUnitTest    # JVM tests (parser, calendar, search, offline queries)
./gradlew :app:testDebugUnitTest --tests '*GtfsIntegrationTest*' -Dgtfs.zip=/path/to/sta-time-tables.zip
```

## Code map

- `core/`: plain Kotlin with no Android dependencies, tested on the JVM.
  - `GtfsImporter` loads a GTFS zip into SQLite; `OfflineTimetable` runs departures, connections and trip stops; `JourneyPlanner` finds journeys with changes (Connection Scan Algorithm: 2 min to change, walks ≤ 400 m, latest departure for each arrival).
  - `EfaClient`/`EfaParser` handle the live API; `StationIndex` does German/Italian stop search; `ServiceCalendar` applies GTFS calendar rules.
- `data/`: Android glue. `TimetableStore` handles download, import and atomic swap; `Repository` decides live vs. offline; `Prefs` holds favorites and recents; `UpdateWorker` runs the background refresh.
- `widget/`: Glance widget (`DeparturesWidget`) and its 15-minute `WidgetUpdateWorker`.
- `ui/`: Jetpack Compose with Material 3, including dynamic colour and dark mode. UI language is German or English depending on the device.

## Refreshing bundled stop names

```sh
python3 ../sta.py update
python3 ../tools/harvest_names.py ../data/sta.sqlite app/src/main/assets/stations.tsv
```
