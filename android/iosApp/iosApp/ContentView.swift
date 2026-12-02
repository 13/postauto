import SwiftUI
import Shared

/// Navigation follows the shared view model's `screen`; the system back gesture calls `back()`.
struct ContentView: View {
    @Environment(AppModel.self) private var model
    /// The last picker target: keeps the picker's content while it slides away after `screen` went back to Home.
    @State private var pickerTarget = PickTarget.from

    var body: some View {
        NavigationStack {
            HomeView()
                .navigationDestination(isPresented: shows { $0 is ScreenPicker }) {
                    StationPickerView(target: (model.screen as? ScreenPicker)?.target ?? pickerTarget)
                }
                .navigationDestination(isPresented: shows { $0 is ScreenSettings }) {
                    SettingsView()
                }
        }
        .onChange(of: (model.screen as? ScreenPicker)?.target) { _, t in if let t { pickerTarget = t } }
    }

    private func shows(_ match: @escaping (Screen) -> Bool) -> Binding<Bool> {
        Binding(
            get: { match(model.screen) },
            set: { shown in if !shown && match(model.screen) { _ = model.vm.back() } }
        )
    }
}
