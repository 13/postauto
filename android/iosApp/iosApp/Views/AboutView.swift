import SwiftUI
import Shared

struct AboutView: View {
    static var version: String {
        let v = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "?"
        let b = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "?"
        return "\(v) (\(b))"
    }

    /// Written into Info.plist by the "Build info" script (project.yml).
    private static let commit = Bundle.main.object(forInfoDictionaryKey: "PostautoCommit") as? String ?? "unknown"

    private static var buildDate: String {
        guard let s = Bundle.main.object(forInfoDictionaryKey: "PostautoBuildDate") as? String,
              let d = try? Date(s, strategy: .iso8601.year().month().day())
        else { return "?" }
        return d.formatted(date: .abbreviated, time: .omitted)
    }

    /// "Send debug log": versions, device and the recent shared log lines.
    @MainActor private static var debugReport: String {
        let device = UIDevice.current
        let app = "\(version), commit \(commit), built \(Bundle.main.object(forInfoDictionaryKey: "PostautoBuildDate") as? String ?? "?")"
        let os = "\(machine), \(device.systemName) \(device.systemVersion), \(Locale.current.identifier)"
        return Bridge.shared.debugReport(app: app, device: os)
    }

    /// The hardware model, e.g. "iPhone16,1".
    private static var machine: String {
        var info = utsname()
        uname(&info)
        return withUnsafeBytes(of: &info.machine) { raw in
            String(decoding: raw.prefix { $0 != 0 }, as: UTF8.self)
        }
    }

    @State private var copied = false

    var body: some View {
        Form {
            Section {
                VStack(spacing: 8) {
                    AppLogo().frame(width: 96, height: 96)
                    Text("postauto").font(.title2.weight(.semibold))
                    Text(L("tagline")).font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 8)
                .listRowBackground(Color.clear)
            }
            Section {
                LabeledContent(L("version_label"), value: Self.version)
                LabeledContent(L("build_date_label"), value: Self.buildDate)
                Button {
                    UIPasteboard.general.string = Self.commit
                    copied = true
                } label: {
                    LabeledContent(L("commit_label"), value: copied ? L("copied") : Self.commit)
                }
                .foregroundStyle(.primary)
                LabeledContent(L("licence_label"), value: AboutInfo.shared.LICENCE)
                if let url = URL(string: AboutInfo.shared.SOURCE_URL) {
                    Link(L("source_code"), destination: url)
                }
            }
            Section {
                // Built when the screen shows; the log holds no stops, favourites or positions.
                ShareLink(item: Self.debugReport, subject: Text(L("send_debug_log"))) {
                    Label(L("send_debug_log"), systemImage: "ladybug")
                }
            } footer: {
                Text(L("send_debug_log_body"))
            }
            Section(L("data_sources")) {
                Text(L("about_body")).font(.footnote)
            }
        }
        .navigationTitle(L("about"))
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// The app icon's bus on brand yellow (Assets: Logo, rendered from the Android icon by Icon/make_icon.py).
struct AppLogo: View {
    var body: some View {
        GeometryReader { g in
            Image("Logo")
                .resizable()
                .scaledToFit()
                .clipShape(RoundedRectangle(cornerRadius: g.size.width * 0.28, style: .continuous))
        }
        .aspectRatio(1, contentMode: .fit)
        .accessibilityHidden(true)
    }
}
