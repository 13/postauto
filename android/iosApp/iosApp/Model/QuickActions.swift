import UIKit
import Shared

/// Home-screen quick actions (long-press the app icon) for the first favourites, in their order.
enum QuickActions {
    static let favoriteType = "app.postauto.favorite"

    /// Replaces the quick actions with the current favourites; called whenever they change.
    @MainActor
    static func update(_ favorites: [Favorite]) {
        UIApplication.shared.shortcutItems = Bridge.shared.shortcuts(favorites: favorites).map { s in
            var info: [String: NSSecureCoding] = ["from": s.fromId as NSString]
            if let to = s.toId { info["to"] = to as NSString }
            return UIApplicationShortcutItem(
                type: favoriteType,
                localizedTitle: s.longLabel,
                localizedSubtitle: nil,
                icon: UIApplicationShortcutIcon(systemImageName: "star.fill"),
                userInfo: info
            )
        }
    }

    /// Opens the favourite of a tapped quick action. False if it is not ours or the favourite is gone.
    @MainActor
    @discardableResult
    static func handle(_ item: UIApplicationShortcutItem) -> Bool {
        guard item.type == favoriteType, let from = item.userInfo?["from"] as? String else { return false }
        let to = item.userInfo?["to"] as? String
        return IosApp.shared.viewModel.openFavoriteByIds(fromId: from, toId: to)
    }
}

/// Quick actions reach a SwiftUI app through its scene delegate (app already running) or the scene's connection
/// options (cold launch); SwiftUI has no modifier for them.
final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(
        _ application: UIApplication,
        configurationForConnecting connectingSceneSession: UISceneSession,
        options: UIScene.ConnectionOptions
    ) -> UISceneConfiguration {
        // Cold launch from a quick action. PostautoApp.init has run, so the view model exists (it restored the last
        // search, which this replaces).
        if let item = options.shortcutItem {
            MainActor.assumeIsolated { _ = QuickActions.handle(item) }
        }
        let config = UISceneConfiguration(name: nil, sessionRole: connectingSceneSession.role)
        config.delegateClass = SceneDelegate.self
        return config
    }
}

final class SceneDelegate: NSObject, UIWindowSceneDelegate {
    func windowScene(
        _ windowScene: UIWindowScene,
        performActionFor shortcutItem: UIApplicationShortcutItem,
        completionHandler: @escaping (Bool) -> Void
    ) {
        let handled = MainActor.assumeIsolated { QuickActions.handle(shortcutItem) }
        completionHandler(handled)
    }
}
