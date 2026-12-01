#!/usr/bin/env python3
"""Fetch German + Italian display names for every GTFS station from EFA (one-time, for the app's offline search).
Usage: harvest_names.py data/sta.sqlite android/shared/src/commonMain/composeResources/files/stations.tsv"""
import concurrent.futures as cf, json, sqlite3, sys, time, urllib.parse, urllib.request

EFA = "https://efa.sta.bz.it/apb/XML_STOPFINDER_REQUEST?"

def lookup(sid, lang):
    url = EFA + urllib.parse.urlencode({"outputFormat": "rapidJSON", "type_sf": "any", "name_sf": sid, "language": lang})
    for attempt in range(4):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "postauto-name-harvest/1.0"})
            with urllib.request.urlopen(req, timeout=20) as r:
                locs = json.load(r).get("locations", [])
            for l in locs:
                if l.get("id") == sid:
                    return l.get("name") or "", (l.get("parent") or {}).get("name") or ""
            return "", ""
        except Exception:
            time.sleep(2 * (attempt + 1))
    return "", ""

def main(db, out):
    con = sqlite3.connect(db)
    stations = [r[0] for r in con.execute("SELECT DISTINCT station FROM stops ORDER BY station")]
    def job(sid):
        de, loc_de = lookup(sid, "de")
        it, _ = lookup(sid, "it")
        return sid, de, it, loc_de
    rows, done = [], 0
    with cf.ThreadPoolExecutor(4) as ex:
        for res in ex.map(job, stations):
            rows.append(res); done += 1
            if done % 200 == 0:
                print(f"{done}/{len(stations)}", file=sys.stderr, flush=True)
    with open(out, "w", encoding="utf-8") as f:
        f.write("station\tname_de\tname_it\tlocality_de\n")
        for r in rows:
            f.write("\t".join(x.replace("\t", " ") for x in r) + "\n")
    print(f"wrote {len(rows)} rows, {sum(1 for r in rows if r[1])} with German name", file=sys.stderr)

if __name__ == "__main__":
    main(*sys.argv[1:3])
