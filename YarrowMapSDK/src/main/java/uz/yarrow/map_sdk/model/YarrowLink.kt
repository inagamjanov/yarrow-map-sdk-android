// Links into the map, in the Yarrow web app's own URL formats, so a link copied on
// map.yarrow.uz opens the right thing in the app and a link shared from the app opens the same
// thing on the web. The app scheme mirrors the web paths with the path's first segment as the
// host: `https://map.yarrow.uz/poi?id=...` <-> `yarrow://poi?id=...`.
//
// Web formats (from the web app's router and its share / "copy link" code):
//
//   /poi?id=&name=&node_type=&lat=&lng=&...    a POI card. The web copies ALL the card's query
//                                              parameters (the tapped feature's attributes);
//                                              `station_id` names a bus stop's station (the web
//                                              loads arrivals by `station_id ?? id`).
//   /poi/busstop?...                           redirects to /poi with the same query
//   /search-out-more/:id                       the same card, by search id
//   /building?id=&lat=&lng=                    a building card (reverse-geocoded address)
//   /?center=lat,lng&z=zoom[&marker=true]      a map position, optionally with a pin. The web
//                                              reads it only when both `center` and `z` are set
//                                              (z in 1...22).
//   /roadmap?aLat=&aLng=&bLat=&bLng=&destinationName=
//                                              a route; the origin is optional (the web then
//                                              routes from the user's location). No stops.
//   /?q=&category=&lat=&lng=&radius=           a search, synced to the URL by the web search;
//                                              `category` (a node type) is a filter, sent to the
//                                              search as such, not text to match.
//
// `station_id` and `category` are read and written beside the cases (stationID(url),
// category(url), webURL(stationID, category)) rather than in them, so hosts' existing `when`s
// over the cases keep compiling.
//
// The web writes queries with `URLSearchParams`, so a space arrives as `+`; parsing reads `+` as
// a space, and building percent-encodes everything but unreserved characters so no reader can
// mistake a literal `+`, `&` or `#` in a name. All parsing works on strings (no android.net.Uri),
// so it behaves the same in JVM unit tests.

package uz.yarrow.map_sdk.model

import android.net.Uri
import uz.yarrow.map_sdk.support.cFixed
import uz.yarrow.map_sdk.support.exactInt
import uz.yarrow.map_sdk.support.isAsciiLetterOrDigit
import uz.yarrow.map_sdk.support.percentDecodeOrNull
import uz.yarrow.map_sdk.support.percentEncode
import uz.yarrow.map_sdk.support.swiftDouble
import uz.yarrow.map_sdk.support.swiftInt
import uz.yarrow.map_sdk.support.swiftTrim
import uz.yarrow.map_sdk.support.swiftTrimWhitespaces

/**
 * A parsed or buildable map link (web `https://map.yarrow.uz/...` or app `yarrow://...`).
 *
 * ```kotlin
 * val link = YarrowLink.parse(intent.data ?: return) ?: return
 * when (link) {
 *     is YarrowLink.Place -> openPlace(link.id, link.coordinate)
 *     is YarrowLink.Point -> controller.animateCamera(link.coordinate, zoom = link.zoom ?: 15.0)
 *     is YarrowLink.Route -> planRoute(from = link.from, to = link.to)
 *     is YarrowLink.Search -> search(link.query, near = link.near)
 * }
 * val share = YarrowLink.Place(id = 42, name = "Café", nodeType = "cafe", coordinate = c).webURL
 * val stop = stopLink.webURL(stationID = 36979)   // a bus stop: the web needs its station
 * ```
 */
sealed class YarrowLink {

    /** The link's main coordinate: the place, the point, the route's destination, or the search's bias center. */
    abstract val coordinate: Coordinate?

    /**
     * A place card: `/poi?id=&name=&node_type=&lat=&lng=` or `/search-out-more/:id`. At least [id]
     * or [coordinate] is set. A bus stop's `station_id`: [YarrowLink.stationID] /
     * `webURL(stationID = ...)`.
     */
    data class Place(
        val id: Int?,
        val name: String?,
        val nodeType: String?,
        override val coordinate: Coordinate?,
    ) : YarrowLink()

    /**
     * A map position (`/?center=lat,lng&z=zoom&marker=true`) or a building / dropped pin
     * (`/building?lat=&lng=`, which parses with `marker = true` and no zoom).
     */
    data class Point(
        override val coordinate: Coordinate,
        val zoom: Double?,
        val marker: Boolean,
    ) : YarrowLink()

    /** A route (`/roadmap?aLat=&aLng=&bLat=&bLng=&destinationName=`); `from == null` means "from my location". */
    data class Route(
        val from: Coordinate?,
        val to: Coordinate,
        val destinationName: String?,
    ) : YarrowLink() {
        override val coordinate: Coordinate
            get() = to
    }

    /**
     * A search (`/?q=&lat=&lng=`), biased around [near] when set. A category search's `category`:
     * [YarrowLink.category] / `webURL(category = ...)`.
     */
    data class Search(
        val query: String,
        val near: Coordinate?,
    ) : YarrowLink() {
        override val coordinate: Coordinate?
            get() = near
    }

    // --- Building ---

    /** The link on the web (`https://map.yarrow.uz/...`), in the exact format the web app reads. */
    val webURL: String
        get() = webURL()

    /** The same link for the app's scheme: `yarrow://poi?...`, `yarrow://roadmap?...`, and `yarrow://map?...` for positions and searches. */
    val appURL: String
        get() = appURL()

    /**
     * [webURL] with the parameters the cases don't carry: a bus stop's `station_id` on a [Place]
     * link (after `node_type`) and a category search's `category` on a [Search] link (after `q`),
     * where the web writes them. Each is ignored on the other links.
     */
    fun webURL(stationID: Int? = null, category: String? = null): String =
        url(prefix = "https://$WEB_HOST/", rootPath = "", stationID = stationID, category = category)

    /** [appURL] with a bus stop's `station_id` / a category search's `category` (see [webURL]). */
    fun appURL(stationID: Int? = null, category: String? = null): String =
        url(prefix = "$APP_SCHEME://", rootPath = "map", stationID = stationID, category = category)

    private fun url(prefix: String, rootPath: String, stationID: Int?, category: String?): String {
        val (path, items) = pathAndQuery(stationID, category)
        val resolvedPath = path.ifEmpty { rootPath }
        val query = items.joinToString("&") { (key, value) -> "$key=${encode(value)}" }
        return prefix + resolvedPath + (if (query.isEmpty()) "" else "?$query")
    }

    /** The web path (without the leading slash) and the query, in the web app's order. */
    private fun pathAndQuery(stationID: Int?, category: String?): Pair<String, List<Pair<String, String>>> =
        when (this) {
            is Place -> {
                val items = mutableListOf<Pair<String, String>>()
                id?.let { items.add("id" to it.toString()) }
                name?.takeIf { it.isNotEmpty() }?.let { items.add("name" to it) }
                nodeType?.takeIf { it.isNotEmpty() }?.let { items.add("node_type" to it) }
                stationID?.let { items.add("station_id" to it.toString()) }
                coordinate?.let {
                    items.add("lat" to format(it.latitude, 6))
                    items.add("lng" to format(it.longitude, 6))
                }
                "poi" to items
            }
            is Point -> {
                // The web's own "share map position" rounds the center to 4 decimals (~11 m); 6
                // keeps a dropped pin exact, and the web parses any precision.
                val items = mutableListOf(
                    "center" to format(coordinate.latitude, 6) + "," + format(coordinate.longitude, 6),
                    "z" to format(zoom?.coerceIn(1.0, 22.0) ?: DEFAULT_POINT_ZOOM, 2),
                )
                if (marker) items.add("marker" to "true")
                "" to items
            }
            is Route -> {
                val items = mutableListOf<Pair<String, String>>()
                from?.let {
                    items.add("aLat" to format(it.latitude, 6))
                    items.add("aLng" to format(it.longitude, 6))
                }
                items.add("bLat" to format(to.latitude, 6))
                items.add("bLng" to format(to.longitude, 6))
                items.add("destinationName" to (destinationName ?: ""))
                "roadmap" to items
            }
            is Search -> {
                val items = mutableListOf("q" to query)
                category?.swiftTrim()?.takeIf { it.isNotEmpty() }?.let { items.add("category" to it) }
                near?.let {
                    items.add("lat" to format(it.latitude, 6))
                    items.add("lng" to format(it.longitude, 6))
                }
                "" to items
            }
        }

    companion object {
        /** The web app's host. */
        const val WEB_HOST = "map.yarrow.uz"

        /**
         * The app's URL scheme (`yarrow://`). Declare it in an intent filter
         * (`<data android:scheme="yarrow"/>`) to receive [appURL]s; web links need verified App
         * Links for `map.yarrow.uz` (an `assetlinks.json` on the web host).
         */
        const val APP_SCHEME = "yarrow"

        /** The zoom a [Point] link without one is shared with: the web ignores a `center` without `z`. */
        const val DEFAULT_POINT_ZOOM = 17.0

        // --- Parsing ---

        /**
         * Parses a web link (`https://map.yarrow.uz/...`, also `http`, `www.` and any case) or an
         * app link (`yarrow://...`). `null` for other hosts, unknown paths, and links missing what
         * they need (a route without its destination, a place with neither an id nor a
         * coordinate, an empty search).
         */
        fun parse(url: String): YarrowLink? {
            val (path, query) = components(url) ?: return null
            val q = QueryReader(query)
            return when (path.firstOrNull() ?: "") {
                // "/poi/busstop" redirects to "/poi" with the same query.
                "poi" -> if (path.size == 1 || (path.size == 2 && path[1] == "busstop")) placeLink(q, null) else null
                "search-out-more" -> {
                    val id = if (path.size == 2) swiftInt(path[1]) else null
                    if (id != null) placeLink(q, id) else null
                }
                "building" -> q.coordinate("lat", "lng")?.let { Point(it, zoom = null, marker = true) }
                "roadmap" -> q.coordinate("bLat", "bLng")?.let { to ->
                    Route(from = q.coordinate("aLat", "aLng"), to = to, destinationName = q.text("destinationName"))
                }
                "", "map", "search" -> {
                    if (path.size > 1) return null
                    val near = q.coordinate("lat", "lng")
                    val searchText = q.text("q") ?: q.text("category")
                    val center = q.center
                    when {
                        searchText != null -> Search(searchText, near ?: center)
                        center != null -> Point(
                            center,
                            zoom = q.number("z")?.takeIf { it in 1.0..22.0 },
                            marker = q.text("marker")?.lowercase() == "true",
                        )
                        else -> null
                    }
                }
                else -> null
            }
        }

        /** Parses a deep link delivered to the app (`intent.data`); see [parse]. */
        fun parse(url: Uri): YarrowLink? = parse(url.toString())

        /** Parses link text as pasted: a URL, with or without its scheme ("map.yarrow.uz/poi?id=5"). */
        fun fromString(string: String): YarrowLink? {
            val text = string.swiftTrim()
            if (text.isEmpty()) return null
            if (hasScheme(text)) parse(text)?.let { return it }
            return parse("https://$text")
        }

        /**
         * A bus stop's station (`station_id`) in a place link (`/poi`, `/search-out-more/:id`),
         * as a whole number (also when written "36979.0"); `null` for other links. The web loads
         * a stop's arrivals by `station_id ?? id`, and a search id is not a station id (stop
         * "Uchrashuv": search id 290991, station 36979), so open the stop by this when it is set.
         */
        fun stationID(url: String): Int? {
            val (path, query) = components(url) ?: return null
            if (path.firstOrNull() != "poi" && path.firstOrNull() != "search-out-more") return null
            return QueryReader(query).integer("station_id")
        }

        /** [stationID] of a deep link delivered to the app. */
        fun stationID(url: Uri): Int? = stationID(url.toString())

        /**
         * A category search's node type (`category`, e.g. "pharmacy") in a search link; `null` for
         * other links. The web's "search nearby" chips link `/?q=pharmacy&category=pharmacy&lat=&lng=`
         * and its search sends `category` as a filter rather than matching `q` as text: pass it as
         * `SearchOptions.category` (with `near` and a radius) instead of searching the slug as text.
         */
        fun category(url: String): String? {
            val (path, query) = components(url) ?: return null
            if (path.size > 1 || (path.firstOrNull() ?: "") !in setOf("", "map", "search")) return null
            return QueryReader(query).text("category")
        }

        /** [category] of a deep link delivered to the app. */
        fun category(url: Uri): String? = category(url.toString())

        private fun placeLink(q: QueryReader, pathID: Int?): YarrowLink? {
            val id = pathID ?: q.integer("id")
            val coordinate = q.coordinate("lat", "lng")
            if (id == null && coordinate == null) return null
            return Place(id = id, name = q.text("name"), nodeType = q.text("node_type"), coordinate = coordinate)
        }

        /** Whether [text] starts with a URL scheme (`letter *(letter / digit / "+" / "-" / ".") ":"`). */
        private fun hasScheme(text: String): Boolean {
            val colon = text.indexOf(':')
            if (colon <= 0) return false
            val scheme = text.substring(0, colon)
            return scheme[0].let { it in 'a'..'z' || it in 'A'..'Z' } &&
                scheme.all { it.isAsciiLetterOrDigit || it == '+' || it == '-' || it == '.' }
        }

        /** The path segments and the percent-encoded query of a Yarrow URL; `null` for any other URL. */
        private fun components(url: String): Pair<List<String>, String?>? {
            if (!hasScheme(url)) return null
            val colon = url.indexOf(':')
            val scheme = url.substring(0, colon).lowercase()
            var rest = url.substring(colon + 1)
            rest.indexOf('#').takeIf { it >= 0 }?.let { rest = rest.substring(0, it) }
            var query: String? = null
            rest.indexOf('?').takeIf { it >= 0 }?.let {
                query = rest.substring(it + 1)
                rest = rest.substring(0, it)
            }
            var host: String? = null
            if (rest.startsWith("//")) {
                val end = rest.indexOf('/', 2).let { if (it < 0) rest.length else it }
                val authority = rest.substring(2, end)
                rest = rest.substring(end)
                val hostPort = authority.substringAfterLast('@')
                val rawHost = if (hostPort.startsWith("[")) hostPort.substringBefore(']') + "]" else hostPort.substringBefore(':')
                host = (percentDecodeOrNull(rawHost) ?: rawHost).lowercase()
            }
            val segments = rest.split('/').filter { it.isNotEmpty() }.map { percentDecodeOrNull(it) ?: it }
            return when (scheme) {
                // yarrow://poi?... : the host is the first path segment.
                APP_SCHEME -> {
                    val first = host.orEmpty()
                    (if (first.isEmpty()) segments else listOf(first) + segments) to query
                }
                "https", "http" -> if (host == WEB_HOST || host == "www.$WEB_HOST") segments to query else null
                else -> null
            }
        }

        /** A number without exponent or trailing zeros, "." as the decimal point: 41.311081, 16.5. */
        private fun format(value: Double, digits: Int): String {
            var text = cFixed(value, digits)
            if (text.contains('.')) text = text.trimEnd('0').trimEnd('.')
            return if (text == "-0") "0" else text
        }

        /**
         * Percent-encodes all but RFC 3986 unreserved characters and `,`, which the web writes
         * literally in `center=lat,lng` and which no query reader splits on. A space becomes `%20`,
         * which the web's `URLSearchParams` decodes like `+`.
         */
        private fun encode(value: String): String =
            percentEncode(value) { it.isAsciiLetterOrDigit || it == '-' || it == '.' || it == '_' || it == '~' || it == ',' }
    }
}

/**
 * Reads a form-encoded query the way the web app's `URLSearchParams` does: `+` is a space, the
 * first occurrence of a repeated key wins.
 */
private class QueryReader(percentEncodedQuery: String?) {

    private val values = HashMap<String, String>()

    init {
        for (pair in (percentEncodedQuery ?: "").split('&')) {
            if (pair.isEmpty()) continue
            val parts = pair.split("=", limit = 2)
            val key = decode(parts[0])
            if (key.isEmpty() || key in values) continue
            values[key] = if (parts.size > 1) decode(parts[1]) else ""
        }
    }

    private fun decode(raw: String): String {
        val spaced = raw.replace('+', ' ')
        return percentDecodeOrNull(spaced) ?: spaced
    }

    /** Trimmed, non-empty text. */
    fun text(key: String): String? {
        val raw = values[key]?.swiftTrim() ?: return null
        if (raw.isEmpty() || raw == "undefined" || raw == "null") return null
        return raw
    }

    /** A finite number (JavaScript `parseFloat` also accepts trailing text; the web never adds any). */
    fun number(key: String): Double? = text(key)?.let { swiftDouble(it) }?.takeIf { it.isFinite() }

    fun integer(key: String): Int? {
        val text = text(key) ?: return null
        return swiftInt(text) ?: swiftDouble(text)?.exactInt()
    }

    /** A valid coordinate from two keys. */
    fun coordinate(lat: String, lng: String): Coordinate? {
        val latitude = number(lat) ?: return null
        val longitude = number(lng) ?: return null
        return valid(latitude, longitude)
    }

    /** `center=lat,lng`. */
    val center: Coordinate?
        get() {
            val text = text("center") ?: return null
            val parts = text.split(',').filter { it.isNotEmpty() }.map { it.swiftTrimWhitespaces() }
            if (parts.size != 2) return null
            val latitude = swiftDouble(parts[0]) ?: return null
            val longitude = swiftDouble(parts[1]) ?: return null
            return valid(latitude, longitude)
        }

    private fun valid(latitude: Double, longitude: Double): Coordinate? {
        if (!latitude.isFinite() || !longitude.isFinite() || latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
        return Coordinate(latitude, longitude)
    }
}
