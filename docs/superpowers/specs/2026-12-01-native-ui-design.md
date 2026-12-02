# postauto: KMP + native UI — design

Date: 2026-12-01 · Status: awaiting approval

## Intent

The user wants the iOS app to **look and feel like a native iPhone app**, not a Material app running on iOS.
They chose to go native on every platform (approach B below): Android with Jetpack Compose in the Android
module, iOS with SwiftUI, and Kotlin Multiplatform shared only below the UI. Desktop is dropped.

## Goals

- iOS: SwiftUI screens using system components and conventions — `NavigationStack`, `List`, `.searchable`,
  `.sheet` with detents, `Form` for settings, SF Symbols, system fonts/Dynamic Type, swipe-back, dark mode.
- Android: unchanged for the user — same screens, same behaviour, same look (Material 3, dynamic colour),
  widget and reminders as today. Existing installs keep favourites, recents, last search, timetable and
  reminders (same preference names and keys, same database location).
- One source of behaviour: every decision (what to load, live vs. offline, refresh, favourites, reminders,
  countdowns, transfers, problems) stays in shared Kotlin. Native UIs only render state and forward taps.
- One source of texts: German, Italian, English written once; each platform gets them in its own format.

## Non-goals

- Desktop app (removed; can return later on the same shared core).
- New features or redesigns of any screen.
- iOS widget, Live Activities, background refresh (possible later, natively).
- Publishing to App Store / Play Store.

## Anti-goals (a failure even if it "works")

- Android looks or behaves differently from 0.3.0, or loses user data on update.
- Logic re-implemented in Swift (time maths, live/offline choice, reminder planning) — it would drift.
- iOS UI that imitates Material (FABs, Material chips, Roboto) instead of iOS idioms.
- Hand-maintained duplicate string files that can drift between platforms.

## Constraints

- No Mac here: Swift/SwiftUI cannot be compiled or run on this Linux host. The iOS UI is delivered
  written-but-unbuilt, with a first-build checklist; Kotlin iOS code must still compile for iosArm64 and
  iosSimulatorArm64 (`kotlin.native.enableKlibsCrossCompilation`).
- Latest stable versions everywhere (user preference). Kotlin 2.4.21, AGP 9.5.3, Gradle 9.9.3, JDK 25.
- Android minSdk 26, targetSdk 37; version 0.4.0 (versionCode 4).
- iOS deployment target **iOS 17** (user's choice): `@Observable`, `ContentUnavailableView`, `NavigationStack`
  and `.presentationDetents` are used without fallbacks. `iosApp/README.md` (currently "iOS 15") is updated.
- Release signing via the existing `keystore.properties`; never commit keystore files.
- Work on a branch; finish by merging locally into main (standing user preference).

## Approaches considered

- **A. Native iOS only, keep Compose Multiplatform for Android/desktop.** Least work; Android unchanged.
  Not chosen: the user wants native everywhere.
- **B. Native on every platform (chosen).** Android Jetpack Compose in the app module, SwiftUI on iOS,
  shared module without any UI toolkit. Desktop dropped (user's choice) because Kotlin has no native
  desktop UI; keeping a Compose desktop copy would mean three UIs.
- **C. Compose Multiplatform with Cupertino-styled widgets.** Cheapest but only imitates iOS; fails the goal.

## Architecture

```
shared (KMP: android, iosArm64, iosSimulatorArm64, jvm[tests only])
  core/        unchanged  (GTFS, offline timetable, planner, EFA client, search)
  data/        unchanged  (TimetableStore, Repository, Prefs, Reminders, Platform, ReminderAlarms)
  presentation/  MainViewModel + UiState, Screen, Details, NearbyState, PickTarget, Problem  (moved from ui/)
                 + display helpers that return *data*, not text (minutes until, duration parts, day kind)
  iosMain/     IosPlatform, IosReminderAlarms (exist), Swift-facing bridge (observe flows, call suspend funcs)
app (Android)  ui/ Jetpack Compose screens (moved from shared/ui, R.string/R.plurals), AndroidLocator,
               permissions, dynamic colour, widget, WorkManager, alarms — as today
iosApp         SwiftUI app (Xcode project files + Swift sources), CoreLocation, notification permission
strings        one source → Android res (values, -de, -it) + iOS String Catalog (Localizable.xcstrings)
```

### Shared module

- Remove Compose Multiplatform from `shared`: no compose/kotlin-compose plugins, no CMP libraries, no
  `composeResources`. The view model base class comes from AndroidX `androidx.lifecycle:lifecycle-viewmodel`
  (multiplatform, has iOS targets) at the catalog's `lifecycle` version.
- `MainViewModel` keeps its public API. Two changes:
  - Location: the UI obtains coordinates natively and calls `vm.locate(lat, lon, pickFor)` /
    `vm.locationUnavailable()`; the `Locator` interface leaves shared code (Swift cannot implement a
    Kotlin `suspend` interface cleanly).
  - `AppActions` stays (Android: WorkManager/widgets; iOS: download in the app scope).
- Display helpers in shared return values, not strings: e.g. `countdownMinutes(now, t): Long?`
  (null = beyond 60 min), `DurationParts(hours, minutes)`, `DayKind { TODAY, TOMORROW, OTHER }`. Each UI
  turns them into words with its own strings. Date *formatting* is native (Android `DateTimeFormatter`,
  iOS `Date.FormatStyle`).
- `stations.tsv` (bundled stop names) moves to a plain resource each platform packages itself:
  Android `assets/`, iOS app bundle; `Platform.bundledStations()` reads it (Android: assets; iOS:
  `NSBundle.mainBundle.pathForResource`).
- The `jvm()` target stays **only** to run the fast JVM test suite; `DesktopPlatform`, `DesktopDirs` and
  the `desktopApp` module are deleted.

### Swift bridge (iosMain)

Hand-written and small, no SKIE/KMP-NativeCoroutines (they lag new Kotlin releases; user wants latest):
- `fun <T> StateFlow<T>.watch(onEach: (T) -> Unit): Closeable` — Swift wraps each view-model flow in an
  `@Observable` Swift class (`ViewModelStore`) that updates on the main thread and cancels on deinit.
- Swift cannot create Kotlin `suspend` lambdas, so suspend calls get Kotlin-side callback wrappers in iosMain,
  e.g. `fun MainViewModel.searchAsync(q: String, onResult: (List<Station>) -> Unit): Closeable` (builder's call).
- Kotlin sealed/enums are used from Swift as classes (`if let p = screen as? ScreenPicker`); the bridge may
  add small Swift-friendly accessors where that is awkward.
- `MainViewController.kt` (Compose entry) is deleted; iOS starts from a Swift `@main App` that creates the
  graph through a Kotlin factory (`IosAppGraph.create()`), runs `repository.init()` and the start-up update.

### Android UI

- Move `shared/.../ui/*` screens into `app/src/main/java/app/postauto/ui/` as Jetpack Compose with the
  androidx Compose BOM (latest stable), `R.string`/`R.plurals`, `androidx.activity` back handling, and the
  existing `AndroidLocator`/permission code (moved back from shared androidMain).
- Visual result must match 0.3.0 screen for screen (same composables, same theme, same icons).
- Widget and notifications switch back to `R.string` (they read the generated Android resources).
- The widget-only strings now in `app/src/main/res/values*/strings.xml` join the single string source; the
  generator writes to a generated res directory, so no hand-written Android strings file remains (builder's call).

### iOS UI (SwiftUI)

Screens mirror Android's content, in iOS idiom:
- **Home**: `NavigationStack`; From/To fields as tappable rows (swap button), time picker
  (`DatePicker` in a sheet), star for favourites (toolbar). Below: departures or connections in a
  `List` (inset grouped), section header showing source ("Live · 15:27" / "Offline timetable · until …"),
  service notices as a collapsible section, pull-to-refresh (`.refreshable`), "Later" row to load more,
  empty state with `ContentUnavailableView`.
- **Stop picker**: pushed view with `.searchable`; sections Nearby (with distance), Favourites, Recent.
- **Details**: `.sheet` with `.presentationDetents([.medium, .large])`; stop list per leg with times and
  delays; reminder button ("Remind me 5 min before") using the notification permission flow.
- **Settings**: `Form` — offline timetable status, "Update now" with progress, about text.
- Line badges keep the line colours from shared/Android (`lineColor`) so the product reads as one.
- Location via CoreLocation (`CLLocationManager`, when-in-use), notifications via
  `UNUserNotificationCenter` permission; reminders scheduling stays in Kotlin `IosReminderAlarms`, which reads
  its notification texts from the app's String Catalog via `NSBundle.mainBundle.localizedStringForKey`
  (builder's call; replaces the Compose resources it uses today).

### Strings — one source

- Source of truth: `shared/strings/strings.xml`, `strings-de.xml`, `strings-it.xml` (Android XML format incl.
  plurals and positional placeholders).
- Gradle task `generateStrings` (in `buildSrc` or the shared build script):
  - writes Android `app/src/main/res/values*/strings.xml` (generated, git-ignored) — or the app build
    consumes them via a generated res source directory;
  - writes `iosApp/iosApp/Localizable.xcstrings` (JSON String Catalog, committed so Xcode works without
    running Gradle first), mapping `%1$s`→`%1$@`, `%1$d`→`%1$lld`, plurals → `variations.plural`.
- A JVM test checks the generator: placeholders, plurals, all three languages, escaping.

## Testing and verification

- Keep all current tests green (commonTest 51 on JVM + Android device; jvmTest; androidDeviceTest import).
- Add commonTest tests for the moved display helpers and the new `locate(lat, lon)` path.
- Android: emulator pass of every screen (de/it/en, dark), upgrade 0.3.0 → 0.4.0 keeps data, widget,
  reminder fires, offline with HTTPS blocked; screenshots compared side by side with 0.3.0 (baseline: current
  `main`, versionName 0.3.0).
- iOS: Kotlin `compileKotlinIos*` and `compileTestKotlinIos*` green; Swift sources unbuilt — README gets a
  first-build checklist (Xcode setup, Info.plist keys, what to look at on each screen).
- Final whole-branch review by a fresh reviewer, one fix pass, merge locally.

## Left to the builder

File layout inside `app/ui` and `iosApp`, exact Swift view decomposition, generator implementation details,
order of work, and the Xcode project creation approach (hand-written `project.pbxproj` vs. XcodeGen
`project.yml` — prefer XcodeGen if it keeps the project reviewable, with the README saying how to run it).
