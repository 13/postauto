import SwiftUI
import MapKit
import Shared

/// The ride on a map: each ride as a line in its colour (walks dashed), its stops, and the live vehicle. [map] is
/// recomputed from the details on every vehicle poll, so the vehicle moves without a poller of its own.
struct RideMapView: View {
    let map: RideMap
    /// Set once from the ride's bounds; the user's panning is kept when the vehicle moves.
    @State private var position: MapCameraPosition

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
            // What the vehicle marker is.
            if let v = map.vehicles.first {
                HStack(spacing: 6) {
                    Circle().fill(Color(argb: v.colorArgb)).frame(width: 10, height: 10)
                    Text(L("map_vehicle")).font(.caption)
                }
                .padding(.horizontal, 10)
                .padding(.vertical, 6)
                .background(.regularMaterial, in: Capsule())
                .padding(12)
            }
        }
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
