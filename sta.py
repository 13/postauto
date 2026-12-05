#!/usr/bin/env python3
"""South Tyrol (STA / suedtirolmobil) timetables — offline + API.

Data sources (all public, CC0):
  * Static timetable (GTFS, all of STA: bus, train, cable car):
      https://gtfs.api.opendatahub.com/v1/dataset/sta-time-tables/raw
  * Realtime GTFS-RT (JSON): .../v1/realtime/sta-time-tables/{trip-updates,vehicle-positions,service-alerts}
  * Live departure monitor (same backend as suedtirolmobil.info, German names, delays):
      https://efa.sta.bz.it/apb/XML_DM_REQUEST?outputFormat=rapidJSON&...

Usage:
  sta.py update [--shapes]                      download GTFS + build data/sta.sqlite
  sta.py stops QUERY                            search stations (offline; falls back to EFA for German names)
  sta.py departures STATION [-d DATE] [-t HH:MM] [-n N] [--live]
  sta.py lines [QUERY]                          list lines
  sta.py line NAME [-d DATE] [--stop STATION]   all trips of a line on a date
  sta.py trip TRIP_ID                           stop list of one trip
  sta.py serve [--host H] [--port P]            JSON HTTP API (see README.md)

STATION may be a station id (it:22021:210), a full stop id, or a name.
Stdlib only, Python >= 3.9.
"""
from __future__ import annotations

import argparse
import csv
import datetime as dt
import fcntl
import fnmatch
import io
import json
import os
import sqlite3
import sys
import tempfile
import threading
import traceback
import urllib.parse
import urllib.request
import zipfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from zoneinfo import ZoneInfo

GTFS_URL = "https://gtfs.api.opendatahub.com/v1/dataset/sta-time-tables/raw"
RT_URL = "https://gtfs.api.opendatahub.com/v1/realtime/sta-time-tables/"
RT_FEEDS = {"trip-updates", "vehicle-positions", "service-alerts"}
MAX_LIMIT = 200
OFFLINE_ONLY = False  # serve --offline-only: no EFA name fallback
ACQUIRE_TIMEOUT = 1.0
EFA_URL = "https://efa.sta.bz.it/apb/"
TZ = ZoneInfo("Europe/Rome")
DATA_DIR = os.environ.get("STA_DATA", os.path.join(os.path.dirname(os.path.abspath(__file__)), "data"))
DB_PATH = os.path.join(DATA_DIR, "sta.sqlite")
ZIP_PATH = os.path.join(DATA_DIR, "sta-gtfs.zip")
ROUTE_TYPES = {"0": "tram", "1": "metro", "2": "train", "3": "bus", "6": "gondola", "7": "funicular"}

SCHEMA = """
CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT);
CREATE TABLE stops(stop_id TEXT PRIMARY KEY, name TEXT, lat REAL, lon REAL, station TEXT, location_type TEXT);
CREATE TABLE routes(route_id TEXT PRIMARY KEY, short_name TEXT, long_name TEXT, type TEXT);
CREATE TABLE trips(trip_id TEXT PRIMARY KEY, route_id TEXT, service_id TEXT, headsign TEXT,
                   direction_id INTEGER, shape_id TEXT, wheelchair INTEGER, bikes INTEGER);
CREATE TABLE stop_times(trip_id TEXT, seq INTEGER, stop_id TEXT, arr INTEGER, dep INTEGER,
                        pickup INTEGER, dropoff INTEGER, is_last INTEGER);
CREATE TABLE calendar(service_id TEXT PRIMARY KEY, mon INT, tue INT, wed INT, thu INT, fri INT, sat INT, sun INT,
                      start TEXT, end TEXT);
CREATE TABLE calendar_dates(service_id TEXT, date TEXT, type INTEGER);
CREATE TABLE shapes(shape_id TEXT, seq INTEGER, lat REAL, lon REAL);
"""
INDEXES = """
CREATE INDEX st_stop_dep ON stop_times(stop_id, dep);
CREATE INDEX st_trip ON stop_times(trip_id, seq);
CREATE INDEX stops_station ON stops(station);
CREATE INDEX stops_name ON stops(name COLLATE NOCASE);
CREATE INDEX trips_route ON trips(route_id);
CREATE INDEX trips_service ON trips(service_id);
CREATE INDEX routes_short ON routes(short_name);
CREATE INDEX cd_date ON calendar_dates(date);
CREATE INDEX shapes_id ON shapes(shape_id, seq);
"""


# ---------------------------------------------------------------- helpers
def station_of(stop_id: str) -> str:
    """'it:22021:2014:0:535' -> 'it:22021:2014' (matches EFA stop ids). Parent rows: 'Parentit:..' -> 'it:..'."""
    if stop_id.startswith("Parent"):
        return stop_id[len("Parent"):]
    parts = stop_id.split(":")
    return ":".join(parts[:3]) if len(parts) >= 3 else stop_id


def hms_to_s(v: str) -> int | None:
    if not v:
        return None
    h, m, s = v.split(":")
    return int(h) * 3600 + int(m) * 60 + int(s)


def s_to_hm(v: int | None) -> str | None:
    if v is None:
        return None
    return f"{v // 3600:02d}:{v % 3600 // 60:02d}"


MAX_DATE_SKEW = dt.timedelta(days=2 * 366)


def parse_date(s: str | None, bounded: bool = False) -> dt.date:
    """bounded=True (API path) rejects dates further than ~2 years from today with ValueError."""
    today = dt.datetime.now(TZ).date()
    if not s or s == "today":
        return today
    if s == "tomorrow":
        return today + dt.timedelta(days=1)
    d = dt.date.fromisoformat(s.replace("/", "-")) if "-" in s or "/" in s else dt.datetime.strptime(s, "%Y%m%d").date()
    if bounded and abs(d - today) > MAX_DATE_SKEW:
        raise ValueError("date out of range (more than 2 years from today)")
    return d


def parse_time(s: str | None) -> int:
    if not s or s == "now":
        n = dt.datetime.now(TZ)
        return n.hour * 3600 + n.minute * 60
    h, m = s.split(":")[:2]
    return int(h) * 3600 + int(m) * 60


def http_json(url: str, timeout: int = 20):
    req = urllib.request.Request(url, headers={"User-Agent": "sta-timetable-client/1.0"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.load(r)


class NoTimetable(Exception):
    pass


def open_db() -> sqlite3.Connection:
    """Open the DB read-only; raises NoTimetable (never exits) so server threads survive."""
    if not os.path.exists(DB_PATH):
        raise NoTimetable(DB_PATH)
    con = sqlite3.connect(f"file:{DB_PATH}?mode=ro", uri=True, check_same_thread=False)
    con.row_factory = sqlite3.Row
    return con


def db() -> sqlite3.Connection:
    try:
        return open_db()
    except NoTimetable:
        sys.exit(f"No database at {DB_PATH} — run: sta.py update")


# ---------------------------------------------------------------- import
class FeedRejected(Exception):
    """The downloaded feed failed an integrity check; the existing database is kept."""


class UpdateRunning(Exception):
    """Another `update` holds the lock."""


REQUIRED_FILES = ("stops.txt", "routes.txt", "trips.txt", "stop_times.txt")


def verify_db(con, previous_stop_times: int | None) -> None:
    counts = {}
    for t in ("stops", "routes", "trips", "stop_times"):
        counts[t] = con.execute(f"SELECT COUNT(*) FROM {t}").fetchone()[0]
        if not counts[t]:
            raise FeedRejected(f"feed has no {t}")
    if previous_stop_times and counts["stop_times"] * 2 < previous_stop_times:
        raise FeedRejected(f"stop_times shrank from {previous_stop_times} to {counts['stop_times']}")
    last = max(con.execute("SELECT MAX(end) FROM calendar").fetchone()[0] or "",
               con.execute("SELECT MAX(date) FROM calendar_dates WHERE type=1").fetchone()[0] or "")
    today = dt.datetime.now(TZ).strftime("%Y%m%d")
    if not last or last < today:
        raise FeedRejected(f"feed expired (valid to {last or 'never'}, today {today})")
    qc = con.execute("PRAGMA quick_check").fetchone()[0]
    if qc != "ok":
        raise FeedRejected(f"database integrity check failed: {qc}")


def update(with_shapes: bool = False, url: str = GTFS_URL, zip_path: str | None = None) -> None:
    os.makedirs(DATA_DIR, exist_ok=True)
    lock = open(os.path.join(DATA_DIR, ".update.lock"), "w")
    try:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError:
            raise UpdateRunning("update already running") from None
        _update(with_shapes, url, zip_path)
    finally:
        lock.close()


def _remove_stale_temps() -> None:
    """Leftovers of an update that was killed (SIGKILL, OOM, power loss) or of older versions. Needs the lock."""
    for n in os.listdir(DATA_DIR):
        if fnmatch.fnmatchcase(n, ".gtfs-*.part") or fnmatch.fnmatchcase(n, ".sta-*.tmp") \
                or n in ("sta.sqlite.tmp", "sta-gtfs.zip.part"):
            try:
                os.remove(os.path.join(DATA_DIR, n))
            except OSError:
                pass


def _update(with_shapes: bool, url: str, zip_path: str | None) -> None:
    _remove_stale_temps()
    temps = []
    part = None
    try:
        if zip_path is None:
            print(f"Downloading {url} ...", file=sys.stderr)
            fd, part = tempfile.mkstemp(dir=DATA_DIR, prefix=".gtfs-", suffix=".part")
            temps.append(part)
            req = urllib.request.Request(url, headers={"User-Agent": "sta-timetable-client/1.0"})
            with os.fdopen(fd, "wb") as f, urllib.request.urlopen(req, timeout=600) as r:
                while chunk := r.read(1 << 20):
                    f.write(chunk)
                f.flush()
                os.fsync(f.fileno())
            zip_path = part
        fd, tmp_db = tempfile.mkstemp(dir=DATA_DIR, prefix=".sta-", suffix=".tmp")
        os.close(fd)
        temps.append(tmp_db)
        _import(with_shapes, url, zip_path, tmp_db)
        if part is not None:  # keep the cached zip only for a feed that passed verification
            os.replace(part, ZIP_PATH)
    finally:
        for t in temps:
            try:
                os.remove(t)
            except FileNotFoundError:
                pass


def _import(with_shapes: bool, url: str, zip_path: str, tmp_db: str) -> None:
    previous = None
    if os.path.exists(DB_PATH):
        try:
            old = sqlite3.connect(f"file:{DB_PATH}?mode=ro", uri=True)
            try:
                previous = old.execute("SELECT COUNT(*) FROM stop_times").fetchone()[0]
            finally:
                old.close()
        except sqlite3.Error:
            previous = None
    con = sqlite3.connect(tmp_db)
    try:
        _import_into(con, with_shapes, url, zip_path, previous, tmp_db)
    finally:
        con.close()


def _import_into(con, with_shapes, url, zip_path, previous, tmp_db) -> None:
    con.executescript("PRAGMA journal_mode=OFF; PRAGMA synchronous=OFF;" + SCHEMA)
    try:
        z = zipfile.ZipFile(zip_path)
    except zipfile.BadZipFile as e:
        raise FeedRejected(f"not a valid zip: {e}") from None
    with z:
        _import_zip(con, z, with_shapes, url, previous, tmp_db)


def _import_zip(con, z, with_shapes, url, previous, tmp_db) -> None:
    names = set(z.namelist())
    for n in REQUIRED_FILES:
        if n not in names:
            raise FeedRejected(f"feed is missing {n}")
    if not names & {"calendar.txt", "calendar_dates.txt"}:
        raise FeedRejected("feed has neither calendar.txt nor calendar_dates.txt")

    def rows(name):
        if name not in names:
            return iter(())
        return csv.DictReader(io.TextIOWrapper(z.open(name), encoding="utf-8-sig", newline=""))

    print("Importing stops/routes/trips/calendar ...", file=sys.stderr)
    con.executemany("INSERT INTO stops VALUES(?,?,?,?,?,?)",
                    ((r["stop_id"], r["stop_name"], float(r["stop_lat"] or 0), float(r["stop_lon"] or 0),
                      station_of(r["stop_id"]), r.get("location_type", "")) for r in rows("stops.txt")))
    con.executemany("INSERT INTO routes VALUES(?,?,?,?)",
                    ((r["route_id"], r["route_short_name"], r["route_long_name"], r["route_type"])
                     for r in rows("routes.txt")))
    con.executemany("INSERT INTO trips VALUES(?,?,?,?,?,?,?,?)",
                    ((r["trip_id"], r["route_id"], r["service_id"], r.get("trip_headsign", ""),
                      int(r.get("direction_id") or 0), r.get("shape_id", ""),
                      int(r.get("wheelchair_accessible") or 0), int(r.get("bikes_allowed") or 0))
                     for r in rows("trips.txt")))
    con.executemany("INSERT INTO calendar VALUES(?,?,?,?,?,?,?,?,?,?)",
                    ((r["service_id"], *(int(r[d]) for d in
                      ("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")),
                      r["start_date"], r["end_date"]) for r in rows("calendar.txt")))
    con.executemany("INSERT INTO calendar_dates VALUES(?,?,?)",
                    ((r["service_id"], r["date"], int(r["exception_type"])) for r in rows("calendar_dates.txt")))

    print("Importing stop_times ...", file=sys.stderr)
    con.executemany("INSERT INTO stop_times VALUES(?,?,?,?,?,?,?,0)",
                    ((r["trip_id"], int(r["stop_sequence"]), r["stop_id"],
                      hms_to_s(r["arrival_time"]), hms_to_s(r["departure_time"]),
                      int(r.get("pickup_type") or 0), int(r.get("drop_off_type") or 0))
                     for r in rows("stop_times.txt")))
    if with_shapes:
        print("Importing shapes (large) ...", file=sys.stderr)
        con.executemany("INSERT INTO shapes VALUES(?,?,?,?)",
                        ((r["shape_id"], int(r["shape_pt_sequence"]), float(r["shape_pt_lat"]),
                          float(r["shape_pt_lon"])) for r in rows("shapes.txt")))
    print("Indexing ...", file=sys.stderr)
    con.executescript(INDEXES)
    con.execute("""UPDATE stop_times SET is_last=1 WHERE rowid IN (
                     SELECT rowid FROM stop_times st WHERE seq=(SELECT MAX(seq) FROM stop_times WHERE trip_id=st.trip_id))""")
    rng = con.execute("SELECT MIN(start), MAX(end) FROM calendar").fetchone()
    info = {"source": url, "imported_at": dt.datetime.now(TZ).isoformat(timespec="seconds"),
            "valid_from": rng[0], "valid_to": rng[1], "shapes": with_shapes}
    con.executemany("INSERT INTO meta VALUES(?,?)", ((k, json.dumps(v)) for k, v in info.items()))
    con.commit()
    verify_db(con, previous)
    con.execute("ANALYZE")
    con.commit()
    con.close()
    fd = os.open(tmp_db, os.O_RDONLY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)
    os.replace(tmp_db, DB_PATH)
    dfd = os.open(os.path.dirname(os.path.abspath(DB_PATH)), os.O_RDONLY)
    try:
        os.fsync(dfd)
    finally:
        os.close(dfd)
    print(f"Done: {DB_PATH}  (valid {rng[0]} – {rng[1]})", file=sys.stderr)
    warning = end_warning(rng[1], dt.datetime.now(TZ).date())
    if warning:
        print(warning, file=sys.stderr)


# ---------------------------------------------------------------- queries
def active_services(con, day: dt.date) -> list[str]:
    ds = day.strftime("%Y%m%d")
    wd = ("mon", "tue", "wed", "thu", "fri", "sat", "sun")[day.weekday()]
    svc = {r[0] for r in con.execute(f"SELECT service_id FROM calendar WHERE {wd}=1 AND start<=? AND end>=?", (ds, ds))}
    for sid, typ in con.execute("SELECT service_id, type FROM calendar_dates WHERE date=?", (ds,)):
        (svc.add if typ == 1 else svc.discard)(sid)
    return sorted(svc)


def meta(con) -> dict:
    return {k: json.loads(v) for k, v in con.execute("SELECT key, value FROM meta")}


ENDING_SOON_DAYS = 10


def end_warning(valid_to, today: dt.date):
    """A warning while the timetable (last day `valid_to`, YYYYMMDD) ends within ENDING_SOON_DAYS days, else None.

    The provider has not always published the next timetable in time: in 2026 it dropped the next year from the
    feed a week before the December change. Update daily then; the next timetable may appear any day."""
    try:
        last = dt.datetime.strptime(str(valid_to), "%Y%m%d").date()
    except ValueError:
        return None
    days = (last - today).days
    if days < 0:
        return f"warning: the timetable ended on {last} — run: sta.py update"
    if days <= ENDING_SOON_DAYS:
        return f"warning: the timetable ends on {last} (in {days} days) — run sta.py update daily until a newer one is published"
    return None


# Station = all stop points sharing 'it:22021:<n>'; display name = shortest stop-point name.
STATION_SELECT = ("SELECT station, (SELECT s2.name FROM stops s2 WHERE s2.station=stops.station "
                  "ORDER BY (s2.location_type='1'), length(s2.name) LIMIT 1) name, "
                  "AVG(lat) lat, AVG(lon) lon, COUNT(*) n ")


MAX_Q_LEN = 200   # API only; the longest real stop name is ~107 chars / 21 words
MAX_Q_WORDS = 32


def check_query(q: str) -> str:
    """API-layer bound on user-supplied stop queries (the CLI stays unbounded)."""
    if len(q) > MAX_Q_LEN:
        raise ValueError(f"query too long (max {MAX_Q_LEN} characters)")
    if len(q.replace(",", " ").split()) > MAX_Q_WORDS:
        raise ValueError(f"too many words in query (max {MAX_Q_WORDS})")
    return q


def search_stops(con, q: str, limit: int = 20, online_fallback: bool = True) -> list[dict]:
    q = q.strip()
    if q.startswith("it:") or q.startswith("at:") or q.startswith("Parent"):
        st = station_of(q)
        res = con.execute(STATION_SELECT + "FROM stops "
                          "WHERE station=? GROUP BY station", (st,)).fetchall()
        return [dict(r) for r in res]
    words = [w for w in q.replace(",", " ").split() if w]
    where = " AND ".join("name LIKE ?" for _ in words) or "1"
    res = con.execute(STATION_SELECT + f"FROM stops "
                      f"WHERE {where} AND (location_type IS NULL OR location_type!='1') "
                      f"GROUP BY station ORDER BY name LIMIT ?", [f"%{w}%" for w in words] + [limit]).fetchall()
    out = [dict(r) for r in res]
    if not out and online_fallback and not OFFLINE_ONLY:
        # GTFS names are Italian only; resolve German (or fuzzy) names via EFA and map back to station ids.
        try:
            for loc in efa_stopfinder(q)[:limit]:
                st = station_of(loc["id"])
                r = con.execute(STATION_SELECT + "FROM stops WHERE station=? GROUP BY station", (st,)).fetchone()
                if r:
                    d = dict(r)
                    d["name_de"] = loc["name"]
                    out.append(d)
        except Exception as e:  # offline
            print(f"(online name lookup failed: {e})", file=sys.stderr)
    return out


def resolve_station(con, s: str) -> dict:
    hits = search_stops(con, s, limit=10)
    if not hits:
        raise LookupError(f"no station matches {s!r}")
    exact = [h for h in hits if h["name"].lower() == s.lower()]
    return (exact or hits)[0]


def departures(con, station: str, day: dt.date, t: int, limit: int = 20) -> list[dict]:
    """Scheduled departures from all stop points of `station`, including after-midnight trips of the previous day."""
    out = []
    for d, off in ((day - dt.timedelta(days=1), 86400), (day, 0)):
        svc = active_services(con, d)
        if not svc:
            continue
        ph = ",".join("?" * len(svc))
        q = f"""SELECT st.dep, st.stop_id, s.name stop_name, r.short_name line, r.type, t.headsign, t.trip_id,
                       t.wheelchair, (SELECT s2.name FROM stop_times st2 JOIN stops s2 ON s2.stop_id=st2.stop_id
                                      WHERE st2.trip_id=t.trip_id AND st2.is_last=1) dest
                FROM stops s JOIN stop_times st ON st.stop_id=s.stop_id
                JOIN trips t ON t.trip_id=st.trip_id JOIN routes r ON r.route_id=t.route_id
                WHERE s.station=? AND st.dep>=? AND st.is_last=0 AND st.pickup!=1 AND t.service_id IN ({ph})
                ORDER BY st.dep LIMIT ?"""
        for r in con.execute(q, [station, t + off, *svc, limit]):
            sec = r["dep"] - off
            when = dt.datetime.combine(day, dt.time()) + dt.timedelta(seconds=sec)
            out.append({"time": s_to_hm(sec % 86400 if sec >= 86400 else sec), "datetime": when.isoformat(),
                        "line": r["line"], "mode": ROUTE_TYPES.get(r["type"], r["type"]),
                        "headsign": r["headsign"], "destination": r["dest"], "stop_id": r["stop_id"],
                        "stop_name": r["stop_name"], "trip_id": r["trip_id"], "wheelchair": r["wheelchair"] == 1,
                        "_sort": sec})
    out.sort(key=lambda x: x["_sort"])
    for o in out:
        del o["_sort"]
    return out[:limit]


def lines(con, q: str | None = None) -> list[dict]:
    sql = ("SELECT r.short_name line, r.type, COUNT(DISTINCT r.route_id) variants, COUNT(t.trip_id) trips "
           "FROM routes r LEFT JOIN trips t ON t.route_id=r.route_id ")
    args = []
    if q:
        sql += "WHERE r.short_name LIKE ? "
        args.append(f"%{q}%")
    sql += "GROUP BY r.short_name, r.type ORDER BY CAST(r.short_name AS INTEGER), r.short_name"
    return [{"line": r["line"], "mode": ROUTE_TYPES.get(r["type"], r["type"]),
             "route_variants": r["variants"], "trips_total": r["trips"]} for r in con.execute(sql, args)]


def line_trips(con, line: str, day: dt.date, station: str | None = None) -> list[dict]:
    svc = active_services(con, day)
    if not svc:
        return []
    ph = ",".join("?" * len(svc))
    rows = con.execute(f"""
        SELECT t.trip_id, t.headsign, t.direction_id,
               (SELECT dep FROM stop_times WHERE trip_id=t.trip_id ORDER BY seq LIMIT 1) start,
               (SELECT arr FROM stop_times WHERE trip_id=t.trip_id AND is_last=1) end_,
               (SELECT s.name FROM stop_times x JOIN stops s USING(stop_id) WHERE x.trip_id=t.trip_id ORDER BY seq LIMIT 1) origin,
               (SELECT s.name FROM stop_times x JOIN stops s USING(stop_id) WHERE x.trip_id=t.trip_id AND is_last=1) dest
        FROM trips t JOIN routes r ON r.route_id=t.route_id
        WHERE r.short_name=? AND t.service_id IN ({ph})""", [line, *svc]).fetchall()
    out = []
    for r in rows:
        d = {"trip_id": r["trip_id"], "direction": r["direction_id"], "headsign": r["headsign"],
             "origin": r["origin"], "destination": r["dest"], "start": s_to_hm(r["start"]), "end": s_to_hm(r["end_"]),
             "_sort": r["start"] or 0}
        if station:
            x = con.execute("SELECT st.dep FROM stop_times st JOIN stops s USING(stop_id) "
                            "WHERE st.trip_id=? AND s.station=? ORDER BY seq LIMIT 1", (r["trip_id"], station)).fetchone()
            if not x:
                continue
            d["at_stop"] = s_to_hm(x["dep"])
            d["_sort"] = x["dep"]
        out.append(d)
    out.sort(key=lambda x: (x["direction"], x["_sort"]))
    for o in out:
        del o["_sort"]
    return out


def trip(con, trip_id: str) -> dict:
    t = con.execute("SELECT t.*, r.short_name line, r.type FROM trips t JOIN routes r USING(route_id) "
                    "WHERE trip_id=?", (trip_id,)).fetchone()
    if not t:
        raise LookupError(f"unknown trip {trip_id!r}")
    stops = [{"seq": r["seq"], "stop_id": r["stop_id"], "station": station_of(r["stop_id"]), "name": r["name"],
              "lat": r["lat"], "lon": r["lon"], "arr": s_to_hm(r["arr"]), "dep": s_to_hm(r["dep"])}
             for r in con.execute("SELECT st.*, s.name, s.lat, s.lon FROM stop_times st JOIN stops s USING(stop_id) "
                                  "WHERE trip_id=? ORDER BY seq", (trip_id,))]
    return {"trip_id": trip_id, "line": t["line"], "mode": ROUTE_TYPES.get(t["type"], t["type"]),
            "headsign": t["headsign"], "service_id": t["service_id"], "stops": stops}


# ---------------------------------------------------------------- online (EFA = suedtirolmobil backend)
def efa_stopfinder(q: str, lang: str = "de") -> list[dict]:
    url = EFA_URL + "XML_STOPFINDER_REQUEST?" + urllib.parse.urlencode(
        {"outputFormat": "rapidJSON", "type_sf": "any", "name_sf": q, "language": lang})
    locs = http_json(url).get("locations", [])
    return [{"id": l["id"], "name": l.get("name"), "coord": l.get("coord"), "quality": l.get("matchQuality")}
            for l in locs if l.get("type") == "stop"]


def efa_departures(station: str, limit: int = 20, when: dt.datetime | None = None, lang: str = "de") -> list[dict]:
    p = {"outputFormat": "rapidJSON", "type_dm": "any", "name_dm": station, "mode": "direct",
         "useRealtime": "1", "limit": str(limit), "language": lang}
    if when:
        p.update({"itdDate": when.strftime("%Y%m%d"), "itdTime": when.strftime("%H%M")})
    data = http_json(EFA_URL + "XML_DM_REQUEST?" + urllib.parse.urlencode(p))

    def local(ts):
        return dt.datetime.fromisoformat(ts.replace("Z", "+00:00")).astimezone(TZ).isoformat() if ts else None

    out = []
    for e in data.get("stopEvents", []):
        t = e.get("transportation", {})
        planned, est = e.get("departureTimePlanned"), e.get("departureTimeEstimated")
        delay = None
        if planned and est:
            delay = int((dt.datetime.fromisoformat(est.replace("Z", "+00:00")) -
                         dt.datetime.fromisoformat(planned.replace("Z", "+00:00"))).total_seconds() // 60)
        out.append({"planned": local(planned), "estimated": local(est), "delay_min": delay,
                    "line": t.get("number") or t.get("disassembledName"),
                    "mode": t.get("product", {}).get("name"),
                    "destination": t.get("destination", {}).get("name"),
                    "stop": e.get("location", {}).get("name"), "stop_id": e.get("location", {}).get("id"),
                    "cancelled": e.get("isCancelled", False)})
    return out


# ---------------------------------------------------------------- HTTP API
def clamp_limit(v: str | None, default: int) -> int:
    try:
        n = int(v)
    except (TypeError, ValueError):
        return default
    return default if n < 1 else min(n, MAX_LIMIT)


class Api(BaseHTTPRequestHandler):
    timeout = 10  # idle/slow clients are dropped

    def _send(self, code, obj):
        body = json.dumps(obj, ensure_ascii=False, indent=1).encode()
        try:
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Access-Control-Allow-Origin", "*")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def do_GET(self):
        u = urllib.parse.urlparse(self.path)
        q = {k: v[-1] for k, v in urllib.parse.parse_qs(u.query).items()}
        parts = [urllib.parse.unquote(p) for p in u.path.strip("/").split("/") if p]
        con = None
        try:
            for k in ("q", "stop"):
                check_query(q.get(k, ""))
            con = open_db()  # fresh per request: picks up a replaced DB, nothing to leak
            if not parts:
                return self._send(200, {"meta": meta(con), "endpoints": [
                    "/stops?q=NAME", "/departures?stop=ID|NAME[&date=YYYY-MM-DD][&time=HH:MM][&limit=N]",
                    "/live/departures?stop=ID|NAME[&limit=N]", "/lines[?q=]", "/lines/NAME?date=[&stop=]",
                    "/trips/TRIP_ID", "/services?date=", "/realtime/{trip-updates|vehicle-positions|service-alerts}"]})
            if parts == ["stops"]:
                return self._send(200, search_stops(con, q.get("q", ""), clamp_limit(q.get("limit"), 20)))
            if parts == ["departures"]:
                st = resolve_station(con, q["stop"])
                day, t = parse_date(q.get("date"), bounded=True), parse_time(q.get("time"))
                return self._send(200, {"station": st, "date": day.isoformat(),
                                        "departures": departures(con, st["station"], day, t, clamp_limit(q.get("limit"), 20))})
            if parts == ["live", "departures"]:
                s = q["stop"]
                sid = s if s.startswith("it:") else resolve_station(con, s)["station"]
                return self._send(200, efa_departures(sid, clamp_limit(q.get("limit"), 20)))
            if parts == ["lines"]:
                return self._send(200, lines(con, q.get("q")))
            if len(parts) == 2 and parts[0] == "lines":
                day = parse_date(q.get("date"), bounded=True)
                st = resolve_station(con, q["stop"])["station"] if q.get("stop") else None
                return self._send(200, {"line": parts[1], "date": day.isoformat(),
                                        "trips": line_trips(con, parts[1], day, st)})
            if len(parts) == 2 and parts[0] == "trips":
                return self._send(200, trip(con, parts[1]))
            if parts == ["services"]:
                return self._send(200, active_services(con, parse_date(q.get("date"), bounded=True)))
            if len(parts) == 2 and parts[0] == "realtime" and parts[1] in RT_FEEDS:
                return self._send(200, http_json(RT_URL + parts[1]))
            self._send(404, {"error": "not found"})
        except NoTimetable:
            self._send(503, {"error": "timetable not installed; run sta.py update"})
        except (LookupError, KeyError, ValueError, OverflowError) as e:
            self._send(400, {"error": str(e)})
        except sqlite3.Error:
            # Input is bounded and parameterised, so a DB error is ours, not the client's.
            traceback.print_exc()
            self._send(503, {"error": "timetable unavailable"})
        except Exception:
            traceback.print_exc()
            self._send(502, {"error": "upstream unavailable"})
        finally:
            if con is not None:
                con.close()


class BoundedThreadingHTTPServer(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, *a, max_threads: int = 32, **k):
        self.slots = threading.BoundedSemaphore(max_threads)
        super().__init__(*a, **k)

    def process_request(self, request, client_address):
        if not self.slots.acquire(timeout=ACQUIRE_TIMEOUT):
            try:
                request.sendall(b"HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
            except OSError:
                pass
            return self.shutdown_request(request)
        try:
            super().process_request(request, client_address)
        except BaseException:
            self.slots.release()
            raise

    def process_request_thread(self, request, client_address):
        try:
            super().process_request_thread(request, client_address)
        finally:
            self.slots.release()


def make_server(host: str, port: int, offline_only: bool = False) -> BoundedThreadingHTTPServer:
    global OFFLINE_ONLY
    OFFLINE_ONLY = offline_only
    return BoundedThreadingHTTPServer((host, port), Api)


def serve(host: str, port: int, offline_only: bool = False):
    # Fail fast: inside a request thread db()'s SystemExit would only end that thread, not the server.
    db().close()
    srv = make_server(host, port, offline_only)
    print(f"Serving on http://{host}:{port}/", file=sys.stderr)
    srv.serve_forever()


# ---------------------------------------------------------------- CLI
def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--json", action="store_true", help="JSON output")
    sp = ap.add_subparsers(dest="cmd", required=True)
    p = sp.add_parser("update"); p.add_argument("--shapes", action="store_true"); p.add_argument("--zip")
    p = sp.add_parser("stops"); p.add_argument("query", nargs="+")
    p = sp.add_parser("departures", aliases=["dep"]); p.add_argument("station", nargs="+")
    p.add_argument("-d", "--date"); p.add_argument("-t", "--time"); p.add_argument("-n", "--limit", type=int, default=20)
    p.add_argument("--live", action="store_true", help="realtime via EFA (online)")
    p = sp.add_parser("lines"); p.add_argument("query", nargs="?")
    p = sp.add_parser("line"); p.add_argument("name"); p.add_argument("-d", "--date"); p.add_argument("--stop")
    p = sp.add_parser("trip"); p.add_argument("trip_id")
    p = sp.add_parser("serve"); p.add_argument("--host", default="127.0.0.1"); p.add_argument("--port", type=int, default=8077)
    p.add_argument("--offline-only", action="store_true", help="no EFA name fallback")
    a = ap.parse_args(argv)

    def emit(obj, fmt):
        if a.json:
            print(json.dumps(obj, ensure_ascii=False, indent=1))
        else:
            fmt(obj)

    if a.cmd == "update":
        try:
            return update(a.shapes, zip_path=a.zip)
        except FeedRejected as e:
            print(f"update rejected: {e}", file=sys.stderr)
            sys.exit(1)
        except UpdateRunning:
            print("update already running", file=sys.stderr)
            sys.exit(75)
    if a.cmd == "serve":
        return serve(a.host, a.port, a.offline_only)
    con = db()
    warning = end_warning(meta(con).get("valid_to"), dt.datetime.now(TZ).date())
    if warning:
        print(warning, file=sys.stderr)
    try:
        if a.cmd == "stops":
            emit(search_stops(con, " ".join(a.query)),
                 lambda r: [print(f"{x['station']:<18} {x['name']}" + (f"  [{x['name_de']}]" if x.get("name_de") else "")
                                  + f"  ({x['n']} stop points)") for x in r] or print("no match"))
        elif a.cmd in ("departures", "dep"):
            st = resolve_station(con, " ".join(a.station))
            if a.live:
                when = None
                if a.date or a.time:
                    day = parse_date(a.date); t = parse_time(a.time)
                    when = dt.datetime.combine(day, dt.time(t // 3600, t % 3600 // 60))
                res = efa_departures(st["station"], a.limit, when)
                print(f"# LIVE {st['name']} ({st['station']})", file=sys.stderr)
                emit(res, lambda r: [print(f"{x['planned'][11:16]} {('+' + str(x['delay_min'])) if x['delay_min'] else '  ':>4} "
                                           f"{x['line'] or '':>6}  {x['destination']}  ({x['stop']})"
                                           + ("  CANCELLED" if x["cancelled"] else "")) for x in r])
            else:
                day, t = parse_date(a.date), parse_time(a.time)
                res = departures(con, st["station"], day, t, a.limit)
                print(f"# {st['name']} ({st['station']}) — {day} from {s_to_hm(t)} (scheduled)", file=sys.stderr)
                emit(res, lambda r: [print(f"{x['time']} {x['line']:>6} {x['mode']:<6} {x['headsign'] or x['destination']}"
                                           f"  [{x['stop_id'].split(':')[-1]}]") for x in r] or print("no departures"))
        elif a.cmd == "lines":
            emit(lines(con, a.query), lambda r: [print(f"{x['line']:>8}  {x['mode']:<9} {x['trips_total']} trips") for x in r])
        elif a.cmd == "line":
            day = parse_date(a.date)
            st = resolve_station(con, a.stop)["station"] if a.stop else None
            emit(line_trips(con, a.name, day, st),
                 lambda r: [print(f"dir{x['direction']} {x.get('at_stop') or x['start']}  {x['start']}-{x['end']}  "
                                  f"{x['origin']} → {x['destination']}  ({x['trip_id']})") for x in r] or print("no trips"))
        elif a.cmd == "trip":
            emit(trip(con, a.trip_id), lambda r: (print(f"Line {r['line']} → {r['headsign']}"),
                 [print(f"{x['dep'] or x['arr']}  {x['name']}") for x in r["stops"]]))
    except LookupError as e:
        sys.exit(str(e))


if __name__ == "__main__":
    main()
