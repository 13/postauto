import SwiftUI
import Shared

/// Navigation follows the shared view model's `screen`; the system back gesture calls `back()`.
struct ContentView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        NavigationStack {
            HomeView()
                .navigationDestination(isPresented: shows { $0 is ScreenPicker }) {
                    if let picker = model.screen as? ScreenPicker {
                        StationPickerView(target: picker.target)
                    }
                }
                .navigationDestination(isPresented: shows { $0 is ScreenSettings }) {
                    SettingsView()
                }
        }
    }

    private func shows(_ match: @escaping (Screen) -> Bool) -> Binding<Bool> {
        Binding(
            get: { match(model.screen) },
            set: { shown in if !shown && match(model.screen) { _ = model.vm.back() } }
        )
    }
}
