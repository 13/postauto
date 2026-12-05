import Foundation

/// `postauto://board?from=<stop id>&to=<stop id>`: opens a departure board or a route. Built by the widget and the
/// Live Activity (their taps), read by the app (`onOpenURL`). The ids are untrusted: the app looks them up
/// (`MainViewModel.openBoardByIds`) and opens nothing for an unknown stop. This file is in both targets.
enum BoardLink {
    static let scheme = "postauto" // also CFBundleURLTypes in project.yml

    static func url(from: String, to: String?) -> URL? {
        var c = URLComponents()
        c.scheme = scheme
        c.host = "board"
        c.queryItems = [URLQueryItem(name: "from", value: from)] + (to.map { [URLQueryItem(name: "to", value: $0)] } ?? [])
        return c.url
    }

    /// The stops of a board link, or nil for any other URL.
    static func parse(_ url: URL) -> (from: String, to: String?)? {
        guard url.scheme == scheme, url.host == "board",
              let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems,
              let from = items.first(where: { $0.name == "from" })?.value, !from.isEmpty
        else { return nil }
        let to = items.first(where: { $0.name == "to" })?.value
        return (from, to?.isEmpty == false ? to : nil)
    }
}
