import SwiftUI
import Shared
import UserNotifications

struct SettingsView: View {
    @Environment(AppModel.self) private var model
    @State private var notificationsDenied = false

    var body: some View {
        Form {
            Section(L("appearance")) {
                Picker(L("theme"), selection: Binding(get: { model.theme }, set: { model.vm.setTheme(v: $0) })) {
                    Text(L("theme_system")).tag(ThemeMode.system)
                    Text(L("theme_light")).tag(ThemeMode.light)
                    Text(L("theme_dark")).tag(ThemeMode.dark)
                }
            }
            Section {
                // iOS keeps the per-app language in the Settings app; this opens postauto's page there.
                Button {
                    if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                } label: {
                    LabeledContent(L("app_language"), value: Self.currentLanguageName)
                }
                .foregroundStyle(.primary)
                Picker(L("stop_names"), selection: Binding(get: { model.stopNames }, set: { model.vm.setStopNames(v: $0) })) {
                    Text(L("stop_names_auto")).tag(StopNames.auto_)
                    Text(L("stop_names_de")).tag(StopNames.german)
                    Text(L("stop_names_it")).tag(StopNames.italian)
                }
            } header: {
                Text(L("language"))
            } footer: {
                Text(L("language_ios_body"))
            }
            if model.vm.remindersAvailable {
                Section {
                    Picker(L("reminder_lead"), selection: Binding(get: { model.reminderLead }, set: { model.vm.setReminderLead(minutes: Int32($0)) })) {
                        ForEach(Prefs.companion.REMINDER_LEADS.map { $0.intValue }, id: \.self) { m in
                            Text(L("reminder_lead_value", Int64(m))).tag(m)
                        }
                    }
                } header: {
                    Text(L("notifications"))
                } footer: {
                    Text(L("reminder_lead_body"))
                }
            }
            Section {
                Toggle(L("disruption_alerts"), isOn: Binding(get: { model.disruptionAlerts }, set: { on in
                    if on {
                        Task { await enableDisruptionAlerts() }
                    } else {
                        model.vm.setDisruptionAlerts(on: false)
                        BackgroundRefresh.sync() // reminders may still need it
                    }
                }))
                if notificationsDenied {
                    Text(L("reminder_no_permission")).font(.footnote).foregroundStyle(Color.late)
                }
            } header: {
                if !model.vm.remindersAvailable { Text(L("notifications")) }
            } footer: {
                Text(L("disruption_alerts_body"))
            }
            // Data kept on the phone: the offline timetable and recent searches.
            Section(L("data")) {
                Text(L("offline_timetable")).font(.headline)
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
                        Text(L(p.phase == TimetableStore.Phase.downloading ? "offline_downloading" : "offline_importing"))
                        if let f = p.fraction { ProgressView(value: f.floatValue) } else { ProgressView() }
                    }
                }
                if let e = model.dataError {
                    Text(L("update_failed", e)).font(.footnote).foregroundStyle(Color.late)
                }
                Button(L("update_now")) { model.vm.downloadTimetable() }
                    .disabled(model.dataProgress != nil)
                Button(L("clear_recents"), role: .destructive) { model.vm.clearRecents() }
                    .disabled(model.recents.isEmpty)
            }
            Section {
                NavigationLink {
                    AboutView()
                } label: {
                    HStack(spacing: 14) {
                        AppLogo().frame(width: 36, height: 36)
                        VStack(alignment: .leading) {
                            Text(L("about_app"))
                            Text("\(L("version_label")) \(AboutView.version)").font(.caption).foregroundStyle(.secondary)
                        }
                    }
                }
            }
        }
        .navigationTitle(L("settings"))
    }

    /// Turning disruption alerts on asks for notifications first, like setting a reminder; the first check runs right
    /// away (alerts active now are notified once), later ones in the background.
    private func enableDisruptionAlerts() async {
        let granted = (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound])) ?? false
        IosApp.shared.notificationPermissionChanged()
        notificationsDenied = !granted
        guard granted else { return }
        model.vm.setDisruptionAlerts(on: true)
        BackgroundRefresh.sync()
        try? await IosApp.shared.checkDisruptions()
    }

    /// The language the app runs in (the system's per-app choice, else the phone's).
    private static var currentLanguageName: String {
        let code = Texts.language
        return Locale(identifier: code).localizedString(forLanguageCode: code)?.capitalized(with: Locale(identifier: code)) ?? code
    }
}
