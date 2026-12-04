# postauto for iOS (SwiftUI)

> **Unbuilt.** The Swift code was written on Linux, where Swift for iOS cannot be compiled. The Kotlin side
> compiles for `iosArm64` and `iosSimulatorArm64`; the first Xcode build is the first time the Swift is compiled.
> Expect a handful of small compile fixes (most likely: a Kotlin name as Swift sees it). See the checklist below.

Native SwiftUI screens over the shared Kotlin code in `../shared`: the view model, live data, offline timetable,
journey planner, favourites and reminder planning all live there. Swift only draws and forwards taps.

| File | What |
|------|------|
| `iosApp/PostautoApp.swift`, `ContentView.swift` | App entry; navigation follows the view model's `screen` |
| `iosApp/Model/AppModel.swift` | `@Observable` mirror of the view model's flows (typed `watch…` functions from Kotlin) |
| `iosApp/Model/Locator.swift` | One CoreLocation fix → `vm.locate(lat:lon:pickFor:)` |
| `iosApp/Model/Texts.swift` | Words for the shared values (countdown, durations, day names) via `L("key")` |
| `iosApp/Views/*` | Home, stop picker, details sheet, settings, time picker, rows |
| `iosApp/Localizable.xcstrings`, `InfoPlist.xcstrings` | **Generated** from `../shared/strings` by `./gradlew :shared:generateIosStrings` — edit the XML there (a buildSrc test fails when they are out of date) |
| `project.yml` | XcodeGen project (the `.xcodeproj` is generated, not committed) |

## First build (Mac with Xcode 16 or later, JDK 25)

1. `brew install xcodegen`, then in this folder: `xcodegen` → opens as `postauto.xcodeproj`.
2. Set your signing team (target *postauto* → *Signing & Capabilities*).
3. Build for an iOS 17+ simulator. The pre-build script runs `./gradlew :shared:embedAndSignAppleFrameworkForXcode`
   (JDK 25 must be on Xcode's `PATH`, or set `JAVA_HOME` in the script).
4. After the first build, `git status` should show no change to the two `.xcstrings` files (keys are marked
   "manual", so Xcode does not rewrite them).
5. If Swift reports an unknown Kotlin name: open `Shared.h` from the built framework
   (`../shared/build/xcode-frameworks/…/Shared.framework/Headers`) and use the name it shows. The Swift-facing
   API is deliberately small: `IosApp`, `MainViewModel` and its `watch…` functions, `LocationKt.locationStep`, and `Bridge`
   (`shared/src/iosMain/kotlin/app/postauto/presentation/SwiftBridge.kt`).

## What to check on the device

- **Home**: large title "postauto", grouped list. "From" opens the stop picker; with a stop chosen, departures
  appear (offline timetable first, then "Live · hh:mm" in the section header). Pull to refresh works; "Later"
  loads more; the star in the toolbar saves a favourite.
- **Stop picker**: search bar always visible, results while typing (a spinner while a search runs); "Nearby" asks
  for location once (the prompt in the phone's language), then lists stops with distances ("1,4 km" in
  German/Italian). After a refusal, tapping it opens postauto's Settings page; coming back with location allowed
  shows the stops. Swiping back from the edge returns home; the picker keeps its content while it slides away.
- **Details**: tapping a departure opens a half-height sheet (drag up for full height) with the stops and a line in
  the line's colour; "Remind me 5 min before" asks for notification permission, then shows "Reminder set".
  A reminder also shows as a banner while postauto is open.
- **Time**: "Departure time" opens a calendar/time picker; "Now" resets.
- **Settings**: offline timetable status, "Update now" with progress, about text.
- **Languages**: switch the iPhone to German or Italian — every text should follow.
- **Dark mode** and **Dynamic Type** (Settings → Accessibility → Larger Text) should look right without changes.

## How it differs from Android

- **Reminders** are one local notification at departure minus the lead time. iOS gives no way to wake the app at a
  chosen moment to check live data, so a delayed bus is not followed (Android re-checks and shifts the reminder).
- **Timetable updates** run when the app starts or comes back to the foreground (if missing or older than 6 days)
  and from Settings → "Update now".
  There is no background download, so there is no Wi-Fi-only switch.
- **Disruption alerts** (Settings) use Background App Refresh: iOS decides when (about hourly at best, never
  after the app was swiped away or with Background App Refresh off). Android checks hourly with WorkManager.
  Debug a run in Xcode: pause, then `e -l objc -- (void)[[BGTaskScheduler sharedScheduler]
  _simulateLaunchForTaskWithIdentifier:@"app.postauto.disruptions"]`.
- No home-screen widget.
