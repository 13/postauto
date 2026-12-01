package app.postauto.core

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/** Real request to EFA over Ktor; run with -Defa.live=1. */
class EfaLiveSmokeTest {
    @Test fun bozenDepartures() = runBlocking {
        assumeTrue(System.getProperty("efa.live") == "1", "set -Defa.live=1")
        val live = EfaClient().departures("it:22021:468", null, 10)
        println(live.items.take(3).map { "${it.line} ${it.planned.hm()} → ${it.destination}" })
        assertTrue(live.items.isNotEmpty())
        assertTrue(live.items.all { it.stationId == "it:22021:468" })
    }
}
