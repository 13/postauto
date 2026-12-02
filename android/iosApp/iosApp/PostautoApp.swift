import SwiftUI
import Shared

@main
struct PostautoApp: App {
    @State private var model: AppModel

    init() {
        IosApp.shared.start()
        _model = State(initialValue: AppModel())
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environment(model)
        }
    }
}
