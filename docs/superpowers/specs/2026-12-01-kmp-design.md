# postauto → Kotlin Multiplatform + Compose Multiplatform

Approved 2026-12-01 ("Go" on the proposed plan). Targets: **Android, iOS, Desktop (JVM)**.

## Why
One code base for the timetable logic and the UI, so postauto can run on an iPhone and on the desktop
without rewriting the offline planner, the live/offline logic or the screens.

## Goals
- The Android app keeps everything it has: same package/applicationId, signing key, behaviour, widget,
  reminders, nearby stops, three languages. Every stage leaves Android building and tests green.
- Shared module holds core (GTFS import, CSA planner, EFA client/parser, models), data (repository,
  timetable store, settings, reminder logic) and the whole Compose UI incl. strings (de/it/en).
- Desktop app is fully built and tested here (Linux), same UI in a window.
- iOS code compiles as far as Linux allows (klib cross-compilation); an `iosApp` entry point is provided.

## Non-goals
- No new features, no UI redesign. No web target.
- iOS widget / iOS background refresh. Desktop reminders, desktop location.

## Anti-goals
- Android getting worse (slower start, bigger APK by more than a few MB, lost data paths, regressions).
- Two copies of logic (one per platform) for anything that can be shared.

## Constraints
- Build host is Linux: iOS cannot be linked, run or signed here. iOS stays **untested** and is labelled so.
- Kotlin 2.4.21, AGP 9.5.3, Gradle 9.9.3, JDK 25 stay. AGP 9 requires `com.android.kotlin.multiplatform.library`
  for the shared module.

## Approaches considered
1. **Shared module + thin platform apps (chosen).** `shared` (KMP library: androidLibrary, jvm, iosArm64,
   iosSimulatorArm64) with commonMain for nearly everything; `app` stays the Android application
   (Activity, widget, alarms, WorkManager, location); `desktopApp` (JVM, Compose Desktop); `iosApp` (Swift entry).
   Keeps the Android-only parts where they are and lets the widget keep using the shared repository.
2. Single `composeApp` module with all targets (wizard default). Fewer modules, but under AGP 9 an Android
   *application* cannot live in a KMP module, so it would need a split anyway.
3. Share only core, keep native UIs per platform. Rejected: the user asked for Compose Multiplatform, and the UI is
   40 % of the code.

## Decisions (the how)
| Concern | Android today | Shared replacement |
|---|---|---|
| SQLite | `android.database` (+ JDBC in tests) | `androidx.sqlite` `SQLiteDriver` behind the existing `Sql` interface. Android uses `AndroidSQLiteDriver` (no native lib in APK), JVM/iOS `BundledSQLiteDriver`. Tests use the same code path as production. |
| HTTP | `HttpURLConnection` | Ktor client (OkHttp on Android, Java engine on desktop, Darwin on iOS); EFA calls become `suspend`. |
| Files / zip | `java.io`, `java.util.zip.ZipFile` | Okio (`FileSystem.SYSTEM`, `openZip`). |
| Time | `java.time` | kotlinx-datetime (`LocalDateTime`, `TimeZone.of("Europe/Rome")`) and `kotlin.time`. |
| Text folding | `java.text.Normalizer` | Small own diacritics table (German/Italian/Ladin letters). |
| Settings | `SharedPreferences` | multiplatform-settings; on Android backed by the **same** `SharedPreferences` files, so stored data and backup rules stay valid. |
| Strings | Android `res/values*` | Compose resources (`composeResources/values{,-de,-it}`); Android keeps only what the system reads (app/widget names, widget, notification texts). |
| ViewModel | `AndroidViewModel` | Multiplatform `ViewModel` with injected services. |
| Icons | material-icons-core + own vectors | Own `ImageVector`s only (icons-core is not maintained for CMP). |
| Platform services | direct Android calls | Interfaces in commonMain (`Locator`, `ReminderScheduler`, `Connectivity`, `TimetableScheduler`, `AppDirs`), implemented per platform and passed in. A missing capability hides its UI (desktop: no nearby, no reminders). |
| Reminders | all in `Reminders.kt` | Store + decision (`ReminderPlan`, live re-check) shared; alarms + notifications per platform. iOS: local notification at planned − lead (no live re-check). |
| Background timetable update | WorkManager | Android keeps WorkManager; desktop/iOS check staleness at start. |
| Widget | Glance | Stays in `app`, unchanged, uses the shared repository. |

## Testing
- Existing 63 tests move to `shared` (commonTest where possible, jvmTest for the real-GTFS integration test)
  and keep passing; they now run against the real `androidx.sqlite` driver.
- Android: build, lint, install on the API 35 emulator and re-run the main flows.
- Desktop: run the app, screenshot departures / connections / offline mode.
- iOS: `compileKotlinIosArm64` via klib cross-compilation if the toolchain allows it on Linux.

## Left to the builder
File-by-file moves, exact Gradle wiring, the order inside each stage.
