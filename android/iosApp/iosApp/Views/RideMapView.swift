import SwiftUI
import MapKit
import Shared

/// The ride on a map: each ride as a line in its colour (walks dashed), its stops, and the live vehicle. [map] is
/// recomputed from the details on every vehicle poll, so the vehicle moves without a poller of its own. While the
/// map is open the poll also brings every other vehicle of the ride's lines (`map.others`, smaller dots): a tap on
/// one shows its line, destination and the age of its position; a switch hides them.
struct RideMapView: View {
    let map: RideMap
    /// Set once from the ride's bounds; the user's panning is kept when the vehicle moves.
    @State private var position: MapCameraPosition
    @State private var showOthers = true
    /// Key of the tapped other vehicle.
    @State private var selected: String?

    init(map: RideMap) {
        self.map = map
        _position = State(initialValue: .region(Self.region(map.bounds)))
    }

    var body: some View {
        Map(position: $position) {
            ForEach(Array(map.lines.enumerated()), id: \.offset) { _, line in
                MapPolyline(coordinates: line.points.map(Self.coordinate))
                    .stroke(
                        Color(argb: line.colorArgb),
                        style: StrokeStyle(lineWidth: line.walk ? 4 : 5, lineCap: .round, lineJoin: .round, dash: line.walk ? [4, 6] : [])
                    )
            }
            ForEach(Array(map.stops.enumerated()), id: \.offset) { _, st in
                let end = st.kind != MapStopKind.stop
                // Names only where the rider gets on and off; the other stops are dots on the line.
                Annotation(end ? st.name : "", coordinate: Self.coordinate(st.point)) {
                    StopDot(color: Color(argb: st.colorArgb), end: end)
                }
            }
            if showOthers {
                ForEach(map.others, id: \.key) { v in
                    Annotation("", coordinate: Self.coordinate(v.point)) {
                        Button {
                            selected = v.key
                        } label: {
                            let size: CGFloat = selected == v.key ? 18 : 14
                            // A white ring and centre, so it does not pass for a stop on the line.
                            Circle().fill(Color(argb: v.colorArgb)).frame(width: size, height: size)
                                .overlay(Circle().stroke(.white, lineWidth: 2))
                                .overlay(Circle().fill(.white).frame(width: 4, height: 4))
                                .shadow(radius: 1)
                                .padding(8) // a finger-sized target
                                .contentShape(Circle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(Self.otherText(v))
                    }
                }
            }
            ForEach(Array(map.vehicles.enumerated()), id: \.offset) { _, v in
                Annotation(L("map_vehicle"), coordinate: Self.coordinate(v.point)) {
                    VehicleMark(mode: v.mode, color: Color(argb: v.colorArgb))
                        .overlay(Circle().stroke(.white, lineWidth: 2))
                        .shadow(radius: 2)
                }
            }
        }
        .mapStyle(.standard(pointsOfInterest: .excludingAll))
        .mapControls {
            MapCompass()
            MapScaleView()
        }
        .overlay(alignment: .topLeading) {
            // What the vehicle marker is; how many vehicles each line has out now, and the switch for their dots.
            if !map.vehicles.isEmpty || !map.lineCounts.isEmpty {
                VStack(alignment: .leading, spacing: 4) {
                    if let v = map.vehicles.first {
                        HStack(spacing: 6) {
                            Circle().fill(Color(argb: v.colorArgb)).frame(width: 10, height: 10)
                            Text(L("map_vehicle")).font(.caption)
                        }
                    }
                    ForEach(Array(map.lineCounts.enumerated()), id: \.offset) { _, c in
                        HStack(spacing: 6) {
                            Circle().fill(Color(argb: c.colorArgb)).frame(width: 7, height: 7).frame(width: 10)
                            Text(Self.countText(c)).font(.caption)
                        }
                    }
                    if !map.others.isEmpty {
                        Toggle(isOn: $showOthers) {
                            Text(L("map_show_others")).font(.caption)
                        }
                        .toggleStyle(.switch)
                        .controlSize(.mini)
                        .fixedSize()
                    }
                }
                .padding(.horizontal, 10)
                .padding(.vertical, 6)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
                .padding(12)
            }
        }
        .overlay(alignment: .bottom) {
            // The tapped vehicle: "1 → Maria Himmelfahrt · 20 s ago"; a tap closes it.
            if showOthers, let v = map.others.first(where: { $0.key == selected }) {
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

    /// "4 buses on line 1 now" (other modes: "vehicles").
    private static func countText(_ c: MapLineCount) -> String {
        L(c.mode == Mode.bus ? "map_line_buses" : "map_line_vehicles", Int64(c.count), c.line)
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
