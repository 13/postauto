package app.postauto.core

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/** Real requests to the GTFS-RT feeds; run with -Dgtfsrt.live=1. */
class GtfsRtLiveSmokeTest {
    @Test fun allFeedsParse() = runBlocking {
        assumeTrue(System.getProperty("gtfsrt.live") == "1", "set -Dgtfsrt.live=1")
        val client = RealtimeClient()
        val vehicles = client.vehicles()
        val trips = client.tripUpdates()
        val alerts = GtfsRtParser.alerts(client.alertsRaw())
        println("vehicles=${vehicles.items.size} trips=${trips.items.size} alerts=${alerts.items.size}")
        assertTrue(vehicles.items.isNotEmpty())
        assertTrue(trips.items.isNotEmpty())
        assertTrue(alerts.items.isNotEmpty())
    }
}
