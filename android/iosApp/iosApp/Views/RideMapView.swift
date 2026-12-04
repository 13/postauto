import SwiftUI
import MapKit
import Shared

/// The ride on a map: each ride as a line in its colour (walks dashed), its stops, and the live vehicles as badges in
/// the line's colour with the line number (the rider's own larger, with a ring and "Your bus"; the line's others
/// smaller and see-through; positions older than two minutes faded), each with a chevron for its heading. [map] is
/// recomputed every second while open (ages tick, the rider's bus moves on between reports) and on every vehicle
/// poll; markers glide to their new place. A chip per line switches the line's other vehicles; a tap on one shows
/// its line, destination and the age of its position.
struct RideMapView: View {
    let map: RideMap
    /// Set once from the ride's bounds; the user's panning is kept when the vehicle moves.
    @State private var position: MapCameraPosition
    /// What is drawn: [map], taken over with an animation so the markers glide.
    @State private var shown: RideMap
    /// Lines whose other vehicles are switched off.
    @State private var hidden: Set<String> = []
    /// Key of the tapped other vehicle.
    @State private var selected: String?
    /// The map's rotation, so the heading chevrons point the right way on a turned map.
    @State private var heading: Double = 0

    init(map: RideMap) {
        self.map = map
        _position = State(initialValue: .region(Self.region(map.bounds)))
        _shown = State(initialValue: map)
    }

    var body: some View {
        let others = shown.othersShown(hidden: hidden)
        Map(position: $position) {
            ForEach(Array(shown.lines.enumerated()), id: \.offset) { _, line in
                MapPolyline(coordinates: line.points.map(Self.coordinate))
                    .stroke(
                        Color(argb: line.colorArgb),
                        style: StrokeStyle(lineWidth: line.walk ? 4 : 5, lineCap: .round, lineJoin: .round, dash: line.walk ? [4, 6] : [])
                    )
            }
            ForEach(Array(shown.stops.enumerated()), id: \.offset) { _, st in
                let end = st.kind != MapStopKind.stop
                // Names only where the rider gets on and off; the other stops are dots on the line.
                Annotation(end ? st.name : "", coordinate: Self.coordinate(st.point)) {
                    StopDot(color: Color(argb: st.colorArgb), end: end)
                }
            }
            ForEach(others, id: \.key) { v in
                Annotation("", coordinate: Self.coordinate(v.point)) {
                    Button {
                        selected = v.key
                    } label: {
                        VehicleBadge(
                            mode: v.mode, line: v.line, color: Color(argb: v.colorArgb), own: false,
                            bearing: v.bearing.map { $0.doubleValue - heading }, label: nil
                        )
                        .scaleEffect(selected == v.key ? 1.25 : 1)
                        .opacity(selected == v.key ? 1 : (v.stale ? 0.35 : 0.8))
                        .padding(6) // a finger-sized target
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(Self.otherText(v))
                }
            }
            ForEach(shown.vehicles, id: \.key) { v in
                Annotation("", coordinate: Self.coordinate(v.point)) {
                    VehicleBadge(
                        mode: v.mode, line: v.line, color: Color(argb: v.colorArgb), own: true,
                        bearing: v.bearing.map { $0.doubleValue - heading },
                        label: L(v.mode == Mode.bus ? "map_your_bus" : "map_your_vehicle") + (v.estimated ? " · " + L("map_estimated") : "")
                    )
                    .opacity(v.stale ? 0.5 : 1)
                }
            }
        }
        .mapStyle(.standard(pointsOfInterest: .excludingAll))
        .mapControls {
            MapCompass()
            MapScaleView()
        }
        .onMapCameraChange(frequency: .continuous) { context in heading = context.camera.heading }
        .onChange(of: map) { _, new in
            withAnimation(.easeInOut(duration: 1)) { shown = new }
        }
        .overlay(alignment: .topLeading) {
            VStack(alignment: .leading, spacing: 6) {
                // One chip per line of the ride: "All buses of line 201 · 4", on by default.
                if !shown.lineCounts.isEmpty {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(Array(shown.lineCounts.enumerated()), id: \.offset) { _, c in
                                let on = !hidden.contains(c.line)
                                Button {
                                    if on { hidden.insert(c.line) } else { hidden.remove(c.line) }
                                } label: {
                                    HStack(spacing: 6) {
                                        if on {
                                            Image(systemName: "checkmark").font(.caption.weight(.semibold))
                                        } else {
                                            Circle().fill(Color(argb: c.colorArgb)).frame(width: 9, height: 9)
                                        }
                                        Text(Self.chipText(c)).font(.subheadline)
                                    }
                                    .padding(.horizontal, 12)
                                    .frame(minHeight: 36)
                                    .background(on ? AnyShapeStyle(.thickMaterial) : AnyShapeStyle(.regularMaterial), in: Capsule())
                                    .overlay(Capsule().stroke(on ? Color.accentColor : Color.secondary.opacity(0.4), lineWidth: 1))
                                }
                                .buttonStyle(.plain)
                                .accessibilityAddTraits(on ? .isSelected : [])
                            }
                        }
                        .padding(.horizontal, 12)
                    }
                }
                // "Updated 4 s ago", ticking.
                if let secs = shown.updatedSeconds?.int64Value {
                    Text(secs >= 60 ? L("map_updated_minutes", secs / 60) : L("map_updated_seconds", secs))
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 3)
                        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 6))
                        .padding(.horizontal, 12)
                }
            }
            .padding(.top, 8)
        }
        .overlay(alignment: .bottom) {
            // The tapped vehicle: "1 → Maria Himmelfahrt · 20 s ago"; a tap closes it.
            if let v = others.first(where: { $0.key == selected }) {
                HStack(spacing: 8) {
                    Circle().fill(Color(argb: v.colorArgb)).frame(width: 10, height: 10)
                    Text(Self.otherText(v)).font(.subheadline)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 10)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
                .padding(.bottom, 32)
                .onTapGesture { selected = nil }
            }
        }
    }

    /// "All buses of line 201 · 4" (other modes: "vehicles").
    private static func chipText(_ c: MapLineCount) -> String {
        L(c.mode == Mode.bus ? "map_all_line" : "map_all_line_vehicles", c.line) + " · \(c.count)"
    }

    /// "1 → Maria Himmelfahrt · 20 s ago" ("1 · 20 s ago" when its trip is unknown).
    private static func otherText(_ v: MapOtherVehicle) -> String {
        let age = L(v.ageInMinutes ? "age_minutes" : "age_seconds", v.ageValue)
        let head = v.destination.map { "\(v.line) → \($0)" } ?? v.line
        return "\(head) · \(age)"
    }

    private static func coordinate(_ p: GeoPoint) -> CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: p.lat, longitude: p.lon)
    }

    /// The bounds with some room around them.
    private static func region(_ b: MapBounds) -> MKCoordinateRegion {
        MKCoordinateRegion(
            center: coordinate(b.center),
            span: MKCoordinateSpan(latitudeDelta: (b.north - b.south) * 1.3, longitudeDelta: (b.east - b.west) * 1.3)
        )
    }
}

/// A vehicle on the map: a rounded badge in the line's colour with the mode's symbol and the line number in white (so
/// it never passes for a round stop dot), the rider's own larger with a ring and a [label] below; a chevron just
/// outside it points along [bearing] (degrees clockwise from up on screen; nil: unknown, none).
struct VehicleBadge: View {
    let mode: Mode
    let line: String
    let color: Color
    let own: Bool
    let bearing: Double?
    let label: String?

    var body: some View {
        let h: CGFloat = own ? 30 : 22
        let ring: CGFloat = own ? 4 : 0
        // About as wide as Android's: symbol, number and padding.
        let w = max(h, h * 0.56 + h * 0.62 + (line.isEmpty ? 0 : h * 0.12 + CGFloat(line.count) * h * 0.34))
        ZStack {
                if let bearing {
                    Chevron()
                        .fill(color)
                        .overlay(Chevron().stroke(.white, style: StrokeStyle(lineWidth: 2, lineJoin: .round)))
                        .frame(width: 16, height: 16)
                        .offset(y: -Self.chevronDistance(width: w + 2 * ring, height: h + 2 * ring, bearing: bearing))
                        .rotationEffect(.degrees(bearing))
                }
                HStack(spacing: h * 0.12) {
                    Image(systemName: mode.symbol).font(.system(size: h * 0.5, weight: .semibold))
                    if !line.isEmpty { Text(line).font(.system(size: h * 0.55, weight: .bold)).lineLimit(1).fixedSize() }
                }
                .foregroundStyle(.white)
                .padding(.horizontal, h * 0.28)
                .frame(minWidth: h, minHeight: h, maxHeight: h)
                .background(color, in: Capsule())
                .overlay(Capsule().stroke(.white, lineWidth: own ? 2.5 : 1.5))
                .padding(ring)
                .background(own ? color.opacity(0.35) : .clear, in: Capsule())
                .shadow(color: .black.opacity(0.3), radius: 1.5, y: 1)
        }
        // Below the badge without moving it off its place (the annotation is centred on the view).
        .overlay(alignment: .bottom) {
            if let label {
                Text(label).font(.caption.weight(.bold))
                    .padding(.horizontal, 4)
                    .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 4))
                    .fixedSize()
                    .offset(y: h / 2 + ring + 14)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(label.map { "\($0), \(line)" } ?? line)
    }

    /// How far from the badge's centre the chevron goes for [bearing]: just outside the pill's edge that way.
    static func chevronDistance(width: CGFloat, height: CGFloat, bearing: Double) -> CGFloat {
        let hw = width / 2, hh = height / 2
        let dx = CGFloat(sin(bearing * .pi / 180)), dy = CGFloat(-cos(bearing * .pi / 180))
        func inside(_ t: CGFloat) -> Bool {
            let x = abs(dx * t), y = abs(dy * t), straight = hw - hh
            return x <= straight ? y <= hh : (x - straight) * (x - straight) + y * y <= hh * hh
        }
        var lo: CGFloat = 0, hi = hw + hh
        for _ in 0..<20 {
            let mid = (lo + hi) / 2
            if inside(mid) { lo = mid } else { hi = mid }
        }
        return lo + 9
    }
}

/// An arrowhead pointing up.
private struct Chevron: Shape {
    func path(in r: CGRect) -> Path {
        var p = Path()
        p.move(to: CGPoint(x: r.midX, y: r.minY + r.height * 0.08))
        p.addLine(to: CGPoint(x: r.minX + r.width * 0.92, y: r.minY + r.height * 0.86))
        p.addLine(to: CGPoint(x: r.midX, y: r.minY + r.height * 0.64))
        p.addLine(to: CGPoint(x: r.minX + r.width * 0.08, y: r.minY + r.height * 0.86))
        p.closeSubpath()
        return p
    }
}

/// Like the stop list: a small dot on the line, an open circle where the rider gets on or off.
private struct StopDot: View {
    let color: Color
    let end: Bool

    var body: some View {
        if end {
            Circle().fill(.white).frame(width: 10, height: 10)
                .overlay(Circle().stroke(color, lineWidth: 3))
        } else {
            Circle().fill(color).frame(width: 8, height: 8)
                .overlay(Circle().stroke(.white, lineWidth: 1))
        }
    }
}
