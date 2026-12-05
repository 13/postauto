import AppIntents
import Foundation
import WidgetKit

// A widget's setting: which favourite it shows, or "Automatic" (none chosen: the first favourite, else the last
// search). In both targets: the widget extension offers the choices, the app reads what each widget is set to
// (WidgetConfigs) so it loads those favourites.

/// A favourite as a widget's choice. [id] is Kotlin's `Favorite.key`.
struct FavoriteEntity: AppEntity {
    static var typeDisplayRepresentation = TypeDisplayRepresentation(name: "ios_widget_favorite")
    static var defaultQuery = FavoriteQuery()

    let id: String
    let title: String

    var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(title)") }
}

/// The favourites the app last wrote into the widgets' file (places left out: the widget cannot show them).
struct FavoriteQuery: EntityQuery {
    func entities(for identifiers: [String]) async throws -> [FavoriteEntity] {
        // A favourite removed meanwhile is not found: its widgets go back to "Automatic".
        let all = Self.all()
        return identifiers.compactMap { id in all.first { $0.id == id } }
    }

    func suggestedEntities() async throws -> [FavoriteEntity] { Self.all() }

    static func all() -> [FavoriteEntity] {
        WidgetChoices.load().map { FavoriteEntity(id: $0.key, title: $0.title) }
    }
}

struct SelectFavoriteIntent: WidgetConfigurationIntent {
    static var title: LocalizedStringResource = "widget_name"
    static var description = IntentDescription("ios_widget_description")

    /// None: automatic.
    @Parameter(title: "ios_widget_favorite")
    var favorite: FavoriteEntity?
}

/// The `favorites` of the widgets' file (Kotlin `WidgetBundle.json()`).
enum WidgetChoices {
    struct Choice: Decodable {
        let key: String
        let title: String
    }

    private struct File: Decodable {
        let favorites: [Choice]
    }

    static func load() -> [Choice] {
        guard let url = AppGroup.snapshotURL, let data = try? Data(contentsOf: url) else { return [] }
        return (try? JSONDecoder().decode(File.self, from: data))?.favorites ?? []
    }
}
