import Foundation

/// What the app and its widget extension share (this file is in both targets).
enum AppGroup {
    /// The App Group of both App IDs (Entitlements/*.entitlements; the README's first-build checklist).
    static let id = "group.app.postauto"

    /// The widget's data: JSON from Kotlin's `WidgetSnapshot.json()`, written by the app, read by the widget.
    static var snapshotURL: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: id)?
            .appendingPathComponent("widget.json")
    }
}
