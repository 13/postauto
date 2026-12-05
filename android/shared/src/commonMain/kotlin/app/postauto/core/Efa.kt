package app.postauto.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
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

    /**
     * With [arriveBy], [at] is the latest arrival instead of the earliest departure. An end is a stop or EFA place id
     * (`type=any`) or a [Station.hereId] coordinate (`type=coord`).
     */
    suspend fun connections(fromId: String, toId: String, at: LocalDateTime?, count: Int = 6, arriveBy: Boolean = false): Live<Connection> {
        val p = tripParams(fromId, toId, arriveBy).toMutableMap()
        p += mapOf(
            "useRealtime" to "1", "calcNumberOfTrips" to count.toString(), "language" to language,
            // Stop coordinates for the map, as [lat, lon]; EFA's default is a projected grid.
            "coordOutputFormat" to "WGS84[dd.ddddd]",
        )
        at?.let { p += dateParams(it) }
        val body = get("XML_TRIP_REQUEST2", p)
        return EfaParser.parseConnectionResponse(body)
    }

    /**
     * The street geometry of a departure's whole run ([lat, lon] pairs, first stop to last), from its EFA ids
     * ([Departure.lineId], [Departure.tripCode], [Departure.stopPointId]) and planned departure; empty when EFA has
     * none. Throws on network and HTTP errors.
     */
    suspend fun tripPath(lineId: String, tripCode: String, stopPointId: String, planned: LocalDateTime): List<Pair<Double, Double>> {
        val p = mapOf(
            "outputFormat" to "rapidJSON", "coordOutputFormat" to "WGS84[dd.ddddd]", "line" to lineId, "stop" to stopPointId,
            "tripCode" to tripCode, "date" to planned.date.basicIso(), "time" to planned.hm().replace(":", ""),
            "tStOTType" to "all", "useRealtime" to "1",
        )
        return EfaParser.tripPath(get("XML_STOPSEQCOORD_REQUEST", p))
    }

    /**
     * Addresses and POIs matching [q] (stop finder); stops are left out, the offline index has them.
     * EFA matches street names only in the request language ("Rennweg" is not found in Italian, "Via delle Corse"
     * not in German), so both languages are asked at once and merged by id, best match first. A place keeps the
     * name in [language] when that request found it. One failing language still gives the other's results.
     */
    suspend fun places(q: String, limit: Int = 20): List<Station> = coroutineScope {
        val langs = listOf(language) + listOf("de", "it").filter { it != language }
        val results = langs.map { lang ->
            async {
                try {
                    EfaParser.scoredPlaces(get("XML_STOPFINDER_REQUEST", placeParams(q, limit, lang)))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
            }
        }.awaitAll()
        if (results.all { it == null }) error("stop finder failed in every language")
        mergePlaces(results.map { it.orEmpty() }).take(limit)
    }

    private fun placeParams(q: String, limit: Int, lang: String) = mapOf(
        "outputFormat" to "rapidJSON", "type_sf" to "any", "name_sf" to q, "anyObjFilter_sf" to "0",
        "anyMaxSizeHitList" to limit.toString(), "coordOutputFormat" to "WGS84[dd.ddddd]", "language" to lang,
    )

    private fun dateParams(t: LocalDateTime) = mapOf(
        "itdDate" to t.date.basicIso(),
        "itdTime" to t.hm().replace(":", ""),
    )

    companion object {
        /**
         * Merges stop finder results of several languages (the preferred one first): one entry per id with the
         * best match quality, named as the first list that has it; sorted by quality.
         */
        fun mergePlaces(perLanguage: List<List<Pair<Station, Int>>>): List<Station> {
            val best = LinkedHashMap<String, Pair<Station, Int>>()
            for (list in perLanguage) for ((st, q) in list) {
                val seen = best[st.id]
                best[st.id] = if (seen == null) st to q else seen.first to maxOf(seen.second, q)
            }
            return best.values.sortedByDescending { it.second }.map { it.first }
        }

        /**
         * The origin/destination parameters of a trip request, with EFA's proximity footpaths
         * (`ptOptionsActive=1&useProxFootSearch=1`): without them EFA only routes between the two stops themselves, so
         * Dorf Tirol → Meran Theaterplatz meant 221 to Meran station and a change to 201/212 (09:08) instead of 221 to
         * Rennweg and a 174 m walk (09:03), as the official STA app shows. EFA picks the nearby stops and the walking
         * radius itself (up to 535 m seen); `trITMOTvalue100`, `trITDepMOTvalue`/`trITArrMOTvalue` and
         * `trITMOT` change nothing for stop-to-stop requests (checked against the live API, Dec 2026), so none is sent.
         */
        fun tripParams(fromId: String, toId: String, arriveBy: Boolean): Map<String, String> {
            val (ot, on) = point(fromId)
            val (dt, dn) = point(toId)
            return mapOf(
                "outputFormat" to "rapidJSON", "type_origin" to ot, "name_origin" to on,
                "type_destination" to dt, "name_destination" to dn, "itdTripDateTimeDepArr" to if (arriveBy) "arr" else "dep",
                "ptOptionsActive" to "1", "useProxFootSearch" to "1",
            )
        }

        /** EFA type and name of one end: "lon:lat:WGS84[dd.ddddd]" for a coordinate, else the id as is. */
        private fun point(id: String): Pair<String, String> =
            if (id.startsWith(COORD)) "coord" to id.removePrefix(COORD) else "any" to id

        private const val COORD = "coord:"
    }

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

    /**
     * True when EFA marks the ride as wheelchair accessible (`properties.PlanWheelChairAccess` = 1, or the attribute
     * `PLAN_WHEELCHAIRACCESS` on its transportation); EFA never says "no", so otherwise null (unknown).
     */
    private fun wheelchair(o: JsonElement?): Boolean? {
        val flag = o.obj("properties").str("PlanWheelChairAccess") == "1"
        val attr = o.obj("transportation").obj("properties").arr("attributes")
            ?.any { (it as? JsonPrimitive)?.contentOrNull == "PLAN_WHEELCHAIRACCESS" } == true
        return if (flag || attr) true else null
    }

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
                wheelchair = wheelchair(e),
                lineId = t.str("id")?.ifBlank { null },
                tripCode = t.obj("properties").str("tripCode")?.ifBlank { null },
                stopPointId = e.obj("location").str("id")?.ifBlank { null },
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
        val merged = LinkedHashMap<Pair<String, String>, Pair<MutableSet<String>, MutableSet<String>>>()
        for (h in holders) {
            val line = lineLabel(h.obj("transportation")).ifBlank { null }
            for (info in h.arr("infos").orEmpty()) {
                val link = info.arr("infoLinks")?.firstOrNull()
                val title = (link.str("title") ?: link.str("urlText")).orEmpty().trim()
                val text = link.str("content").orEmpty().trim()
                if (title.isEmpty() && text.isEmpty()) continue
                val (lines, ids) = merged.getOrPut(title to text) { LinkedHashSet<String>() to LinkedHashSet() }
                if (line != null) lines += line
                ids += alertIdsOf(info.str("id"))
            }
        }
        return merged.map { (k, v) -> Notice(k.first.ifEmpty { k.second.lineSequence().first() }, k.second, v.first.toList(), v.second.toList()) }
    }

    /** Location types that are not stops: a journey from an address starts and ends with a walk to/from one. */
    private val placeTypes = setOf("address", "singlehouse", "street", "poi", "crossing", "locality", "suburb", "coord")

    private fun stopTime(o: JsonElement?): StopTime {
        val id = o.str("id")
        val parentId = o.obj("parent").str("id")
        val platform = platform(o)
        val place = o.str("type") in placeTypes
        // coordOutputFormat=WGS84[dd.ddddd]: [lat, lon]. The stop point's own, else its stop's; anything else is skipped.
        val coord = (o.coord() ?: o.obj("parent").coord())
        return StopTime(
            // An address id ("streetID:…", "coord:…") cut like a stop id would look like a (nonexistent) station.
            stationId = if (place) null else (parentId?.takeIf { it.startsWith("it:") || it.startsWith("at:") } ?: id)?.let(::stationOf),
            // A stop point's own name is its platform; an address's parent is only the town, and so is a stop's (the
            // end of a footpath: "Meran, Theaterplatz" in "Meran").
            name = (if (place || o.obj("parent").str("type") == "locality") null else o.obj("parent").str("name")) ?: o.str("name").orEmpty(),
            arrPlanned = time(o.str("arrivalTimePlanned")),
            arrEstimated = time(o.str("arrivalTimeEstimated")),
            depPlanned = time(o.str("departureTimePlanned")),
            depEstimated = time(o.str("departureTimeEstimated")),
            platform = platform,
            plannedPlatform = plannedPlatform(o, platform),
            lat = coord?.first,
            lon = coord?.second,
        )
    }

    /** A leg's `coords` (coordOutputFormat=WGS84[dd.ddddd]: [lat, lon] pairs along the way); empty when missing. */
    private fun path(leg: JsonElement?): List<Pair<Double, Double>> =
        leg.arr("coords").orEmpty().mapNotNull { p ->
            val c = (p as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull } ?: return@mapNotNull null
            if (c.size >= 2) wgs84(c[0], c[1]) else null
        }

    /** The whole run's way from an XML_STOPSEQCOORD_REQUEST answer (`leg.coords`); empty when it has none. */
    fun tripPath(body: String): List<Pair<Double, Double>> = path(json.parseToJsonElement(body).obj("leg"))

    private fun JsonElement?.coord(): Pair<Double, Double>? {
        val c = arr("coord")?.map { (it as? JsonPrimitive)?.doubleOrNull } ?: return null
        return if (c.size == 2) wgs84(c[0], c[1]) else null
    }

    fun connections(body: String): List<Connection> = connections(json.parseToJsonElement(body))

    /**
     * Stop finder results that are addresses or POIs, best match first. Stops are skipped (the offline index covers
     * them, with our names), as are towns and districts and results without an id or coordinates.
     */
    fun places(body: String): List<Station> = scoredPlaces(body).map { it.first }

    /** [places] with each result's EFA match quality (higher is better). */
    fun scoredPlaces(body: String): List<Pair<Station, Int>> {
        val root = json.parseToJsonElement(body)
        return root.arr("locations").orEmpty()
            .sortedByDescending { it.int("matchQuality") ?: 0 }
            .mapNotNull { l ->
                val kind = when (l.str("type")) {
                    "singlehouse", "street", "address", "crossing" -> PlaceKind.ADDRESS
                    "poi" -> PlaceKind.POI
                    else -> return@mapNotNull null
                }
                val id = l.str("id")?.ifBlank { null } ?: return@mapNotNull null
                // coordOutputFormat=WGS84[dd.ddddd]: [lat, lon].
                val coord = l.arr("coord")?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }
                if (coord?.size != 2) return@mapNotNull null
                Station(
                    id = id,
                    name = l.str("name") ?: return@mapNotNull null,
                    locality = l.obj("parent").str("name").orEmpty(),
                    kind = kind,
                    lat = coord[0],
                    lon = coord[1],
                ) to (l.int("matchQuality") ?: 0)
            }
            .distinctBy { it.first.id }
    }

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
                    wheelchair = if (m == Mode.WALK) null else wheelchair(l),
                    path = path(l),
                    meters = l.int("distance")?.takeIf { it > 0 },
                )
            }
            if (legs.isEmpty()) null else Connection(legs)
        }
    }
}
