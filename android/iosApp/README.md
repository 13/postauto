# postauto for iOS

> **Untested.** This code compiles for `iosArm64` and `iosSimulatorArm64` on Linux, but it has never been
> linked, run or signed — that needs a Mac with Xcode. Expect a few rough edges on first run.

The whole app (screens, data, offline timetable) lives in `../shared`. This folder only holds the SwiftUI
shell that shows `MainViewController()` from the `Shared` framework.

## Setting up the Xcode project (once)

1. In Xcode: *File → New → Project → iOS App*, product name `postauto`, interface SwiftUI, language Swift,
   saved into this folder (`android/iosApp`). Replace the generated `*App.swift` and `ContentView.swift`
   with the two files in `iosApp/`.
2. *Target → Build Phases → +  New Run Script Phase*, moved **above** "Compile Sources":
   ```sh
   cd "$SRCROOT/.."
   ./gradlew :shared:embedAndSignAppleFrameworkForXcode
   ```
   Uncheck "Based on dependency analysis". Set *Build Settings → User Script Sandboxing* to **No**.
3. *Build Settings*:
   - Framework Search Paths: `$(SRCROOT)/../shared/build/xcode-frameworks/$(CONFIGURATION)/$(SDK_NAME)`
   - Other Linker Flags: `-framework Shared`
4. *Info* (Info.plist), add:
   - `NSLocationWhenInUseUsageDescription` = "Shows the stops near you."
   - `CADisableMinimumFrameDurationOnPhone` = `YES` (smooth 120 Hz scrolling)
5. Deployment target iOS 15 or later. Build and run on a simulator or device. A JDK (25) must be on the
   `PATH` Xcode uses, or set `JAVA_HOME` in the run script.

## How it differs from Android

- **Reminders** are one local notification at departure minus the lead time. iOS gives no way to wake
  the app at a chosen moment to check live data, so a delayed bus is not followed (Android re-checks and
  shifts the reminder).
- **Timetable updates** run when the app starts (if missing or older than 6 days) and from Settings →
  "Update now". There is no background download, so there is no Wi-Fi-only switch.
- No home-screen widget.
