# postauto: developer guide

Kotlin Multiplatform with native UIs. The data layer, offline timetable, journey planner and view model are shared
Kotlin. Android draws them with Jetpack Compose (Material 3), iOS with SwiftUI. Android is the main target; the iOS app
needs a Mac for its first build ([`iosApp/README.md`](iosApp/README.md)).

## How it works

| | Online | Offline |
|---|---|---|
| Departures | EFA live data with delays and cancellations | GTFS timetable on the device |
| From → To | EFA trip planner | On-device planner (changes, walks between and at the ends) |
| Delays when EFA fails | GTFS-RT trip updates applied to the timetable | – |
| Map | OpenFreeMap tiles | Optional MapLibre offline region |

- **Timetable**: the STA GTFS feed is imported into SQLite and swapped in atomically, and only if it passes the
  checks: files and columns present, not empty, not expired, not under half the size of the current one. A rejected
  feed keeps the old timetable and isn't downloaded again until it changes. Weekly refresh, daily while the timetable
  ends within 10 days.
- **Live first, never slow**: the timetable answer shows at once, and live data replaces it within a 10 s deadline.
- **Widget** (Glance): loads every 15 min while the screen is on, drops departed rows with a non-waking alarm, and
  never shows a blank board when a load fails. Text stays at base size; a bigger widget shows more rows.

## Modules

| Module | |
|---|---|
| `shared` | `core/` GTFS import, queries, planner, EFA and GTFS-RT clients · `data/` store, repository, prefs, reminders · `presentation/` view model and display values |
| `shared/strings` | The one source of every text (en, de, it); `:shared:generateIosStrings` writes the iOS catalogs |
| `app` | Compose UI, Glance widget, WorkManager jobs, reminders, offline map, in-app update |
| `iosApp` | SwiftUI app (XcodeGen) |
| `buildSrc` | Android strings → Apple String Catalog |

## Build and test

```sh
./gradlew :app:assembleDebug                  # debug APK
./gradlew :shared:jvmTest :app:testDebugUnitTest :app:lintRelease   # what CI runs
./gradlew :shared:connectedAndroidDeviceTest :app:connectedDebugAndroidTest   # on a device/emulator
./gradlew -p buildSrc test
./gradlew :shared:generateIosStrings          # after editing shared/strings (a test catches it if forgotten)
./gradlew :shared:compileKotlinIosArm64       # iOS Kotlin check
```

Opt-in: `--tests '*GtfsIntegrationTest*' -Dgtfs.zip=…` (a real feed), `--tests '*EfaLiveSmokeTest*' -Defa.live=1`
(the live API). From the repo root: `python3 -m unittest discover -s tests`.

## Release

```sh
# bump versionCode/versionName in app/build.gradle.kts and MARKETING_VERSION/CURRENT_PROJECT_VERSION in iosApp/project.yml, commit
tools/release.sh v0.5.6
```

The script refuses a dirty tree, a HEAD without a green CI run (while Actions is off, `POSTAUTO_RELEASE_LOCAL_CI=1`
runs the python and build checks locally instead), versions that disagree with the tag and a versionCode
that didn't go up. It then builds the signed APK and the Play bundle (`-Ppostauto.selfUpdate=false`: no updater, no
`REQUEST_INSTALL_PACKAGES`), checks them and prints the publish commands.

The in-app updater installs a release only if it has:

- tag `v<versionName>` (drafts and pre-releases are ignored) and a higher `versionCode`;
- `postauto-<versionName>.apk`, signed with the release key (`keystore.properties` → `~/.config/postauto/release.jks`;
  without it release builds fail, and the debug key is never used);
- `SHA256SUMS` in `sha256sum` format, containing the APK's line.

To test an update locally, serve a newer debug build (`-Ppostauto.versionCode=… -Ppostauto.versionName=…`) with its
`SHA256SUMS` and a `latest.json`, then install the old build made with
`-Ppostauto.updateUrl=http://localhost:8000/latest.json` and run `adb reverse tcp:8000 tcp:8000`.

Before publishing on Play: review `USE_EXACT_ALARM` (departure reminders) against the exact-alarm policy.

## Refreshing bundled stop names

```sh
python3 ../sta.py update
python3 ../tools/harvest_names.py ../data/sta.sqlite shared/bundled/stations.tsv
```
