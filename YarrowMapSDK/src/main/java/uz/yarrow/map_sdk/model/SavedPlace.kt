// Public value types returned by SavedPlacesManager: the signed-in user's saved places (home,
// work, favourites) and the folders that group them (/api/map-service/places, /folders).
// The backend publishes request schemas only (SavePlaceSchema, SaveFolderSchema, ...); its
// responses are untyped, so these models mirror the request schemas and are filled by tolerant
// decoders (see model/dto/MapServiceDTO.kt).

package uz.yarrow.map_sdk.model

import java.time.Instant

/** The kind of a saved place: the backend's `PlaceType` enum. [wireValue] is sent in request bodies. */
enum class SavedPlaceType(val wireValue: String) {
    /** The user's home address. Apps usually show at most one. */
    HOME("PLACE_TYPE_HOME"),

    /** The user's work address. Apps usually show at most one. */
    WORK("PLACE_TYPE_WORK"),

    /** Any other bookmarked place. */
    CUSTOM("PLACE_TYPE_CUSTOM");

    companion object {
        private const val PREFIX = "PLACE_TYPE_"

        /**
         * Parses a wire value leniently: the exact enum name (`"PLACE_TYPE_HOME"`) as well as the
         * short or lowercase forms (`"HOME"`, `"home"`), because the response encoding is
         * unverified. `null` when the value is unknown.
         */
        fun fromWire(value: String?): SavedPlaceType? {
            val name = value?.trim()?.uppercase()?.removePrefix(PREFIX) ?: return null
            return entries.firstOrNull { it.wireValue == PREFIX + name }
        }
    }
}

/**
 * A place the signed-in user saved (`/api/map-service/places`).
 *
 * Response bodies are undocumented, so every field except [id] is decoded leniently: ids and
 * numbers may arrive as numbers or strings, keys as `snake_case` or `camelCase`, and missing
 * fields fall back to the defaults noted on each property.
 */
data class SavedPlace(
    /** Server identifier; pass it to `SavedPlacesManager.updatePlace` / `deletePlace`. */
    val id: Int,
    /**
     * Home, work, or custom. A missing or unrecognized wire value reads as [SavedPlaceType.CUSTOM],
     * the generic bucket, so a newer backend enum member never hides the place.
     */
    val type: SavedPlaceType,
    /** The user-given name. Empty when the backend omits it. */
    val name: String,
    /** Where the place is. `null` only when the response carries no recognizable coordinate. */
    val coordinate: Coordinate?,
    /** Free-form address text saved with the place, if any. */
    val address: String? = null,
    /**
     * The folder the place belongs to; `null` when it is not in a folder (the backend reports no
     * `folder_id`, or protobuf's unset `0`). Pass it unchanged as `folderId` to
     * `SavedPlacesManager.updatePlace` to keep the place where it is.
     */
    val folderId: Int? = null,
    /** Creation time, when the backend reports it. */
    val createdAt: Instant? = null,
    /** Last modification time, when the backend reports it. */
    val updatedAt: Instant? = null,
)

/**
 * A user-defined folder of saved places (`/api/map-service/folders`). Decoded as leniently as
 * [SavedPlace].
 */
data class SavedPlaceFolder(
    /** Server identifier; use it as `folderId` when saving places and for update / delete. */
    val id: Int,
    /** The folder name. Empty when the backend omits it. */
    val name: String,
    /** Optional free-form description. */
    val description: String? = null,
    /**
     * Whether the folder's places should be shown on the map (`is_show_up` on the wire). A list
     * row without the field reads as `false`: the gateway serializes protobuf replies with default
     * values dropped, and `false` is the only value that gets dropped.
     */
    val isShownOnMap: Boolean = true,
    /**
     * The folder's places when the backend embeds them in the folder list; empty otherwise: load
     * them with `SavedPlacesManager.places(inFolder)`.
     */
    val places: List<SavedPlace> = emptyList(),
    /** Creation time, when the backend reports it. */
    val createdAt: Instant? = null,
    /** Last modification time, when the backend reports it. */
    val updatedAt: Instant? = null,
)
