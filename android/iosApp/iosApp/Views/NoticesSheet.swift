import SwiftUI
import Shared

/// The notices behind a tapped ⚠ or strike chip, for `.sheet(item:)`.
struct NoticeList: Identifiable {
    let id = UUID()
    let notices: [Notice]
}

/// The full text of service notices; a strike's guaranteed hours are emphasised (found in shared code).
struct NoticesSheet: View {
    let notices: [Notice]
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    ForEach(Array(Bridge.shared.noticeTexts(notices: notices).enumerated()), id: \.offset) { _, n in
                        VStack(alignment: .leading, spacing: 6) {
                            if !n.lines.isEmpty {
                                HStack(spacing: 4) {
                                    ForEach(Array(n.lines.prefix(6).enumerated()), id: \.offset) { _, line in
                                        LineBadge(line: line, mode: Mode.bus)
                                    }
                                }
                            }
                            Text(n.title).font(.headline)
                            if !n.text.isEmpty { Text(Self.highlighted(n)).font(.body) }
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding()
            }
            .navigationTitle(L("notices", Int64(notices.count)))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button(L("ok")) { dismiss() } }
            }
        }
        .presentationDetents([.medium, .large])
    }

    /// The text with its highlights (UTF-16 offsets, as NSString counts) in bold green.
    static func highlighted(_ n: NoticeText) -> AttributedString {
        var a = AttributedString(n.text)
        for h in n.highlights {
            let ns = NSRange(location: Int(h.start), length: Int(h.end - h.start))
            if let r = Range(ns, in: a) {
                a[r].font = .body.bold()
                a[r].foregroundColor = Color.onTime
                a[r].backgroundColor = Color.onTime.opacity(0.12)
            }
        }
        return a
    }
}
