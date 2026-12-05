<div align="center">

# postauto

**Every bus, train and cable car in South Tyrol, live when online and from the on-device timetable when not.**

[![Release](https://img.shields.io/github/v/release/13/postauto?label=Android&color=0b7a5c)](https://github.com/13/postauto/releases/latest)
![Kotlin Multiplatform](https://img.shields.io/badge/Kotlin-Multiplatform-7f52ff)
![Python](https://img.shields.io/badge/sta.py-Python%203.9%2B-3776ab)
[![License: MIT](https://img.shields.io/badge/license-MIT-lightgrey)](LICENSE)

<img src="docs/screenshots/departures.png" width="260" alt="Departure board with live delays">&nbsp;
<img src="docs/screenshots/trip.png" width="260" alt="A trip's stops with the bus's current position">&nbsp;
<img src="docs/screenshots/widget.png" width="260" alt="Home-screen widget">

</div>

## Features

- 🚌 **Departures and connections**: next departures from any stop, or From → To with changes and short walks
- 📡 **Live, then offline**: live delays, cancellations and platform changes, with an instant fallback to the timetable on the device
- 🗺️ **Where's my bus**: the vehicle on the line, plus an optional offline map of South Tyrol
- 📱 **Widgets**: as many as you like, each with its own stop or route, refreshed without draining the battery
- ⏰ **Reminders** before departure that follow delays, and ⚠ **service notices** for strikes and diversions
- 🌍 German, Italian and English · ⭐ favourites · 📍 stops near you · 🖼️ share a trip as an image

## Install

Download `postauto-x.y.z.apk` from the [latest release](https://github.com/13/postauto/releases/latest) and install it.
After that, the app updates itself from About → Updates; each download is checked against the release's
`SHA256SUMS` and the signing key. On first start it downloads the timetable on Wi-Fi (about 155 MB).

The iOS app (SwiftUI) builds and runs on an iPhone, but is not released yet. See [`android/iosApp`](android/iosApp/README.md).

## `sta.py`: the timetable on the command line

One stdlib-only Python file (3.9+), no installs needed.

```sh
./sta.py update                       # download the timetable → data/sta.sqlite
./sta.py dep "Bozen Bahnhof"          # next departures
./sta.py dep it:22021:210 --live      # with live delays
./sta.py line 211 -d tomorrow         # every trip of a line
./sta.py --json dep it:22021:210      # any command as JSON
./sta.py serve --port 8077            # JSON HTTP API on 127.0.0.1
```

<details>
<summary><b>HTTP API endpoints</b></summary>

| Endpoint | |
|---|---|
| `GET /stops?q=bressanone` | station search |
| `GET /departures?stop=…&date=…&time=…&limit=…` | scheduled departures |
| `GET /live/departures?stop=…` | live departures |
| `GET /lines?q=2` · `GET /lines/211?date=…&stop=…` | lines, and all trips of one |
| `GET /trips/<trip_id>` | stop list with times and coordinates |
| `GET /services?date=…` | active service IDs |
| `GET /realtime/{trip-updates,vehicle-positions,service-alerts}` | GTFS-RT passthrough |

`stop` takes a station ID, a stop ID or a name. `date` takes `YYYY-MM-DD`, `today` or `tomorrow`.
`--offline-only` disables the online name lookup.

</details>

`data/sta.sqlite` is plain SQLite (`stops`, `routes`, `trips`, `stop_times`, `calendar`, …). Run `update` weekly
(e.g. from cron). From 10 days before the timetable's last day every command warns; run it daily then.

## Data

| | Source |
|---|---|
| Timetable | [STA GTFS](https://gtfs.api.opendatahub.com/v1/dataset/sta-time-tables/raw) via Open Data Hub (CC0) |
| Realtime | GTFS-RT trip updates, vehicle positions and alerts (CC0) |
| Live departures | EFA API, the backend of südtirolmobil.info |
| Map | [OpenFreeMap](https://openfreemap.org) · © OpenMapTiles · © OpenStreetMap contributors |

## Development

Kotlin Multiplatform: shared data layer, timetable, planner and view model; Jetpack Compose on Android, SwiftUI on iOS.
Building, testing and releasing are covered in [`android/README.md`](android/README.md).

---

<sub>MIT licensed. Not affiliated with STA or südtirolmobil.</sub>
