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
            Section(L("data_sources")) {
                Text(L("about_body")).font(.footnote)
            }
            Section(L("open_source")) {
                ForEach(AboutInfo.shared.libraries, id: \.name) { lib in
                    LabeledContent(lib.name, value: lib.licence).font(.footnote)
                }
            }
        }
        .navigationTitle(L("about"))
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// The app's mark: a bus on brand yellow (the same colours as the Android launcher icon).
struct AppLogo: View {
    var body: some View {
        GeometryReader { g in
            RoundedRectangle(cornerRadius: g.size.width * 0.28, style: .continuous)
                .fill(Color(red: 1, green: 0.769, blue: 0))
                .overlay {
                    Image(systemName: "bus.fill")
                        .resizable()
                        .scaledToFit()
                        .foregroundStyle(Color(red: 0.122, green: 0.165, blue: 0.267))
                        .padding(g.size.width * 0.2)
                }
        }
        .aspectRatio(1, contentMode: .fit)
        .accessibilityHidden(true)
    }
}
