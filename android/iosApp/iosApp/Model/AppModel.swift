import Foundation
import SwiftUI
import Observation
import Shared

/// Swift mirror of the shared `MainViewModel`'s flows. All logic stays in Kotlin; this only holds the latest values.
@Observable
@MainActor
final class AppModel {
    let vm: MainViewModel = IosApp.shared.viewModel
    let locator = Locator()

    var state: UiState
    var screen: Screen
    var details: Details? = nil
    var now: Kotlinx_datetimeLocalDateTime
    var favorites: [Favorite] = []
    var recents: [Station] = []
    var nearby: NearbyState = NearbyStateIdle.shared
    var here: HereState = .idle
    /// Estimated minutes on foot to the From stop while a recent position is known; nil: show nothing.
    var walkToFrom: Int? = nil
    /// Notices swiped away on the board (notice key → when that may be forgotten).
    var dismissedNotices: [String: Kotlinx_datetimeLocalDateTime] = [:]
    var reminders: Set<String> = []
    var dataStatus: TimetableStoreStatus = TimetableStoreStatusMissing.shared
    var dataProgress: TimetableStore.Progress? = nil
    var dataError: String? = nil
    var theme: ThemeMode = .system
    var stopNames: StopNames = .auto_
    var reminderLead: Int = 5
    var disruptionAlerts: Bool = false

    @ObservationIgnored private nonisolated(unsafe) var watchers: [any Shared.Cancellable] = []

    init() {
        // Current values right away; the watchers (main thread) keep them up to date.
        state = vm.state.value_ as! UiState
        screen = vm.screen.value_ as! Screen
        now = vm.now.value_ as! Kotlinx_datetimeLocalDateTime
        watchers = [
            vm.watchState { [weak self] v in self?.onMain { $0.state = v } },
            vm.watchScreen { [weak self] v in self?.onMain { $0.screen = v } },
            vm.watchDetails { [weak self] v in self?.onMain { $0.details = v } },
            // The tick also ends the Live Activity of a ride whose bus has left.
            vm.watchNow { [weak self] v in self?.onMain { $0.now = v; RideActivities.sync() } },
            // Quick actions follow the favourites (the first value comes at once, so also at launch).
            vm.watchFavorites { [weak self] v in self?.onMain { $0.favorites = v; QuickActions.update(v) } },
            vm.watchRecents { [weak self] v in self?.onMain { $0.recents = v } },
            vm.watchNearby { [weak self] v in self?.onMain { $0.nearby = v } },
            vm.watchHere { [weak self] v in self?.onMain { $0.here = v } },
            vm.watchDismissedNotices { [weak self] v in self?.onMain { $0.dismissedNotices = v } },
            vm.watchWalkToFrom { [weak self] v in self?.onMain { $0.walkToFrom = v.map { Int($0.int32Value) } } },
            // A reminder set or removed starts or ends its ride's Live Activity.
            vm.watchReminders { [weak self] v in self?.onMain { $0.reminders = v; RideActivities.sync() } },
            vm.watchDataStatus { [weak self] v in self?.onMain { $0.dataStatus = v } },
            vm.watchDataProgress { [weak self] v in self?.onMain { $0.dataProgress = v } },
            vm.watchDataError { [weak self] v in self?.onMain { $0.dataError = v } },
            vm.watchTheme { [weak self] v in self?.onMain { $0.theme = v } },
            vm.watchStopNames { [weak self] v in self?.onMain { $0.stopNames = v } },
            vm.watchReminderLead { [weak self] v in self?.onMain { $0.reminderLead = v.intValue } },
            vm.watchDisruptionAlerts { [weak self] v in self?.onMain { $0.disruptionAlerts = v.boolValue } },
        ]
    }

    deinit {
        watchers.forEach { $0.cancel() }
    }

    /// Kotlin delivers on the main thread (Dispatchers.Main); this tells Swift so.
    private nonisolated func onMain(_ update: @MainActor (AppModel) -> Void) {
        MainActor.assumeIsolated { update(self) }
    }

    /// nil follows the system.
    var colorScheme: ColorScheme? {
        switch theme {
        case .light: .light
        case .dark: .dark
        default: nil
        }
    }

    var live: Bool { state.source == Source.live }

    var isFavorite: Bool {
        guard let from = state.from else { return false }
        return favorites.contains { $0.from.id == from.id && $0.to?.id == state.to?.id }
    }
}
