# postauto for iOS (SwiftUI)

> **Built and running on an iPhone 14** (Xcode, free Apple ID). The widget and the Live Activity need the App Group,
> so a paid developer account on a device; on the simulator (ad-hoc signed) both work: see the checklist at the end.

Native SwiftUI screens over the shared Kotlin code in `../shared`: the view model, live data, offline timetable,
journey planner, favourites and reminder planning all live there. Swift only draws and forwards taps.

| File | What |
|------|------|
| `iosApp/PostautoApp.swift`, `ContentView.swift` | App entry; navigation follows the view model's `screen` |
| `iosApp/Model/AppModel.swift` | `@Observable` mirror of the view model's flows (typed `watch…` functions from Kotlin) |
| `iosApp/Model/Locator.swift` | One CoreLocation fix → `vm.locate(lat:lon:pickFor:)` |
| `iosApp/Model/Texts.swift` | Words for the shared values (countdown, durations, day names) via `L("key")` |
| `iosApp/Views/*` | Home, stop picker, details sheet, settings, time picker, rows |
| `iosApp/Model/HomeWidgets.swift` | Writes the widget's JSON (built in Kotlin) to the App Group; starts/updates/ends Live Activities |
| `Widgets/*` | Widget extension (does **not** link the Kotlin framework): departures widget, Live Activity views |
| `Common/*` | In both targets: App Group id, `RideAttributes` (the Live Activity's data), `BoardLink` (`postauto://board?from=…&to=…`, the widget's and Live Activity's taps), `WidgetChoice` (the widget's favourite setting) |
| `Entitlements/*` | App Group `group.app.postauto` for the app and the widget extension |
| `iosApp/Localizable.xcstrings`, `InfoPlist.xcstrings` | **Generated** from `../shared/strings` by `./gradlew :shared:generateIosStrings` — edit the XML there (a buildSrc test fails when they are out of date) |
| `iosApp/Assets.xcassets` | App icon and About logo, **rendered** from the Android launcher icon by `python3 iosApp/Icon/make_icon.py` (run from `android/` after changing `ic_launcher_foreground.xml`) |
| `UITests/*` | Launch smoke test on the simulator (CI): the app starts, Home shows, a stop can be picked |
| `project.yml` | XcodeGen project (the `.xcodeproj` is generated, not committed) |
| `make_free_project.py` | Writes the local `project.free.yml` (free Apple ID: no widget, no App Group) from `project.yml` |

## Build (Mac with Xcode 16 or later, JDK 25)

1. `brew install xcodegen`, then in this folder: `xcodegen` → opens as `postauto.xcodeproj`.
2. Set your signing team (target *postauto* → *Signing & Capabilities*).
   With a free Apple ID: `python3 make_free_project.py free1a2b3c` (any suffix of your own for the bundle id;
   later runs reuse it), then `xcodegen --spec project.free.yml` → `postauto-free.xcodeproj`, without the widget.
   Run it again after every change to `project.yml`.
3. Build for an iOS 17+ simulator. The pre-build script runs `./gradlew :shared:embedAndSignAppleFrameworkForXcode`
   (JDK 25 must be on Xcode's `PATH`, or set `JAVA_HOME` in the script). `xcodebuild test -scheme postauto`
   runs the UI smoke test.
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
- **Notification tap**: tapping a reminder opens its stop's board; a disruption alert, its favourite's.
- **Details**: tapping a departure opens a half-height sheet (drag up for full height) with the stops and a line in
  the line's colour; "Remind me 5 min before" asks for notification permission, then shows "Reminder set".
  A reminder also shows as a banner while postauto is open.
- **Time**: "Departure time" opens a calendar/time picker; "Now" resets.
- **Settings**: offline timetable status, "Update now" with progress, about text.
- **Languages**: switch the iPhone to German or Italian — every text should follow.
- **Dark mode** and **Dynamic Type** (Settings → Accessibility → Larger Text) should look right without changes.

## How it differs from Android

- **Reminders** are one local notification at departure minus the lead time. iOS gives no way to wake the app at a
  chosen moment to check live data, so the notification moves with a delay only when the app learns of it: the
  departure board on screen, or a background refresh (best effort, see below). Android re-checks live data shortly
  before every reminder.
- **Timetable updates** run when the app starts, comes back to the foreground or Wi-Fi returns (if missing or older
  than 6 days), and from Settings → "Update now" / Home → "Download now". The automatic ones wait for Wi-Fi (not
  on mobile data, a hotspot or in Low Data Mode), as Android's default; the buttons use any network. A download
  runs in a background task (about 30 s more after leaving the app); if iOS stops it, the next one resumes it.
  There is no Wi-Fi-only switch.
- **Background App Refresh** (`BackgroundRefresh.swift`) checks live times of reminders due within 90 minutes
  (asked for 20 minutes before the first one rings), **disruption alerts** (Settings; about hourly) and, while a
  widget is on a screen, the **widgets' rows** (about every half hour). iOS
  decides when, and never after the app was swiped away or with Background App Refresh off. Android uses exact
  alarms and WorkManager. Debug a run in Xcode: pause, then `e -l objc -- (void)[[BGTaskScheduler sharedScheduler]
  _simulateLaunchForTaskWithIdentifier:@"app.postauto.refresh"]`.
- **Widget** (home screen: small, medium; Lock Screen: rectangular, inline, circular): shows a favourite chosen in
  its settings (long-press → Edit Widget), or "Automatic": the first favourite, else the last search, like
  Android's automatic choice. It does not fetch by itself: the app writes its data (launch, return to the
  foreground, favourites or widgets change, a background refresh, and whenever the board on screen is a widget's
  favourite). Between, it counts down from what it has and asks to open the app when the rows ran out or the
  data is over 6 hours old. A newly chosen favourite shows "open postauto" until the app has loaded it.
- **Taps**: the widget and a Live Activity open their board (`postauto://board?…`), a reminder or disruption
  notification the board of its stop or favourite, as on Android.
- **Reminders are Time Sensitive** (they break through a Focus): the app's entitlement, so a paid account; the
  free project (`make_free_project.py`) leaves it out with the App Group, and reminders arrive as usual there.
- **Live Activity** (iOS only): a ride with a departure reminder shows on the lock screen and in the Dynamic Island.
  Its time follows live data only while the app is open (no push server).

## First build checklist: widget and Live Activity

Checked on the iPhone 18 Pro simulator (iOS 27.2), not yet on a device (that needs the App Group, so a paid account).
On the simulator, build ad-hoc signed so the App Group works: `xcodebuild build -scheme postauto -destination
'platform=iOS Simulator,name=iPhone 18 Pro' CODE_SIGN_IDENTITY=- CODE_SIGN_STYLE=Manual DEVELOPMENT_TEAM=`.
Seen working there: the snapshot in the App Group, small and medium widget with live rows, tapping the widget
opens the board, the Live Activity on the lock screen and in the Dynamic Island. On the Mac:

1. `xcodegen` again: the project now has a second target, **PostautoWidgets** (app extension, embedded in the app).
2. *Signing & Capabilities*: set your team for **both** targets (`postauto` and `PostautoWidgets`).
3. App Group: register `group.app.postauto` in the developer account and enable *App Groups* with it on **both**
   App IDs (`app.postauto` and `app.postauto.widgets`); automatic signing usually does this from
   `Entitlements/*.entitlements`. With a different bundle id prefix, change the group in both entitlements files
   and in `Common/AppGroup.swift`.
4. Push Notifications are **not** needed: Live Activities are started and updated by the app only.
5. Widget: run the app once (it writes the snapshot), set a favourite, then add the *postauto* widget (small and
   medium) on the home screen, and on the Lock Screen. Edit Widget → Favorite: pick another favourite; back in the
   app and out again, the widget shows it. Tapping the widget opens that board. Check: rows drop off as buses leave, minutes count down, the footer says
   "Live · hh:mm" or "Offline timetable", and with no favourite it says to search a stop. Debug the extension with
   the *PostautoWidgets* scheme (Xcode asks which app hosts it: choose the home screen).
6. Live Activity: open a departure at least 6 minutes away, tap "Remind me" → the activity appears on the lock
   screen and in the Dynamic Island (iPhone 14 Pro or later, or the simulator). Pull to refresh the board with a
   delayed bus → the countdown and "+n" follow. Removing the reminder ends it; a minute after departure it says
   "Departed" and goes away the next time the app is opened. Settings → postauto → Live Activities off: nothing
   starts.
7. German and Italian: the widget uses the app's `Localizable.xcstrings` (in both targets), so it follows the
   phone's language too.

Still open:
- On a device: the same, with a paid account (App Group on both App IDs).
- The Dynamic Island's compact countdown ("20 Minuten", iOS 18+) is scaled down to fit its 56 pt; iOS 17 shows
  a minutes:seconds timer there.
- Reinstalling the app ends its Live Activities, and `RideActivities.sync()` does not start one again for the
  same reminder (it takes it for swiped away): turn the reminder off and on to get a new one.
