import SwiftUI
import MapKit
import Shared

/// The ride on a map: each ride as a line in its colour (walks dashed), its stops, and the live vehicles as badges in
/// the line's colour with the line number (the rider's own larger, with a ring and "Your bus"; the line's others
/// smaller and see-through; positions older than two minutes faded), each with a chevron for its heading. [map] is
/// recomputed every second while open (ages tick, the rider's bus moves on between reports) and on every vehicle
/// poll; markers glide to their new place. A chip per line switches the line's other vehicles. A tap on a stop or a
/// vehicle opens its card at the bottom (the map stays usable); a tap on empty map or X closes it.
struct RideMapView: View {
    @Environment(AppModel.self) private var model
    let map: RideMap
    let d: Details
    var live = false
    var notices: [Notice] = []
    /// The get-off alert for a stop (leg index, stop), nil when there is none.
    var arrivalReminderFor: (Int32, StopTime) -> Reminder? = { _, _ in nil }
    var onToggleReminder: (Reminder) -> Void = { _ in }
    /// "Departures from here"; nil: not offered.
    var onDeparturesFrom: ((String) -> Void)? = nil
    /// Set once from the ride's bounds; the user's panning is kept when the vehicle moves.
    @State private var position: MapCameraPosition
    /// What is drawn: [map], taken over with an animation so the markers glide.
    @State private var shown: RideMap
    /// [shown]'s lines as coordinates: converted only when the lines change, not with every second's new map (a
    /// street geometry has thousands of points).
    @State private var lineCoordinates: [[CLLocationCoordinate2D]]
    /// Lines whose other vehicles are switched off.
    @State private var hidden: Set<String> = []
    /// The tapped stop or vehicle (its card is open).
    @State private var selection: (any Shared.MapSelection)?
    /// The map follows the rider's bus.
    @State private var following = false
    /// The map's rotation, so the heading chevrons point the right way on a turned map; its span, kept when centring.
    @State private var heading: Double = 0
    @State private var span: MKCoordinateSpan?

    init(
        map: RideMap, d: Details, live: Bool = false, notices: [Notice] = [],
        arrivalReminderFor: @escaping (Int32, StopTime) -> Reminder? = { _, _ in nil },
        onToggleReminder: @escaping (Reminder) -> Void = { _ in },
        onDeparturesFrom: ((String) -> Void)? = nil
    ) {
        self.map = map
        self.d = d
        self.live = live
        self.notices = notices
        self.arrivalReminderFor = arrivalReminderFor
        self.onToggleReminder = onToggleReminder
        self.onDeparturesFrom = onDeparturesFrom
        _position = State(initialValue: .region(Self.region(map.bounds)))
        _shown = State(initialValue: map)
        _lineCoordinates = State(initialValue: Self.coordinates(map.lines))
    }

    private static func coordinates(_ lines: [MapLine]) -> [[CLLocationCoordinate2D]] {
        lines.map { $0.points.map(coordinate) }
    }

    var body: some View {
        let others = shown.othersShown(hidden: hidden)
        let card = Bridge.shared.mapCard(d: d, map: shown, hidden: hidden, selection: selection, notices: notices)
        let selectedKey = card?.key
        Map(position: $position) {
            ForEach(Array(zip(shown.lines, lineCoordinates).enumerated()), id: \.offset) { _, pair in
                let (line, coordinates) = pair
                MapPolyline(coordinates: coordinates)
                    .stroke(
                        Color(argb: line.colorArgb),
                        style: StrokeStyle(lineWidth: line.walk ? 4 : 5, lineCap: .round, lineJoin: .round, dash: line.walk ? [4, 6] : [])
                    )
            }
            ForEach(Array(shown.stops.enumerated()), id: \.offset) { _, st in
                let end = st.kind != MapStopKind.stop
                // Names only where the rider gets on and off; the other stops are dots on the line.
                Annotation(end ? st.name : "", coordinate: Self.coordinate(st.point)) {
                    Button {
                        selection = Bridge.shared.stopSelection(key: st.key)
                    } label: {
                        StopDot(color: Color(argb: st.colorArgb), end: end, selected: selectedKey == st.key)
                            .frame(minWidth: 44, minHeight: 44) // a finger-sized target
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(st.name)
                }
            }
            ForEach(others, id: \.key) { v in
                Annotation("", coordinate: Self.coordinate(v.point)) {
                    Button {
                        selection = Bridge.shared.vehicleSelection(key: v.key)
                    } label: {
                        VehicleBadge(
                            mode: v.mode, line: v.line, color: Color(argb: v.colorArgb), own: false,
                            bearing: v.bearing.map { $0.doubleValue - heading }, label: nil, hollow: v.fromTimes
                        )
                        .scaleEffect(selectedKey == v.key ? 1.25 : 1)
                        .opacity(selectedKey == v.key ? 1 : (v.stale ? 0.35 : 0.8))
                        .frame(minWidth: 44, minHeight: 44) // a finger-sized target
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(Self.otherText(v))
                }
            }
            ForEach(shown.vehicles, id: \.key) { v in
                Annotation("", coordinate: Self.coordinate(v.point)) {
                    Button {
                        selection = Bridge.shared.vehicleSelection(key: v.key)
                    } label: {
                        VehicleBadge(
                            mode: v.mode, line: v.line, color: Color(argb: v.colorArgb), own: true,
                            bearing: v.bearing.map { $0.doubleValue - heading },
                            label: L(v.mode == Mode.bus ? "map_your_bus" : "map_your_vehicle")
                                + (v.fromTimes ? " · " + L("estimated_position") : v.estimated ? " · " + L("map_estimated") : ""),
                            hollow: v.fromTimes
                        )
                        .scaleEffect(selectedKey == v.key ? 1.15 : 1)
                        .opacity(v.stale ? 0.5 : 1)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
            }
        }
        .mapStyle(.standard(pointsOfInterest: .excludingAll))
        .mapControls {
            MapCompass()
            MapScaleView()
        }
        // A tap on empty map closes the card (the markers' buttons take their own taps).
        .onTapGesture { selection = nil }
        .onMapCameraChange(frequency: .continuous) { context in
            heading = context.camera.heading
            span = context.region.span
        }
        .onChange(of: map) { _, new in
            if new.lines != shown.lines { lineCoordinates = Self.coordinates(new.lines) }
            withAnimation(.easeInOut(duration: 1)) { shown = new }
            if following, let p = new.vehicles.first?.point { centre(p) }
        }
        // Panning by hand stops following.
        .onChange(of: position.positionedByUser) { _, byUser in if byUser { following = false } }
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
            if let card {
                MapCardView(
                    card: card, live: live, following: $following,
                    alarm: (card as? MapCardStop).flatMap { c in
                        c.role == StopRole.board ? nil : c.stop.flatMap { arrivalReminderFor(c.leg, $0) }
                    },
                    alarmSet: { model.reminders.contains($0.key) },
                    onToggleAlarm: onToggleReminder,
                    onDepartures: onDeparturesFrom,
                    onCentre: { following = false; centre(card.point) },
                    onClose: { selection = nil }
                )
            }
        }
    }

    private func centre(_ p: GeoPoint) {
        withAnimation(.easeInOut(duration: 0.6)) {
            position = .region(MKCoordinateRegion(center: Self.coordinate(p), span: span ?? Self.region(shown.bounds).span))
        }
    }

    /// "All buses of line 201 · 4" (other modes: "vehicles").
    private static func chipText(_ c: MapLineCount) -> String {
        L(c.mode == Mode.bus ? "map_all_line" : "map_all_line_vehicles", c.line) + " · \(c.count)"
    }

    /// "1 → Maria Himmelfahrt · 20 s ago" ("1 · 20 s ago" when its trip is unknown).
    private static func otherText(_ v: MapOtherVehicle) -> String {
        let age = v.fromTimes ? L("estimated_position") : L(v.ageInMinutes ? "age_minutes" : "age_seconds", v.ageValue)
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
/// outside it points along [bearing] (degrees clockwise from up on screen; nil: unknown, none). [hollow]: the place is
/// estimated from live times (no GPS): white with a dashed outline, symbol and number in the line's colour.
struct VehicleBadge: View {
    let mode: Mode
    let line: String
    let color: Color
    let own: Bool
    let bearing: Double?
    let label: String?
    var hollow: Bool = false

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
                .foregroundStyle(hollow ? color : .white)
                .padding(.horizontal, h * 0.28)
                .frame(minWidth: h, minHeight: h, maxHeight: h)
                .background(hollow ? Color.white : color, in: Capsule())
                .overlay(
                    hollow
                        ? Capsule().strokeBorder(color, style: StrokeStyle(lineWidth: own ? 3 : 2, dash: [4, 2.5]))
                        : Capsule().strokeBorder(.white, lineWidth: own ? 2.5 : 1.5)
                )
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
    var selected = false

    var body: some View {
        ZStack {
            // The selected stop gets a ring.
            if selected {
                Circle().fill(color.opacity(0.25)).frame(width: 26, height: 26)
                    .overlay(Circle().stroke(color, lineWidth: 3))
            }
            if end {
                Circle().fill(.white).frame(width: 10, height: 10)
                    .overlay(Circle().stroke(color, lineWidth: 3))
            } else {
                Circle().fill(color).frame(width: 8, height: 8)
                    .overlay(Circle().stroke(.white, lineWidth: 1))
            }
        }
    }
}

/// The card of the tapped stop or vehicle, at the bottom over the map; X closes it.
private struct MapCardView: View {
    let card: MapCard
    let live: Bool
    @Binding var following: Bool
    let alarm: Reminder?
    let alarmSet: (Reminder) -> Bool
    let onToggleAlarm: (Reminder) -> Void
    let onDepartures: ((String) -> Void)?
    let onCentre: () -> Void
    let onClose: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if let c = card as? MapCardStop { stop(c) }
            if let c = card as? MapCardVehicle { vehicle(c) }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(16)
        .padding(.trailing, 28)
        .overlay(alignment: .topTrailing) {
            Button(action: onClose) {
                Image(systemName: "xmark").font(.body.weight(.semibold)).frame(width: 44, height: 44)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(L("map_close"))
        }
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 20))
        .shadow(color: .black.opacity(0.2), radius: 6, y: 2)
        .padding(12)
    }

    private func ownName(_ mode: Mode) -> String { L(mode == Mode.bus ? "map_your_bus" : "map_your_vehicle") }

    private func age(_ secs: Int64) -> String { secs >= 60 ? L("map_updated_minutes", secs / 60) : L("map_updated_seconds", secs) }

    @ViewBuilder private func stop(_ c: MapCardStop) -> some View {
        HStack(spacing: 8) {
            Circle().fill(Color(argb: c.colorArgb)).frame(width: 10, height: 10)
            Text(c.name).font(.headline).accessibilityAddTraits(.isHeader)
        }
        if let p = c.platform {
            Text(Texts.platform(c.mode, p, planned: c.plannedPlatform)).font(.caption).foregroundStyle(.secondary)
        }
        if c.role == StopRole.board { Text(L("map_board_here")).font(.subheadline.weight(.semibold)).foregroundStyle(Color.accentColor) }
        if c.role == StopRole.alight { Text(L("map_get_off_here")).font(.subheadline.weight(.semibold)).foregroundStyle(Color.accentColor) }
        if let t = c.time {
            HStack(spacing: 8) {
                Text(L(c.arrival ? "map_arrives" : "map_departs")).foregroundStyle(.secondary)
                TimeColumn(planned: t, estimated: live ? c.estimated : nil, cancelled: false, big: false)
            }
        }
        if let b = c.bus {
            let name = ownName(c.mode)
            if b is BusRelationAt { Text(L("map_bus_here", name)).font(.subheadline) }
            if b is BusRelationPassed { Text(L("map_bus_passed", name)).font(.subheadline) }
            if let a = b as? BusRelationAway { Text(L("vehicle_stops_away", name, Int64(a.stops))).font(.subheadline) }
        }
        ForEach(Array(c.notices.enumerated()), id: \.offset) { _, n in
            Label(n.title.isEmpty ? n.text : n.title, systemImage: "exclamationmark.triangle.fill")
                .font(.caption).lineLimit(2)
        }
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                if let go = onDepartures, let id = c.stationId, c.role != StopRole.place {
                    Button(L("map_departures_here")) { go(id) }.buttonStyle(.bordered)
                }
                if let alarm {
                    let set = alarmSet(alarm)
                    Button {
                        onToggleAlarm(alarm)
                    } label: {
                        Label(L(set ? "get_off_remove" : "get_off_alarm", alarm.stationName), systemImage: set ? "bell.fill" : "bell")
                    }
                    .buttonStyle(.bordered)
                }
                Button(action: onCentre) { Label(L("map_centre"), systemImage: "location") }.buttonStyle(.bordered)
            }
        }
    }

    @ViewBuilder private func vehicle(_ c: MapCardVehicle) -> some View {
        HStack(spacing: 8) {
            LineBadge(line: c.line, mode: c.mode)
            Text(c.destination ?? "").font(.headline).lineLimit(2).accessibilityAddTraits(.isHeader)
        }
        if c.own {
            Text(ownName(c.mode)).font(.caption.weight(.semibold))
                .padding(.horizontal, 8).padding(.vertical, 2)
                .background(Color.accentColor.opacity(0.2), in: RoundedRectangle(cornerRadius: 6))
        }
        if let towards = c.towards { Text(L(c.atStop ? "map_stands_at" : "map_towards", towards)).font(.subheadline) }
        if c.own, let m = c.delayMinutes?.intValue {
            Text(m > 0 ? L("map_late", Int64(m)) : m < 0 ? L("map_early", Int64(-m)) : L("on_time"))
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(m > 0 ? Color.late : Color.green)
        }
        if c.fromTimes {
            // No GPS: where its live times put it.
            let word = L("estimated_position")
            Text(word.prefix(1).uppercased() + word.dropFirst() + " · " + L("estimated_position_body"))
                .font(.caption)
                .foregroundStyle(.secondary)
        } else {
            Text(age(c.ageSeconds) + (c.estimated ? " · " + L("map_estimated") : ""))
                .font(.caption)
                .foregroundStyle(c.stale ? Color.late : .secondary)
        }
        HStack(spacing: 8) {
            if c.own {
                Toggle(L("map_follow"), isOn: $following).toggleStyle(.button).buttonStyle(.bordered)
            }
            Button(action: onCentre) { Label(L("map_centre"), systemImage: "location") }.buttonStyle(.bordered)
        }
    }
}
