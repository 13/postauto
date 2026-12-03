package app.postauto.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import io.ktor.client.HttpClient
import io.ktor.client.request.prepareGet
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toLocalDateTime
import kotlinx.io.IOException
import kotlin.time.Instant

/** Client for the EFA API behind suedtirolmobil.info (live data incl. delays). */
class EfaClient(
    private val http: HttpClient = sharedHttpClient,
    private val baseUrl: String = "https://efa.sta.bz.it/apb/",
    private val language: String = "de",
) {
    suspend fun departures(stationId: String, at: LocalDateTime?, limit: Int = 30): Live<Departure> {
        val p = mutableMapOf(
            "outputFormat" to "rapidJSON", "type_dm" to "any", "name_dm" to stationId, "mode" to "direct",
            "useRealtime" to "1", "limit" to limit.toString(), "language" to language,
        )
        at?.let { p += dateParams(it) }
        val body = get("XML_DM_REQUEST", p)
        return EfaParser.parseDepartureResponse(body, stationId)
    }

    /** With [arriveBy], [at] is the latest arrival instead of the earliest departure. */
    suspend fun connections(fromId: String, toId: String, at: LocalDateTime?, count: Int = 6, arriveBy: Boolean = false): Live<Connection> {
        val p = mutableMapOf(
            "outputFormat" to "rapidJSON", "type_origin" to "any", "name_origin" to fromId,
            "type_destination" to "any", "name_destination" to toId, "itdTripDateTimeDepArr" to if (arriveBy) "arr" else "dep",
            "useRealtime" to "1", "calcNumberOfTrips" to count.toString(), "language" to language,
        )
        at?.let { p += dateParams(it) }
        val body = get("XML_TRIP_REQUEST2", p)
        return EfaParser.parseConnectionResponse(body)
    }

    private fun dateParams(t: LocalDateTime) = mapOf(
        "itdDate" to t.date.basicIso(),
        "itdTime" to t.hm().replace(":", ""),
    )

    private suspend fun get(endpoint: String, params: Map<String, String>): String {
        // prepareGet + execute streams the body; a plain get() would first save all of it in memory.
        return http.prepareGet("$baseUrl$endpoint") {
            params.forEach { (k, v) -> parameter(k, v) }
            header("Accept", "application/json")
        }.execute { res ->
            if (res.status != HttpStatusCode.OK) throw IOException("EFA HTTP ${res.status.value}")
            res.boundedText()
        }
    }
}

object EfaParser {
    private val json = Json { ignoreUnknownKeys = true }

    private fun JsonElement?.obj(key: String): JsonObject? = (this as? JsonObject)?.get(key) as? JsonObject
    private fun JsonElement?.arr(key: String): JsonArray? = (this as? JsonObject)?.get(key) as? JsonArray
    private fun JsonElement?.str(key: String): String? = ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.contentOrNull
    private fun JsonElement?.int(key: String): Int? = ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.intOrNull
    private fun JsonElement?.bool(key: String): Boolean = ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.booleanOrNull ?: false

    fun time(iso: String?): LocalDateTime? =
        iso?.let { runCatching { Instant.parse(it).toLocalDateTime(ZONE) }.getOrNull() }

    fun mode(productClass: Int?): Mode = when (productClass) {
        0, 1, 13, 14, 15, 16 -> Mode.TRAIN
        5, 6, 7, 10, 17, 19 -> Mode.BUS
        8 -> Mode.CABLEWAY
        97, 98, 99, 100, 107 -> Mode.WALK
        null -> Mode.OTHER
        else -> Mode.OTHER
    }

    /** Bus "221"; trains use the category ("REG", "R", "EC") because the train number means little to riders. */
    fun lineLabel(t: JsonObject?): String {
        val number = t.str("number").orEmpty()
        val m = mode(t.obj("product").int("class"))
        if (m == Mode.TRAIN) {
            val dis = t.str("disassembledName").orEmpty()
            if (dis.isNotBlank() && dis.any { !it.isDigit() }) return dis
            return t.str("name")?.substringBefore(' ')?.ifBlank { null } ?: number
        }
        return number.ifBlank { t.str("disassembledName").orEmpty() }
    }

    private fun cancelled(o: JsonElement?): Boolean =
        o.bool("isCancelled") || (o.arr("realtimeStatus")?.any { (it as? JsonPrimitive)?.contentOrNull?.contains("CANCEL") == true } ?: false)

    private fun platform(loc: JsonElement?): String? {
        val props = loc.obj("properties")
        return props.str("platformName")?.ifBlank { null }
            ?: loc.str("disassembledName")?.takeIf { loc.str("type") == "platform" && it.length <= 4 }
    }

    /** The scheduled platform, only when it is known and differs from the live one. */
    private fun plannedPlatform(loc: JsonElement?, live: String?): String? =
        loc.obj("properties").str("plannedPlatformName")?.takeIf { it.isNotBlank() && it != live }

    /** Departures and notices of one XML_DM_REQUEST answer, from a single parse of [body]. */
    fun parseDepartureResponse(body: String, stationId: String): Live<Departure> {
        val root = json.parseToJsonElement(body)
        return Live(departures(root, stationId), notices(root))
    }

    /** Connections and notices of one XML_TRIP_REQUEST2 answer, from a single parse of [body]. */
    fun parseConnectionResponse(body: String): Live<Connection> {
        val root = json.parseToJsonElement(body)
        return Live(connections(root), notices(root))
    }

    fun departures(body: String, stationId: String): List<Departure> = departures(json.parseToJsonElement(body), stationId)

    private fun departures(root: JsonElement, stationId: String): List<Departure> {
        return root.arr("stopEvents").orEmpty().mapNotNull { e ->
            val planned = time(e.str("departureTimePlanned")) ?: return@mapNotNull null
            val t = e.obj("transportation")
            val platform = platform(e.obj("location"))
            Departure(
                planned = planned,
                estimated = time(e.str("departureTimeEstimated")),
                line = lineLabel(t),
                mode = mode(t.obj("product").int("class")),
                destination = t.obj("destination").str("name").orEmpty(),
                platform = platform,
                cancelled = cancelled(e),
                stationId = stationId,
                tracked = e.bool("isRealtimeControlled"),
                plannedPlatform = plannedPlatform(e.obj("location"), platform),
            )
        }
    }

    /**
     * Notices attached to departures (stopEvents) or journey legs. EFA repeats the same text once per departure
     * with different ids, so they are merged by title and text, collecting the affected lines.
     */
    fun notices(body: String): List<Notice> = notices(json.parseToJsonElement(body))

    private fun notices(root: JsonElement): List<Notice> {
        val holders = root.arr("stopEvents").orEmpty() +
            root.arr("journeys").orEmpty().flatMap { it.arr("legs").orEmpty() }
        val merged = LinkedHashMap<Pair<String, String>, MutableSet<String>>()
        for (h in holders) {
            val line = lineLabel(h.obj("transportation")).ifBlank { null }
            for (info in h.arr("infos").orEmpty()) {
                val link = info.arr("infoLinks")?.firstOrNull()
                val title = (link.str("title") ?: link.str("urlText")).orEmpty().trim()
                val text = link.str("content").orEmpty().trim()
                if (title.isEmpty() && text.isEmpty()) continue
                val lines = merged.getOrPut(title to text) { LinkedHashSet() }
                if (line != null) lines += line
            }
        }
        return merged.map { (k, lines) -> Notice(k.first.ifEmpty { k.second.lineSequence().first() }, k.second, lines.toList()) }
    }

    private fun stopTime(o: JsonElement?): StopTime {
        val id = o.str("id")
        val parentId = o.obj("parent").str("id")
        val platform = platform(o)
        return StopTime(
            stationId = (parentId?.takeIf { it.startsWith("it:") || it.startsWith("at:") } ?: id)?.let(::stationOf),
            name = o.obj("parent").str("name") ?: o.str("name").orEmpty(),
            arrPlanned = time(o.str("arrivalTimePlanned")),
            arrEstimated = time(o.str("arrivalTimeEstimated")),
            depPlanned = time(o.str("departureTimePlanned")),
            depEstimated = time(o.str("departureTimeEstimated")),
            platform = platform,
            plannedPlatform = plannedPlatform(o, platform),
        )
    }

    fun connections(body: String): List<Connection> = connections(json.parseToJsonElement(body))

    private fun connections(root: JsonElement): List<Connection> {
        return root.arr("journeys").orEmpty().mapNotNull { j ->
            val legs = j.arr("legs").orEmpty().map { l ->
                val t = l.obj("transportation")
                val m = mode(t.obj("product").int("class"))
                Leg(
                    line = if (m == Mode.WALK) null else lineLabel(t),
                    mode = m,
                    direction = t.obj("destination").str("name").orEmpty(),
                    from = stopTime(l.obj("origin")),
                    to = stopTime(l.obj("destination")),
                    stops = l.arr("stopSequence").orEmpty().map { stopTime(it) },
                    cancelled = cancelled(l),
                    tracked = l.bool("isRealtimeControlled"),
                )
            }
            if (legs.isEmpty()) null else Connection(legs)
        }
    }
}
