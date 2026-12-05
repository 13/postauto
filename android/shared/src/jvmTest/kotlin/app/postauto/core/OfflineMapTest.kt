package app.postauto.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OfflineMapTest {
    @Test fun tilePyramidOfSouthTyrol() {
        // Per zoom (checked by hand with the slippy-map formula): 1,1,1,1,1,2,2,4,4,12,35,96,360,1440,5664.
        assertEquals(7_624L, OfflineMapArea.tiles)
        assertEquals(5_664L, tileCount(OfflineMapArea.WEST, OfflineMapArea.SOUTH, OfflineMapArea.EAST, OfflineMapArea.NORTH, 14, 14))
        // One point is one tile per zoom.
        assertEquals(15L, tileCount(11.35, 46.5, 11.35, 46.5, 0, 14))
        // The whole world at zoom 2.
        assertEquals(16L, tileCount(-180.0, -85.0, 179.999, 85.0, 2, 2))
    }

    @Test fun sizeEstimateIsAboutWhatTheSettingsSay() {
        val mb = megabytes(OfflineMapArea.estimatedBytes)
        assertTrue(mb in 100L..140L, "estimate $mb MB")
        assertEquals(0L, megabytes(400_000))
        assertEquals(1L, megabytes(500_000))
        assertEquals(125L, megabytes(124_600_000))
    }

    @Test fun metadataRoundTripsAndRejectsForeignBytes() {
        val m = OfflineMapMeta("South Tyrol", createdAt = 1_000, completedAt = 2_000, version = "20261122_124456_pt")
        assertEquals(m, OfflineMapMeta.decode(m.encode()))
        val pending = OfflineMapMeta("South Tyrol", createdAt = 1_000)
        assertEquals(pending, OfflineMapMeta.decode(pending.encode()))
        assertNull(OfflineMapMeta.decode(null))
        assertNull(OfflineMapMeta.decode(ByteArray(0)))
        assertNull(OfflineMapMeta.decode("not json".encodeToByteArray()))
        assertNull(OfflineMapMeta.decode("""{"created":1}""".encodeToByteArray()))
    }

    @Test fun tileVersionFromUrl() {
        assertEquals("20261122_124456_pt", tileVersion("https://tiles.openfreemap.org/planet/20261122_124456_pt/{z}/{x}/{y}.pbf"))
        assertNull(tileVersion("https://tiles.openfreemap.org/natural_earth/ne2sr/{z}/{x}/{y}.png"))
    }

    private val style = """
        {"version":8,"sources":{
          "ne2_shaded":{"type":"raster","tiles":["https://tiles.openfreemap.org/natural_earth/ne2sr/{z}/{x}/{y}.png"],"maxzoom":6,"tileSize":256},
          "openmaptiles":{"type":"vector","url":"https://tiles.openfreemap.org/planet"}},
         "glyphs":"https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf",
         "sprite":"https://tiles.openfreemap.org/sprites/ofm_f384/ofm",
         "layers":[{"id":"water","type":"fill","source":"openmaptiles","source-layer":"water"}]}
    """.trimIndent()
    private val tileJson = """
        {"tilejson":"3.0.0","tiles":["https://tiles.openfreemap.org/planet/20261122_124456_pt/{z}/{x}/{y}.pbf"],
         "attribution":"<a href=\"https://openfreemap.org\">OpenFreeMap</a> &copy; OpenMapTiles Data from OpenStreetMap",
         "minzoom":0,"maxzoom":14,"vector_layers":[]}
    """.trimIndent()

    @Test fun pinnedStyleInlinesTheTilesOfOneBuild() {
        val p = pinStyle(style, tileJson)
        assertEquals("20261122_124456_pt", p.version)
        val o = Json.parseToJsonElement(p.json).jsonObject
        val src = o["sources"]!!.jsonObject["openmaptiles"]!!.jsonObject
        assertEquals(null, src["url"])
        assertEquals("https://tiles.openfreemap.org/planet/20261122_124456_pt/{z}/{x}/{y}.pbf", src["tiles"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals("14", src["maxzoom"]!!.jsonPrimitive.content)
        assertTrue(src["attribution"]!!.jsonPrimitive.content.contains("OpenStreetMap"))
        // Everything else unchanged: same glyph and sprite URLs as the region holds, the raster source, the layers.
        assertEquals(Json.parseToJsonElement(style).jsonObject["glyphs"], o["glyphs"])
        assertEquals(Json.parseToJsonElement(style).jsonObject["sprite"], o["sprite"])
        assertEquals(Json.parseToJsonElement(style).jsonObject["layers"], o["layers"])
        assertEquals(Json.parseToJsonElement(style).jsonObject["sources"]!!.jsonObject["ne2_shaded"], o["sources"]!!.jsonObject["ne2_shaded"])
    }

    @Test fun pinningRefusesUnexpectedInput() {
        assertFailsWith<MapStyleException> { pinStyle(style, """{"tiles":[]}""") }
        assertFailsWith<MapStyleException> { pinStyle("""{"sources":{}}""", tileJson) }
    }

    @Test fun fetchPinnedStyleFollowsTheTileJsonUrl() = runBlocking {
        val asked = mutableListOf<String>()
        val http = HttpClient(MockEngine { req ->
            asked += req.url.toString()
            when (req.url.toString()) {
                MAP_STYLE_URL -> respond(style)
                "https://tiles.openfreemap.org/planet" -> respond(tileJson)
                else -> respondError(HttpStatusCode.NotFound)
            }
        })
        val p = fetchPinnedStyle(http)
        assertEquals("20261122_124456_pt", p.version)
        assertEquals("https://tiles.openfreemap.org/planet", p.tileJsonUrl)
        assertEquals(tileJson, p.tileJson)
        assertEquals(style, p.style)
        assertEquals(listOf(MAP_STYLE_URL, "https://tiles.openfreemap.org/planet"), asked)
        val down = HttpClient(MockEngine { respondError(HttpStatusCode.ServiceUnavailable) })
        assertFailsWith<kotlinx.io.IOException> { fetchPinnedStyle(down) }
        Unit
    }

    @Test fun firstDownloadGoesThroughPhases() {
        var s = OfflineMapState()
        assertEquals(OfflineMapPhase.NOT_DOWNLOADED, s.phase)
        assertTrue(s.canStart)
        s = s.queued(wifi = true)
        assertEquals(OfflineMapPhase.WAITING, s.phase)
        assertEquals(OfflineMapRun.WAITING_WIFI, s.run)
        assertFalse(s.canStart)
        s = s.started()
        assertEquals(OfflineMapPhase.DOWNLOADING, s.phase)
        assertNull(s.pending!!.fraction)
        // A late "queued" from WorkManager does not hide a running download.
        assertEquals(s, s.queued(wifi = false))
        s = s.progress(OfflineMapProgress(bytes = 10_000_000, completed = 760, required = 7_700))
        assertEquals(9, s.pending!!.percent)
        s = s.failed(OfflineMapError.CONNECTION)
        assertEquals(OfflineMapError.CONNECTION, s.error)
        // Network lost: WorkManager stops the job and queues it again; what is downloaded stays.
        s = s.stopped().queued(wifi = true)
        assertEquals(OfflineMapPhase.WAITING, s.phase)
        assertEquals(760L, s.pending!!.completed)
        s = s.started()
        assertNull(s.error)
        assertEquals(760L, s.pending!!.completed)
        s = s.completed(OfflineMapReady(sizeBytes = 120_000_000, downloadedAt = 5, version = "v1"))
        assertEquals(OfflineMapPhase.READY, s.phase)
        assertNull(s.pending)
        assertTrue(s.canStart)
        assertEquals(OfflineMapState(), s.deleted())
    }

    @Test fun pauseCancelAndUpdate() {
        val running = OfflineMapState().started().progress(OfflineMapProgress(50_000_000, 3_000, 7_700))
        val paused = running.stopped()
        assertEquals(OfflineMapPhase.PAUSED, paused.phase)
        assertTrue(paused.canStart)
        assertEquals(OfflineMapPhase.NOT_DOWNLOADED, paused.cancelled().phase)

        // An update downloads next to the map in use; cancelling it keeps that map.
        val ready = OfflineMapReady(120_000_000, 5, "v1")
        val updating = OfflineMapState(ready = ready).started().progress(OfflineMapProgress(1_000_000, 10, 7_700))
        assertEquals(OfflineMapPhase.DOWNLOADING, updating.phase)
        assertEquals(ready, updating.ready)
        val cancelled = updating.stopped().cancelled()
        assertEquals(OfflineMapState(ready = ready), cancelled)
        assertEquals(OfflineMapPhase.READY, cancelled.phase)
        val updated = updating.completed(ready.copy(downloadedAt = 9, version = "v2"))
        assertEquals("v2", updated.ready!!.version)
        assertNull(updated.pending)
    }

    @Test fun errorsMapToWhatTheUserCanDo() {
        assertEquals(OfflineMapError.CONNECTION, offlineMapError("REASON_CONNECTION", "timeout"))
        assertEquals(OfflineMapError.SERVER, offlineMapError("REASON_SERVER", "HTTP 503"))
        assertEquals(OfflineMapError.SERVER, offlineMapError("REASON_NOT_FOUND", null))
        assertEquals(OfflineMapError.STORAGE, offlineMapError("REASON_OTHER", "database or disk is full (SQLITE_FULL)"))
        assertEquals(OfflineMapError.OTHER, offlineMapError("REASON_OTHER", "boom"))
    }

    @Test
    fun refusesDownloadWithoutSpace() {
        val e = OfflineMapArea.estimatedBytes
        assertEquals(OfflineMapError.STORAGE, offlineMapSpaceError(80_000_000, e, false))
        assertNull(offlineMapSpaceError(500_000_000, e, false))
        // An update holds the old and the new region at once.
        assertEquals(OfflineMapError.STORAGE, offlineMapSpaceError(300_000_000, e, true))
    }

    @Test
    fun resumeNeedsOnlyRemainingBytes() {
        val remaining = OfflineMapArea.estimatedBytes - 60_000_000
        assertNull(offlineMapSpaceError(250_000_000, remaining, false))
        assertEquals(OfflineMapError.STORAGE, offlineMapSpaceError(250_000_000, OfflineMapArea.estimatedBytes, false))
    }

    /**
     * The stall watchdog checks only the bytes still missing, never doubled, even for an update: the old region is
     * already on the disk. Doubled, a server stall with 350 MB free was reported as a full disk and not retried.
     */
    @Test
    fun stallWatchdogChecksRemainingBytesOnly() {
        assertNull(offlineMapSpaceError(300_000_000, 50_000_000, updating = false))
        assertNull(offlineMapSpaceError(350_000_000, 100_000_000, updating = false))
        assertEquals(OfflineMapError.STORAGE, offlineMapSpaceError(350_000_000, 100_000_000, updating = true), "what the doubled check said")
    }

    @Test
    fun neededSpaceIncludesReserveAndUpdateDoubling() {
        assertEquals(310_000_000L, offlineMapSpaceNeeded(110_000_000, false))
        assertEquals(420_000_000L, offlineMapSpaceNeeded(110_000_000, true))
        assertEquals(200_000_000L, offlineMapSpaceNeeded(0, true))
    }
}
