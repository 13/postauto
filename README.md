<div align="center">

<img src="logo.png" width="160" alt="postauto logo">

# postauto

**Every bus, train and cable car in South Tyrol, live when online and from the on-device timetable when not.**

[![Release](https://img.shields.io/github/v/release/13/postauto?label=Android&color=0b7a5c)](https://github.com/13/postauto/releases/latest)

<img src="screenshots/departures.png" width="260" alt="Departure board with live delays">&nbsp;
<img src="screenshots/trip.png" width="260" alt="A trip&#39;s stops with the bus&#39;s current position">&nbsp;
<img src="screenshots/widget.png" width="260" alt="Home-screen widget">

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

Signing certificate SHA-256: `ef46d303232d7394d83b42f117e2c81f1ca5fe7399a22d0ac0d7dda19a60b8f3`. To check a download:
`apksigner verify --print-certs postauto-x.y.z.apk` (Android SDK build-tools) must print exactly this
`certificate SHA-256 digest`.

---

<sub>This repository hosts the Android releases only. The logo and app icon are © 2026 13, all rights reserved.
Not affiliated with STA or südtirolmobil.</sub>
