# South Tyrol timetables (STA / südtirolmobil) — offline + API

`sta.py` is a single stdlib-only Python script (≥3.9, no pip installs).

## Data sources (official, CC0)

| What | URL | Notes |
|---|---|---|
| Static timetable, GTFS zip (~155 MB) | https://gtfs.api.opendatahub.com/v1/dataset/sta-time-tables/raw | All STA lines: bus, train, cable car. Regenerated daily, covers ~1 year ahead. Stop names are **Italian only**. |
| Realtime GTFS-RT (JSON) | https://gtfs.api.opendatahub.com/v1/realtime/sta-time-tables/{trip-updates,vehicle-positions,service-alerts} | Delays, positions, disruptions |
| Live EFA API (backend of suedtirolmobil.info) | `https://efa.sta.bz.it/apb/XML_DM_REQUEST?outputFormat=rapidJSON&type_dm=any&name_dm=it:22021:210&mode=direct&useRealtime=1&language=de` | German/Italian names, realtime, trip planner (`XML_TRIP_REQUEST`), stop search (`XML_STOPFINDER_REQUEST`) |

Station IDs are shared by GTFS and EFA. `it:22021:210` is Meran Bahnhof, and its stop points are `it:22021:210:<area>:<platform>`.

## Offline

```sh
./sta.py update                 # download GTFS → data/sta-gtfs.zip + data/sta.sqlite (~110 MB, a few seconds)
./sta.py update --shapes        # also import route geometry (+~270 MB raw)

./sta.py stops merano stazione  # Italian names offline; German names resolve via EFA when online
./sta.py dep "Bozen Bahnhof"                       # next departures (scheduled)
./sta.py dep it:22021:210 -d 2026-12-24 -t 18:00 -n 30
./sta.py dep it:22021:210 --live                   # realtime with delays (online)
./sta.py lines                                     # all lines
./sta.py line 211 -d tomorrow --stop it:22021:210  # every trip of line 211 that day, time at that stop
./sta.py trip 167.T1.1-211-26a-1.1.H               # full stop list of a trip
./sta.py --json dep it:22021:210                   # any command as JSON
```

`data/sta.sqlite` is a plain SQLite DB with these tables: `stops`, `routes`, `trips`, `stop_times` (times in seconds since service-day midnight and may be ≥ 24h), `calendar`, `calendar_dates`, `shapes`, `meta`. You can query it directly. The raw GTFS zip also works with any GTFS tool (OpenTripPlanner, MOTIS, gtfs-kit, …).

## HTTP API

```sh
./sta.py serve --port 8077      # binds to 127.0.0.1; use --host 0.0.0.0 for LAN
./sta.py serve --offline-only   # no EFA name fallback (stop search stays local)
```

| Endpoint | |
|---|---|
| `GET /` | dataset validity + endpoint list |
| `GET /stops?q=bressanone` | station search |
| `GET /departures?stop=it:22021:468&date=2026-12-24&time=18:00&limit=20` | scheduled departures (offline) |
| `GET /live/departures?stop=it:22021:468` | realtime departures via EFA |
| `GET /lines?q=2` | lines |
| `GET /lines/211?date=2026-12-20&stop=it:22021:210` | all trips of a line on a date |
| `GET /trips/<trip_id>` | stop list with times + coordinates |
| `GET /services?date=…` | active service_ids |
| `GET /realtime/{trip-updates,vehicle-positions,service-alerts}` | GTFS-RT passthrough; only these three feeds, anything else is 404 |

`stop` accepts a station ID, a stop ID or a name. `date` accepts `YYYY-MM-DD`, `today` or `tomorrow`.

## Keeping it fresh

The feed changes, for example with the yearly timetable change in mid-December and holiday exceptions. Re-run `./sta.py update` weekly, e.g. from cron:

```
0 4 * * 1  $HOME/repo/postauto/sta.py update
```

Every command warns on stderr from 10 days before the timetable's last day: then run `update` daily, as the next timetable may be published late (in December 2026 the feed lost the next year a week before the change).

A second `update` started while one runs exits with code 75, and a rejected feed exits with code 1 and keeps the old database.
