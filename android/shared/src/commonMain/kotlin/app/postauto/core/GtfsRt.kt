package app.postauto.core

import io.ktor.client.HttpClient
import io.ktor.client.request.prepareGet
import io.ktor.client.request.header
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toLocalDateTime
import kotlinx.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlin.time.Instant

enum class VehicleStatus { STOPPED_AT, IN_TRANSIT_TO, INCOMING_AT }

data class VehiclePosition(
    val tripId: String,
    val routeId: String,
    val startDate: LocalDate,
    val stopId: String?,
    val status: VehicleStatus,
    val at: LocalDateTime,
    /** GPS position when the feed has one (WGS84). */
    val lat: Double? = null,
    val lon: Double? = null,
    /** The vehicle's own id in the feed (`vehicle.vehicle.id`), when it has one. */
    val vehicleId: String? = null,
)

data class StopUpdate(
    val seq: Int?,
    val stopId: String?,
    val arrivalDelay: Int?,
    val departureDelay: Int?,
    val skipped: Boolean,
)

data class TripUpdate(
    val tripId: String,
    val routeId: String,
    val startDate: LocalDate,
    val cancelled: Boolean,
    val stops: List<StopUpdate>,
)

data class Alert(
    val id: String,
    val periods: List<Pair<LocalDateTime?, LocalDateTime?>>,
    val stopIds: Set<String>,
    val routeIds: Set<String>,
    val effect: String,
    val titles: Map<String, String>,
    val texts: Map<String, String>,
) {
    /** No periods means always active; a null bound is open. */
    fun activeAt(t: LocalDateTime): Boolean =
        periods.isEmpty() || periods.any { (s, e) -> (s == null || s <= t) && (e == null || t <= e) }

    fun title(lang: String): String = pick(titles, lang)
    fun text(lang: String): String = pick(texts, lang)

    private fun pick(m: Map<String, String>, lang: String): String =
        m[lang] ?: m["de"] ?: m["it"] ?: m.values.firstOrNull().orEmpty()
}

data class Feed<T>(val at: LocalDateTime, val items: List<T>)

/** Client for the GTFS-RT JSON feeds of the open data hub. Gzip is negotiated by the HTTP engine. */
class RealtimeClient(
    private val http: HttpClient = sharedHttpClient,
    private val baseUrl: String = "https://gtfs.api.opendatahub.com/v1/realtime/sta-time-tables/",
) {
    suspend fun vehicles(): Feed<VehiclePosition> = GtfsRtParser.vehicles(get("vehicle-positions"))
    suspend fun tripUpdates(): Feed<TripUpdate> = GtfsRtParser.tripUpdates(get("trip-updates"))

    /** The raw service-alerts body; the store keeps it and parses it. */
    suspend fun alertsRaw(): String = get("service-alerts")

    private suspend fun get(feed: String): String {
        // prepareGet + execute streams the body; a plain get() would first save all of it in memory.
        return http.prepareGet("$baseUrl$feed") {
            header("Accept", "application/json")
        }.execute { res ->
            if (res.status != HttpStatusCode.OK) throw IOException("GTFS-RT HTTP ${res.status.value}")
            res.boundedText()
        }
    }
}

object GtfsRtParser {
    private val json = Json { ignoreUnknownKeys = true }

    private fun JsonElement?.obj(key: String): JsonObject? = (this as? JsonObject)?.get(key) as? JsonObject
    private fun JsonElement?.arr(key: String): JsonArray? = (this as? JsonObject)?.get(key) as? JsonArray
    private fun JsonElement?.str(key: String): String? = ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.contentOrNull
    private fun JsonElement?.int(key: String): Int? = ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.intOrNull
    private fun JsonElement?.long(key: String): Long? = ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.longOrNull
    private fun JsonElement?.double(key: String): Double? = ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.doubleOrNull

    private fun epoch(s: Long?): LocalDateTime? =
        s?.let { runCatching { Instant.fromEpochSeconds(it).toLocalDateTime(ZONE) }.getOrNull() }

    private fun date(s: String?): LocalDate? {
        if (s == null || s.length != 8 || !s.all { it.isDigit() }) return null
        return runCatching { LocalDate(s.take(4).toInt(), s.substring(4, 6).toInt(), s.substring(6).toInt()) }.getOrNull()
    }

    private fun String?.present(): String? = this?.takeIf { it.isNotBlank() }

    /** Parses the body and its entities; a bad entity is dropped, a malformed body throws. */
    private fun <T> feed(body: String, entity: (JsonObject, LocalDateTime) -> T?): Feed<T> {
        val root = json.parseToJsonElement(body)
        if (root !is JsonObject) throw IllegalArgumentException("GTFS-RT body is not an object")
        val at = epoch(root.obj("header").long("timestamp")) ?: nowLocal()
        val items = root.arr("entity").orEmpty().mapNotNull { e ->
            (e as? JsonObject)?.let { runCatching { entity(it, at) }.getOrNull() }
        }
        return Feed(at, items)
    }

    fun vehicles(body: String): Feed<VehiclePosition> {
        return feed(body) { e, header ->
            val v = e.obj("vehicle") ?: return@feed null
            val trip = v.obj("trip")
            val position = v.obj("position").let { p -> wgs84(p.double("latitude"), p.double("longitude")) }
            VehiclePosition(
                tripId = trip.str("trip_id").present() ?: return@feed null,
                routeId = trip.str("route_id").present() ?: return@feed null,
                startDate = date(trip.str("start_date")) ?: return@feed null,
                stopId = v.str("stop_id").present(),
                status = when (v.str("current_status")) {
                    "STOPPED_AT" -> VehicleStatus.STOPPED_AT
                    "INCOMING_AT" -> VehicleStatus.INCOMING_AT
                    else -> VehicleStatus.IN_TRANSIT_TO // the GTFS-RT default
                },
                at = epoch(v.long("timestamp")) ?: header,
                lat = position?.first,
                lon = position?.second,
                vehicleId = v.obj("vehicle").str("id").present(),
            )
        }
    }

    fun tripUpdates(body: String): Feed<TripUpdate> = feed(body) { e, _ ->
        val u = e.obj("trip_update") ?: return@feed null
        val trip = u.obj("trip")
        TripUpdate(
            tripId = trip.str("trip_id").present() ?: return@feed null,
            routeId = trip.str("route_id").present() ?: return@feed null,
            startDate = date(trip.str("start_date")) ?: return@feed null,
            cancelled = trip.str("schedule_relationship") == "CANCELED",
            stops = u.arr("stop_time_update").orEmpty().map { s ->
                StopUpdate(
                    seq = s.int("stop_sequence"),
                    stopId = s.str("stop_id").present(),
                    arrivalDelay = s.obj("arrival").int("delay"),
                    departureDelay = s.obj("departure").int("delay"),
                    skipped = s.str("schedule_relationship") == "SKIPPED",
                )
            },
        )
    }

    private fun translations(o: JsonElement?): Map<String, String> =
        o.arr("translation").orEmpty().mapNotNull { t ->
            val text = t.str("text").present() ?: return@mapNotNull null
            (t.str("language") ?: "") to text
        }.toMap()

    fun alerts(body: String): Feed<Alert> = feed(body) { e, _ ->
        val a = e.obj("alert") ?: return@feed null
        val titles = translations(a.obj("header_text"))
        val texts = translations(a.obj("description_text"))
        if (titles.isEmpty() && texts.isEmpty()) return@feed null
        val entities = a.arr("informed_entity").orEmpty()
        Alert(
            id = e.str("id").present() ?: return@feed null,
            periods = a.arr("active_period").orEmpty().map { epoch(it.long("start")) to epoch(it.long("end")) },
            stopIds = entities.mapNotNull { it.str("stop_id").present() }.toSet(),
            routeIds = entities.mapNotNull { it.str("route_id").present() }.toSet(),
            effect = a.str("effect") ?: "UNKNOWN_EFFECT",
            titles = titles,
            texts = texts,
        )
    }
}
