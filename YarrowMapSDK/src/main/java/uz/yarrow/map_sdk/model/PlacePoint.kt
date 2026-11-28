// Attributes of a POI tapped on the vector map (symbol-layer features in the style), delivered
// through YarrowMapController.onPlaceTap. Decoded directly from the tapped feature's attributes.
//
// Tile attributes are flat scalars (an MVT feature cannot carry an array or an object), so a
// POI's phones and socials arrive serialized into strings, and numbers may arrive as text. The
// decoder reads them tolerantly: a wrong-typed contact field is dropped instead of failing the
// whole POI, which used to make the tap fall through to the building / bare-map handler.
// Gson decodes both types through their @JsonAdapter (`Gson().fromJson(attributes, PlacePoint::class.java)`).

package uz.yarrow.map_sdk.model

import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import com.google.gson.JsonParseException
import com.google.gson.annotations.JsonAdapter
import uz.yarrow.map_sdk.support.JsonValue
import java.lang.reflect.Type

/**
 * A point of interest selected on the map, decoded from the tapped feature's attributes.
 *
 * Only `id` is strict when decoding: it must be a whole JSON number, so labels and buildings whose
 * attributes carry a text id are not taken for POIs. Every other field is optional and read
 * leniently, under the spellings the tiles and the Yarrow web app use.
 */
@JsonAdapter(PlacePointDeserializer::class)
data class PlacePoint(
    val id: Int,
    val name: String? = null,
    val description: String? = null,
    /** The POI's type (`node_type`), which is also its icon name in the Yarrow base style; `"bus_stop"` for a stop. */
    val nodeType: String? = null,
    val address: String? = null,
    /** The POI's phone numbers as written (`null` when it has none); see [phones]. */
    val phone: List<String>? = null,
    val socials: PlaceSocials? = null,
    val website: String? = null,
    val rating: Float? = null,
    val reviewsCount: Int? = null,
    /** The raw opening hours (`working_hours`); parsed in [openingHours]. */
    val workingHours: String? = null,
    val distance: Float? = null,
    /**
     * The public-transport station id for the stop's arrivals: the feature's `station_id`, or,
     * for a bus stop without one, its [id], exactly as the Yarrow web app resolves a tapped stop
     * (`station_id ?? id`). `null` for POIs that are not stops. Left out, it defaults to [id]
     * when [nodeType] is `"bus_stop"`.
     */
    val stationID: Int? = if (nodeType?.lowercase() == BUS_STOP_NODE_TYPE) id else null,
) {
    /** The v2.0 constructor, kept for binary compatibility. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    constructor(
        id: Int, name: String? = null, description: String? = null, nodeType: String? = null,
        address: String? = null, phone: List<String>? = null, socials: PlaceSocials? = null,
        website: String? = null, rating: Float? = null, reviewsCount: Int? = null,
        workingHours: String? = null, distance: Float? = null,
    ) : this(
        id, name, description, nodeType, address, phone, socials, website, rating, reviewsCount, workingHours,
        distance, stationID = if (nodeType?.lowercase() == BUS_STOP_NODE_TYPE) id else null,
    )

    /** The phone numbers, empty when there are none. Dial one with [PlaceContact.phoneURL]. */
    val phones: List<String>
        get() = phone ?: emptyList()

    /** [website] as a URL (`https://` added to a bare host); `null` when absent or unusable. */
    val websiteURL: String?
        get() = website?.let { PlaceContact.websiteURL(it) }

    /** Social profile URLs by network ("telegram", "instagram", "whatsapp", "facebook", ...). */
    val socialLinks: Map<String, String>
        get() = socials?.links ?: emptyMap()

    /** [workingHours] parsed; `null` when absent or not in a format the SDK understands (show the raw text then). */
    val openingHours: OpeningHours?
        get() = workingHours?.let { OpeningHours.parse(it) }

    /** Whether the POI is a public-transport stop (`node_type == "bus_stop"`); open its arrivals with [stationID]. */
    val isBusStop: Boolean
        get() = nodeType?.lowercase() == BUS_STOP_NODE_TYPE

    /** The v2.0 `copy`, kept for binary compatibility. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    fun copy(
        id: Int = this.id, name: String? = this.name, description: String? = this.description,
        nodeType: String? = this.nodeType, address: String? = this.address, phone: List<String>? = this.phone,
        socials: PlaceSocials? = this.socials, website: String? = this.website, rating: Float? = this.rating,
        reviewsCount: Int? = this.reviewsCount, workingHours: String? = this.workingHours,
        distance: Float? = this.distance,
    ): PlacePoint = copy(
        id = id, name = name, description = description, nodeType = nodeType, address = address, phone = phone,
        socials = socials, website = website, rating = rating, reviewsCount = reviewsCount,
        workingHours = workingHours, distance = distance, stationID = stationID,
    )

    companion object {
        /** The `node_type` of public-transport stops. */
        const val BUS_STOP_NODE_TYPE = "bus_stop"

        /**
         * Decodes a feature's attribute object; `null` unless the exact key `id` holds a whole
         * JSON number (`12.0` passes; `"12"`, `1.5` or no id do not).
         */
        internal fun fromAttributes(attributes: Map<String, JsonValue>): PlacePoint? {
            val id = (attributes["id"] as? JsonValue.Num)?.intValue ?: return null
            return fromAttributes(attributes, id)
        }

        internal fun fromAttributes(o: Map<String, JsonValue>, id: Int): PlacePoint {
            val a = PlaceAttributes
            val socials = PlaceSocials.fromAttributes(o)
            val nodeType = a.string(o, "node_type")
            return PlacePoint(
                id = id,
                name = a.string(o, "name"),
                description = a.string(o, "description"),
                nodeType = nodeType,
                address = a.string(o, "address", "full_address", "address_line")
                    ?: a.obj(a.value(o, listOf("address")))?.let { a.string(it, "full_address", "street") },
                phone = a.phones(o)?.takeIf { it.isNotEmpty() },
                socials = socials.takeUnless { it.isEmpty },
                website = a.string(o, "website", "site", "url", "web"),
                rating = a.double(o, "rating")?.toFloat(),
                reviewsCount = a.int(o, "reviews_count", "review_count", "reviewsCount", "rating_count"),
                workingHours = a.string(o, "working_hours", "opening_hours", "openingHours", "hours"),
                distance = a.double(o, "distance")?.toFloat(),
                stationID = a.int(o, "station_id") ?: if (nodeType?.lowercase() == BUS_STOP_NODE_TYPE) id else null,
            )
        }
    }
}

/** Social media links associated with a place. */
@JsonAdapter(PlaceSocialsDeserializer::class)
data class PlaceSocials(
    val facebook: String? = null,
    val instagram: String? = null,
    val telegram: String? = null,
    val whatsapp: String? = null,
    /** Networks beyond the four above, as sent (network name to URL or handle). */
    val others: Map<String, String> = emptyMap(),
) {
    /** The v2.0 constructor, kept for binary compatibility. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    constructor(
        facebook: String? = null, instagram: String? = null, telegram: String? = null, whatsapp: String? = null,
    ) : this(facebook, instagram, telegram, whatsapp, emptyMap())

    /**
     * Every network with a usable value, as profile URLs keyed by the network's lowercased name.
     * Handles become profile URLs (`@yarrow` becomes `https://t.me/yarrow` under "telegram").
     */
    val links: Map<String, String>
        get() {
            val result = LinkedHashMap<String, String>()
            val known = listOf("facebook" to facebook, "instagram" to instagram, "telegram" to telegram, "whatsapp" to whatsapp)
            for ((network, value) in known) {
                value?.let { PlaceContact.socialURL(network, it) }?.let { result[network] = it }
            }
            for ((network, value) in others) {
                val key = network.lowercase()
                if (key in result) continue
                PlaceContact.socialURL(network, value)?.let { result[key] = it }
            }
            return result
        }

    internal val isEmpty: Boolean
        get() = facebook == null && instagram == null && telegram == null && whatsapp == null && others.isEmpty()

    /** The v2.0 `copy`, kept for binary compatibility. */
    @Deprecated("Kept for binary compatibility.", level = DeprecationLevel.HIDDEN)
    fun copy(
        facebook: String? = this.facebook, instagram: String? = this.instagram,
        telegram: String? = this.telegram, whatsapp: String? = this.whatsapp,
    ): PlaceSocials = copy(facebook = facebook, instagram = instagram, telegram = telegram, whatsapp = whatsapp, others = others)

    internal companion object {
        private val KNOWN = setOf("facebook", "instagram", "telegram", "whatsapp")
        private val FLAT_NETWORKS = listOf("telegram", "instagram", "whatsapp", "facebook", "youtube", "tiktok", "twitter")

        /** The socials of a POI: its `socials` object (also as a string) plus flat `telegram` / `instagram` / ... attributes. */
        fun fromAttributes(o: Map<String, JsonValue>): PlaceSocials {
            val nested = PlaceAttributes.obj(PlaceAttributes.value(o, listOf("socials", "social", "social_links"))) ?: emptyMap()
            val merged = LinkedHashMap(nested)
            for (key in FLAT_NETWORKS) {
                if (PlaceAttributes.contains(nested, key)) continue
                PlaceAttributes.value(o, listOf(key))?.let { merged[key] = it }
            }
            return fromSocialsObject(merged)
        }

        /** An object of network to URL or handle. */
        fun fromSocialsObject(o: Map<String, JsonValue>): PlaceSocials {
            val others = LinkedHashMap<String, String>()
            for ((key, value) in o) {
                if (PlaceAttributes.normalize(key) in KNOWN) continue
                PlaceAttributes.text(value)?.let { others[key] = it }
            }
            return PlaceSocials(
                facebook = PlaceAttributes.string(o, "facebook"),
                instagram = PlaceAttributes.string(o, "instagram"),
                telegram = PlaceAttributes.string(o, "telegram"),
                whatsapp = PlaceAttributes.string(o, "whatsapp"),
                others = others,
            )
        }
    }
}

/** Gson entry point for [PlacePoint]: tolerant attribute decoding with a strict numeric `id`. */
internal class PlacePointDeserializer : JsonDeserializer<PlacePoint> {
    override fun deserialize(json: JsonElement, typeOfT: Type, context: JsonDeserializationContext): PlacePoint {
        val attributes = JsonValue.from(json).objectValue ?: throw JsonParseException("POI attributes are not an object")
        return PlacePoint.fromAttributes(attributes) ?: throw JsonParseException("POI attributes without a numeric id")
    }
}

/** Gson entry point for [PlaceSocials]: an object of network to string, also serialized into a string. */
internal class PlaceSocialsDeserializer : JsonDeserializer<PlaceSocials> {
    override fun deserialize(json: JsonElement, typeOfT: Type, context: JsonDeserializationContext): PlaceSocials {
        val obj = PlaceAttributes.obj(JsonValue.from(json)) ?: throw JsonParseException("socials is not an object")
        return PlaceSocials.fromSocialsObject(obj)
    }
}
