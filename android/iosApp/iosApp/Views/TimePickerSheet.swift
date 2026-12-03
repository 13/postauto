import SwiftUI
import Shared

/// Departure time: "now" or a chosen date and time; with a destination, also an arrival time ("arrive by").
struct TimePickerSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var date = Date()
    @State private var arriveBy = false

    /// Arrive-by needs a destination; without one the sheet only picks a departure time.
    private var canArriveBy: Bool { model.state.to != nil }

    var body: some View {
        NavigationStack {
            Form {
                if canArriveBy {
                    Picker(selection: $arriveBy) {
                        Text(L("depart_at")).tag(false)
                        Text(L("arrive_by")).tag(true)
                    } label: {
                        EmptyView()
                    }
                    .pickerStyle(.segmented)
                    .listRowBackground(Color.clear)
                }
                DatePicker(L(arriveBy ? "arrival_time" : "departure_time"), selection: $date, displayedComponents: [.date, .hourAndMinute])
                    .datePickerStyle(.graphical)
                Button(L("now")) {
                    model.vm.setTime(t: nil, arriveBy: false)
                    dismiss()
                }
            }
            .navigationTitle(L(arriveBy ? "arrival_time" : "departure_time"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(L("cancel")) { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(L("apply")) {
                        model.vm.setTime(t: Bridge.shared.localDateTime(d: date), arriveBy: arriveBy && canArriveBy)
                        dismiss()
                    }
                }
            }
        }
        .onAppear {
            date = Bridge.shared.date(t: model.state.time ?? model.now)
            arriveBy = model.state.arriveBy && canArriveBy
        }
        .presentationDetents([.large])
    }
}
