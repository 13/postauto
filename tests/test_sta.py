import http.client, io, json, os, shutil, socket, sqlite3, sys, tempfile, threading, time, unittest, warnings, zipfile
from unittest import mock

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, ROOT)
sys.path.insert(0, os.path.join(ROOT, "tools"))
import sta

FEED = {
    "stops.txt": "stop_id,stop_name,stop_lat,stop_lon,location_type\nit:22021:1:0:1,Bressanone,46.7,11.6,\n",
    "routes.txt": "route_id,route_short_name,route_long_name,route_type\nR1,211,Line,3\n",
    "trips.txt": "trip_id,route_id,service_id,trip_headsign\n" + "".join(f"T{i},R1,S1,X\n" for i in range(300)),
    "calendar.txt": "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n"
                    "S1,1,1,1,1,1,1,1,20200101,20991231\n",
    "calendar_dates.txt": "service_id,date,exception_type\n",
    "stop_times.txt": "trip_id,stop_sequence,stop_id,arrival_time,departure_time\n"
                      + "".join(f"T{i},1,it:22021:1:0:1,08:00:00,08:00:00\nT{i},2,it:22021:1:0:1,09:00:00,09:00:00\n"
                               for i in range(300)),
}


def build_db(tmp):
    zp = os.path.join(tmp, "f.zip")
    with zipfile.ZipFile(zp, "w") as z:
        for k, v in FEED.items():
            z.writestr(k, v)
    with mock.patch.object(sta, "DATA_DIR", tmp), mock.patch.object(sta, "DB_PATH", os.path.join(tmp, "sta.sqlite")), \
            mock.patch("sys.stderr", io.StringIO()):
        sta.update(zip_path=zp)


class UpdateGateTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.tmp, True)
        build_db(self.tmp)
        self.db = os.path.join(self.tmp, "sta.sqlite")
        for target, val in (("DATA_DIR", self.tmp), ("DB_PATH", self.db)):
            p = mock.patch.object(sta, target, val); p.start(); self.addCleanup(p.stop)
        p = mock.patch("sys.stderr", io.StringIO()); p.start(); self.addCleanup(p.stop)

    def zip_of(self, **over):
        feed = dict(FEED); feed.update(over)
        zp = os.path.join(self.tmp, "g.zip")
        with zipfile.ZipFile(zp, "w") as z:
            for k, v in feed.items():
                if v is not None:
                    z.writestr(k, v)
        return zp

    def count(self):
        con = sqlite3.connect(self.db)
        try:
            return con.execute("SELECT COUNT(*) FROM stop_times").fetchone()[0]
        finally:
            con.close()

    def assertRejected(self, zp):
        with self.assertRaises(sta.FeedRejected):
            sta.update(zip_path=zp)
        self.assertEqual(self.count(), 600)
        self.assertEqual(sorted(set(os.listdir(self.tmp)) - {".update.lock", "g.zip"}), ["f.zip", "sta.sqlite"])

    def fake_urlopen(self, zp):
        return mock.patch("urllib.request.urlopen", lambda *a, **k: open(zp, "rb"))

    def test_rejected_download_keeps_cached_zip(self):
        zip_path = os.path.join(self.tmp, "sta-gtfs.zip")
        with open(zip_path, "wb") as f:
            f.write(b"good")
        bad = self.zip_of(**{"stop_times.txt": None})
        with mock.patch.object(sta, "ZIP_PATH", zip_path), self.fake_urlopen(bad):
            with self.assertRaises(sta.FeedRejected):
                sta.update()
        with open(zip_path, "rb") as f:
            self.assertEqual(f.read(), b"good")
        self.assertEqual(self.count(), 600)
        self.assertEqual(sorted(set(os.listdir(self.tmp)) - {".update.lock", "g.zip"}), ["f.zip", "sta-gtfs.zip", "sta.sqlite"])

    def test_accepted_download_replaces_cached_zip(self):
        zip_path = os.path.join(self.tmp, "sta-gtfs.zip")
        good = self.zip_of()
        with mock.patch.object(sta, "ZIP_PATH", zip_path), self.fake_urlopen(good):
            sta.update()
        self.assertTrue(zipfile.is_zipfile(zip_path))

    def test_update_missing_stop_times_keeps_db(self):
        self.assertRejected(self.zip_of(**{"stop_times.txt": None}))

    def test_update_shrunk_feed_rejected(self):
        small = FEED["stop_times.txt"].splitlines(True)[:200]
        self.assertRejected(self.zip_of(**{"stop_times.txt": "".join(small)}))

    def test_update_expired_feed_rejected(self):
        self.assertRejected(self.zip_of(**{"calendar.txt": FEED["calendar.txt"].replace("20991231", "20200102")}))

    def test_concurrent_update_refused(self):
        import fcntl
        with open(os.path.join(self.tmp, ".update.lock"), "w") as f:
            fcntl.flock(f, fcntl.LOCK_EX)
            with self.assertRaises(sta.UpdateRunning):
                sta.update(zip_path=self.zip_of())
        self.assertEqual(self.count(), 600)

    def test_update_removes_stale_temps(self):
        stale = [".gtfs-abc123.part", ".sta-xyz789.tmp", "sta.sqlite.tmp", "sta-gtfs.zip.part"]
        for n in stale:
            with open(os.path.join(self.tmp, n), "wb") as f:
                f.write(b"junk")
        sta.update(zip_path=self.zip_of())
        left = set(os.listdir(self.tmp))
        self.assertFalse(left & set(stale), left)
        self.assertEqual(self.count(), 600)

    def test_first_install_skips_shrink_check(self):
        os.remove(self.db)
        sta.update(zip_path=self.zip_of())
        self.assertEqual(self.count(), 600)

    def test_cli_exit_codes(self):
        with self.assertRaises(SystemExit) as c:
            sta.main(["update", "--zip", self.zip_of(**{"stop_times.txt": None})])
        self.assertEqual(c.exception.code, 1)
        with mock.patch.object(sta, "update", side_effect=sta.UpdateRunning()):
            with self.assertRaises(SystemExit) as c:
                sta.main(["update"])
        self.assertEqual(c.exception.code, 75)


class EndWarningTest(unittest.TestCase):
    def test_warns_from_ten_days_before(self):
        import datetime as dt
        today = dt.date(2026, 12, 2)
        self.assertIn("in 10 days", sta.end_warning("20261212", today))
        self.assertIsNone(sta.end_warning("20261213", today))
        self.assertIn("ended on 2026-11-30", sta.end_warning("20261130", today))
        self.assertIsNone(sta.end_warning(None, today))
        self.assertIsNone(sta.end_warning("", today))


class ServeTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        build_db(self.tmp)
        self.db = os.path.join(self.tmp, "sta.sqlite")
        p = mock.patch.object(sta, "DB_PATH", self.db); p.start(); self.addCleanup(p.stop)
        self.calls = []
        self.http = mock.Mock(side_effect=lambda url, *a, **k: self.calls.append(url) or {"ok": 1})
        p = mock.patch.object(sta, "http_json", self.http); p.start(); self.addCleanup(p.stop)
        self.srv = sta.make_server("127.0.0.1", 0)
        self.port = self.srv.server_address[1]
        threading.Thread(target=self.srv.serve_forever, daemon=True).start()
        self.addCleanup(shutil.rmtree, self.tmp, True)
        self.addCleanup(self.srv.server_close)
        self.addCleanup(self.srv.shutdown)

    def get(self, path):
        c = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        c.request("GET", path)
        r = c.getresponse()
        return r.status, r.read()

    def test_stops_too_many_words_400(self):
        self.assertEqual(self.get("/stops?q=" + "o+" * 33)[0], 400)

    def test_stops_too_long_400(self):
        self.assertEqual(self.get("/stops?q=" + "a" * 201)[0], 400)
        self.assertEqual(self.get("/stops?q=" + "a" * 200)[0], 200)
        self.assertEqual(self.get("/departures?stop=" + "a" * 201)[0], 400)

    def test_long_real_name_resolves(self):
        name = "Bassano del Grappa, Stazione di Bassano del Grappa Bassano Del Grappa"
        con = sqlite3.connect(self.db)
        con.execute("INSERT INTO stops(stop_id,name,lat,lon,location_type,station) "
                    "VALUES('it:99999:1:0:1',?,45.7,11.7,NULL,'it:99999')", (name,))
        con.commit(); con.close()
        import urllib.parse
        st, body = self.get("/departures?stop=" + urllib.parse.quote(name) + "&date=2026-12-24")
        self.assertEqual(st, 200)
        self.assertEqual(json.loads(body)["station"]["name"], name)

    def test_departures_absurd_date_400(self):
        self.assertEqual(self.get("/departures?stop=it:22021:1&date=0001-01-01")[0], 400)
        self.assertEqual(self.get("/departures?stop=it:22021:1&date=9999-12-31")[0], 400)

    def test_missing_db_503(self):
        os.rename(self.db, self.db + ".gone")
        st, body = self.get("/")
        self.assertEqual(st, 503)
        self.assertEqual(json.loads(body), {"error": "timetable not installed; run sta.py update"})
        os.rename(self.db + ".gone", self.db)
        self.assertEqual(self.get("/")[0], 200)

    def test_no_unclosed_connections(self):
        import gc
        with warnings.catch_warnings(record=True) as w:
            warnings.simplefilter("always", ResourceWarning)
            for _ in range(5):
                self.get("/stops?q=bress")
            gc.collect()
        self.assertEqual([x for x in w if "sqlite3" in str(x.message)], [])

    def test_realtime_rejects_unknown_feed(self):
        st, _ = self.get("/realtime/..%2F..%2Fdataset%2Fsta-time-tables%2Fraw")
        self.assertEqual(st, 404)
        self.assertEqual(self.calls, [])

    def test_realtime_known_feed_passes(self):
        st, _ = self.get("/realtime/service-alerts")
        self.assertEqual(st, 200)
        self.assertEqual(self.calls, [sta.RT_URL + "service-alerts"])

    def test_limit_clamped(self):
        url = "/departures?stop=it:22021:1&date=2026-12-24&time=00:00&limit="
        n = lambda v: len(json.loads(self.get(url + v)[1])["departures"])
        self.assertLessEqual(n("-1"), 20)
        self.assertLessEqual(n("100000"), 200)
        self.assertEqual(n("100000"), 200)

    def test_clamp_limit(self):
        self.assertEqual(sta.clamp_limit(None, 20), 20)
        self.assertEqual(sta.clamp_limit("abc", 20), 20)
        self.assertEqual(sta.clamp_limit("-1", 20), 20)
        self.assertEqual(sta.clamp_limit("5", 20), 5)
        self.assertEqual(sta.clamp_limit("999", 20), 200)

    def test_server_sees_updated_db(self):
        self.assertIn("imported_at", json.loads(self.get("/")[1])["meta"])
        new = os.path.join(self.tmp, "new.sqlite")
        shutil.copy(self.db, new)
        c = sqlite3.connect(new); c.execute("UPDATE meta SET value='\"NEWVALUE\"' WHERE key='imported_at'"); c.commit(); c.close()
        os.replace(new, self.db)
        self.assertEqual(json.loads(self.get("/")[1])["meta"]["imported_at"], "NEWVALUE")

    def test_502_body_is_generic(self):
        self.http.side_effect = RuntimeError("secret path /home/x")
        with mock.patch("sys.stderr", io.StringIO()):
            st, body = self.get("/realtime/trip-updates")
        self.assertEqual(st, 502)
        self.assertEqual(json.loads(body), {"error": "upstream unavailable"})

    def test_offline_only_disables_name_fallback(self):
        self.srv.shutdown(); self.srv.server_close()
        with mock.patch.object(sta, "efa_stopfinder", side_effect=AssertionError("online")) as ef:
            srv = sta.make_server("127.0.0.1", 0, offline_only=True)
            threading.Thread(target=srv.serve_forever, daemon=True).start()
            self.addCleanup(srv.server_close); self.addCleanup(srv.shutdown)
            c = http.client.HTTPConnection("127.0.0.1", srv.server_address[1], timeout=10)
            c.request("GET", "/stops?q=Brixen"); r = c.getresponse()
            self.assertEqual((r.status, json.loads(r.read())), (200, []))
            ef.assert_not_called()

    def test_saturated_server_returns_503(self):
        srv = self.srv
        held = [srv.slots.acquire() for _ in range(32)]
        try:
            with mock.patch.object(sta, "ACQUIRE_TIMEOUT", 0.2):
                s = socket.create_connection(("127.0.0.1", self.port), timeout=5)
                self.addCleanup(s.close)
                s.sendall(b"GET / HTTP/1.0\r\n\r\n")
                data = s.recv(1000)
                self.assertTrue(data.startswith(b"HTTP/1.1 503"), data)
        finally:
            for _ in held:
                srv.slots.release()

    def test_idle_connection_closed(self):
        with mock.patch.object(sta.Api, "timeout", 1):
            s = socket.create_connection(("127.0.0.1", self.port), timeout=10)
            self.addCleanup(s.close)
            time.sleep(1.5)
            self.assertEqual(s.recv(10), b"")


class ServeStartTest(unittest.TestCase):
    def test_missing_db_exits_before_serving(self):
        missing = os.path.join(tempfile.mkdtemp(), "none.sqlite")
        with mock.patch.object(sta, "DB_PATH", missing), mock.patch.object(sta, "make_server") as make:
            with self.assertRaises(SystemExit) as cm:
                sta.serve("127.0.0.1", 0)
        self.assertIn("No database", str(cm.exception.code))
        make.assert_not_called()


class HarvestTest(unittest.TestCase):
    def test_acceptable(self):
        import harvest_names as h
        old = [("a", "A")] * 10 + [("b", "")]
        self.assertTrue(h.acceptable(old, [("a", "A")] * 10 + [("b", "")]))
        self.assertTrue(h.acceptable(old, [("a", "A")] * 9 + [("a", "")]))
        self.assertFalse(h.acceptable(old, [("a", "A")] * 8 + [("a", "")] * 2))
        self.assertTrue(h.acceptable([], [("a", "")]))


if __name__ == "__main__":
    unittest.main()
