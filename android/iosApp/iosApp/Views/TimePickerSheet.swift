import SwiftUI
import Shared

/// Departure time: "now" or a chosen date and time.
struct TimePickerSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var date = Date()

    var body: some View {
        NavigationStack {
            Form {
                DatePicker(L("departure_time"), selection: $date, displayedComponents: [.date, .hourAndMinute])
                    .datePickerStyle(.graphical)
                Button(L("now")) {
                    model.vm.setTime(t: nil)
                    dismiss()
                }
            }
            .navigationTitle(L("departure_time"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(L("cancel")) { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(L("apply")) {
                        model.vm.setTime(t: Bridge.shared.localDateTime(d: date))
                        dismiss()
                    }
                }
            }
        }
        .onAppear { date = Bridge.shared.date(t: model.state.time ?? model.now) }
        .presentationDetents([.large])
    }
}
