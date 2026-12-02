import SwiftUI
import Shared

struct SettingsView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        Form {
            Section(L("offline_timetable")) {
                if let ready = model.dataStatus as? TimetableStoreStatusReady {
                    if let v = ready.validTo { LabeledContent(L("valid_until_label"), value: Texts.shortDate(v)) }
                    if let t = ready.importedAt {
                        LabeledContent(L("updated_label"), value: Bridge.shared.date(t: t).formatted(date: .abbreviated, time: .shortened))
                    }
                    LabeledContent(L("size_label"), value: ByteCountFormatter.string(fromByteCount: ready.sizeBytes, countStyle: .file))
                } else {
                    Text(L("offline_not_downloaded")).foregroundStyle(.secondary)
                }
                if let p = model.dataProgress {
                    VStack(alignment: .leading) {
                        Text(L(p.phase == TimetableStorePhase.downloading ? "offline_downloading" : "offline_importing"))
                        if let f = p.fraction { ProgressView(value: f.floatValue) } else { ProgressView() }
                    }
                }
                if let e = model.dataError {
                    Text(L("update_failed", e)).font(.footnote).foregroundStyle(Color.late)
                }
                Button(L("update_now")) { model.vm.downloadTimetable() }
                    .disabled(model.dataProgress != nil)
            }
            Section(L("about")) {
                Text(L("about_body")).font(.footnote)
            }
        }
        .navigationTitle(L("settings"))
    }
}
