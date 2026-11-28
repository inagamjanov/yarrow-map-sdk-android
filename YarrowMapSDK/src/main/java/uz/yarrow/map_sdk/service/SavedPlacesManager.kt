// The signed-in user's saved places (home, work, favourites) and the folders that group them,
// over /api/map-service/places and /api/map-service/folders. Every call acts on behalf of a
// signed-in user, so the manager takes an authorization callback that supplies the current access
// token, as MapEditorManager does.

package uz.yarrow.map_sdk.service

import com.google.gson.JsonElement
import uz.yarrow.map_sdk.core.Endpoint
import uz.yarrow.map_sdk.core.Transport
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.core.createPlaceFolder
import uz.yarrow.map_sdk.core.createSavedPlace
import uz.yarrow.map_sdk.core.deletePlaceFolder
import uz.yarrow.map_sdk.core.deleteSavedPlace
import uz.yarrow.map_sdk.core.placeFolders
import uz.yarrow.map_sdk.core.savedPlaces
import uz.yarrow.map_sdk.core.send
import uz.yarrow.map_sdk.core.updatePlaceFolder
import uz.yarrow.map_sdk.core.updateSavedPlace
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.SavedPlace
import uz.yarrow.map_sdk.model.SavedPlaceFolder
import uz.yarrow.map_sdk.model.SavedPlaceType
import uz.yarrow.map_sdk.model.dto.FolderCreateBody
import uz.yarrow.map_sdk.model.dto.FolderPatchBody
import uz.yarrow.map_sdk.model.dto.MapServiceItemDTO
import uz.yarrow.map_sdk.model.dto.MapServiceListDTO
import uz.yarrow.map_sdk.model.dto.PlaceFolderDTO
import uz.yarrow.map_sdk.model.dto.SavedPlaceCreateBody
import uz.yarrow.map_sdk.model.dto.SavedPlaceDTO
import uz.yarrow.map_sdk.model.dto.SavedPlacePatchBody
import uz.yarrow.map_sdk.support.YarrowResult

/**
 * Lists, saves, edits, and deletes the signed-in user's saved places and place folders.
 *
 * ```
 * val saved = SavedPlacesManager { session.accessToken }
 * val work = saved.createFolder(name = "Work trips")
 * saved.savePlace(name = "Office", at = coordinate, type = SavedPlaceType.WORK, folderId = work?.id)
 * val places = saved.places()
 * ```
 *
 * **Errors.** Failures surface as `YarrowError`. Observed live: without a token every endpoint
 * answers `401 {"detail":"Not authenticated"}` (`YarrowError.Http(401, "Not authenticated")`);
 * with an invalid or expired token the gateway answers `502 {"detail":"Auth service unavailable"}`
 * (`YarrowError.Http(502, ...)`) rather than a 401: treat that as "sign in again" too. A
 * coordinate that is not finite or lies outside +-90 / +-180 throws `YarrowError.Unsupported`
 * before any request.
 *
 * **Responses.** The backend documents request bodies only. Results are decoded leniently from
 * whatever the endpoints return (see [SavedPlace]); mutations return the affected object when the
 * response carries it, and `null` when the backend only acknowledges: reload with [folders] /
 * [places] then. A list response in a shape the SDK cannot read throws `YarrowError.Decoding`
 * rather than reading as an empty list; only an empty response (`[]`, `{}`, `null`, an empty list
 * under its key) is `[]`. A delete succeeds on any 2xx, including one with an empty body.
 *
 * @param authorization called before each request to obtain the user's current access token;
 *   return `null` when no user is signed in.
 */
class SavedPlacesManager(
    private val authorization: () -> String? = { null },
) {

    private val transport = Transport()

    /** Convenience for a fixed token. */
    constructor(token: String) : this({ token })

    // --- Folders ---

    /**
     * The user's folders (`GET /api/map-service/folders`). A folder's `places` are filled only when
     * the backend embeds them; otherwise load them with [places].
     *
     * Throws `YarrowError.Decoding` when the response is not a recognisable folder list.
     */
    suspend fun folders(): List<SavedPlaceFolder> {
        val json = transport.send<JsonElement?>(Endpoint.placeFolders(authorization()))
        return MapServiceListDTO.decode(json, PlaceFolderDTO).mapNotNull { it.mapped() }
    }

    /**
     * Creates a folder (`POST /api/map-service/folders`).
     *
     * @param name the folder name (required by the backend).
     * @param description optional free-form description.
     * @param isShownOnMap whether the folder's places should be shown on the map (`is_show_up`; the
     *   backend's default is `true`).
     * @return the new folder (the response's fields, completed from the request when the backend
     *   echoes only the new id), or `null` when the response carries no id at all.
     */
    suspend fun createFolder(name: String, description: String? = null, isShownOnMap: Boolean = true): SavedPlaceFolder? {
        val body = FolderCreateBody(name = name, description = description, isShowUp = isShownOnMap)
        val json = transport.send<JsonElement?>(Endpoint.createPlaceFolder(body, authorization()))
        return MapServiceItemDTO.decode(json, PlaceFolderDTO)?.mapped(creating = body)
    }

    /**
     * Edits a folder (`PATCH /api/map-service/folders/{id}`). Only the non-`null` arguments are
     * sent; omitted fields stay unchanged.
     *
     * @return the updated folder when the response echoes it in full, otherwise `null`.
     */
    suspend fun updateFolder(
        id: Int,
        name: String? = null,
        description: String? = null,
        isShownOnMap: Boolean? = null,
    ): SavedPlaceFolder? {
        val body = FolderPatchBody(name = name, description = description, isShowUp = isShownOnMap)
        val json = transport.send<JsonElement?>(Endpoint.updatePlaceFolder(id, body, authorization()))
        // An update response that is only an acknowledgement (or just an id) cannot describe the
        // folder's untouched fields, so it is not turned into a partial model.
        val folder = MapServiceItemDTO.decode(json, PlaceFolderDTO)?.takeIf { it.isComplete } ?: return null
        return folder.mapped()
    }

    /**
     * Deletes a folder (`DELETE /api/map-service/folders/{id}`). What happens to the folder's places
     * is decided by the backend. Any 2xx is success, whatever its body (none, `null`, or an
     * acknowledgement).
     */
    suspend fun deleteFolder(id: Int) {
        transport.send<JsonElement?>(Endpoint.deletePlaceFolder(id, authorization()))
    }

    // --- Places ---

    /**
     * The user's saved places (`GET /api/map-service/places`).
     *
     * @param inFolder limits the list to one folder; `null` sends no filter and returns whatever the
     *   backend lists by default.
     *
     * Throws `YarrowError.Decoding` when the response is not a recognisable place list, e.g. the
     * folder itself without its places, which is never read as a place.
     */
    suspend fun places(inFolder: Int? = null): List<SavedPlace> {
        val json = transport.send<JsonElement?>(Endpoint.savedPlaces(inFolder, authorization()))
        return MapServiceListDTO.decode(json, SavedPlaceDTO).mapNotNull { it.mapped() }
    }

    /**
     * Saves a place (`POST /api/map-service/places`).
     *
     * @param name the display name (required by the backend).
     * @param at where the place is: finite, latitude within +-90 and longitude within +-180 (the
     *   backend's limits). Anything else throws `YarrowError.Unsupported` without a request.
     * @param type home, work, or custom.
     * @param address optional address text to store with the place.
     * @param folderId the folder to put the place in; `null` saves it outside any folder.
     * @return the saved place (the response's fields, completed from the request when the backend
     *   echoes only the new id), or `null` when the response carries no id at all.
     */
    suspend fun savePlace(
        name: String,
        at: Coordinate,
        type: SavedPlaceType = SavedPlaceType.CUSTOM,
        address: String? = null,
        folderId: Int? = null,
    ): SavedPlace? {
        validate(at)
        val body = SavedPlaceCreateBody(
            type = type.wireValue, name = name, lat = at.latitude, lng = at.longitude, folderId = folderId, address = address,
        )
        val json = transport.send<JsonElement?>(Endpoint.createSavedPlace(body, authorization()))
        return MapServiceItemDTO.decode(json, SavedPlaceDTO)?.mapped(creating = body)
    }

    /**
     * Edits a saved place (`PATCH /api/map-service/places/{id}`). The optional arguments are sent
     * only when non-`null`; omitted fields stay unchanged.
     *
     * ```
     * saved.updatePlace(id = place.id, folderId = place.folderId, name = "Gym")
     * ```
     *
     * @param folderId the folder the place should be in after the update, **sent on every update**
     *   because the backend requires it (`UpdatePlaceSchema` makes `folder_id` a mandatory integer).
     *   Pass the place's current `folderId` to keep it where it is, or another folder's id to move
     *   it. `null` (a place outside any folder) is sent as `0`, protobuf's default for an unset id,
     *   which is also how the SDK reads a place's `folder_id` of `0`. That the backend stores `0` as
     *   "no folder" is inferred from its protobuf wire format and awaits backend confirmation.
     * @param coordinate moves the place (sends both `lat` and `lng`). Must be finite and within
     *   +-90 / +-180, or the call throws `YarrowError.Unsupported` without a request.
     * @return the updated place when the response echoes it in full, otherwise `null`.
     */
    suspend fun updatePlace(
        id: Int,
        folderId: Int?,
        name: String? = null,
        type: SavedPlaceType? = null,
        coordinate: Coordinate? = null,
        address: String? = null,
    ): SavedPlace? {
        coordinate?.let { validate(it) }
        val body = SavedPlacePatchBody(
            folderId = folderId ?: NO_FOLDER_ID,
            type = type?.wireValue,
            name = name,
            address = address,
            lat = coordinate?.latitude,
            lng = coordinate?.longitude,
        )
        val json = transport.send<JsonElement?>(Endpoint.updateSavedPlace(id, body, authorization()))
        val place = MapServiceItemDTO.decode(json, SavedPlaceDTO)?.takeIf { it.isComplete } ?: return null
        return place.mapped()
    }

    /**
     * Deletes a saved place (`DELETE /api/map-service/places/{id}`). Any 2xx is success, whatever
     * its body (none, `null`, or an acknowledgement).
     */
    suspend fun deletePlace(id: Int) {
        transport.send<JsonElement?>(Endpoint.deleteSavedPlace(id, authorization()))
    }

    // --- Callback overloads ---

    /** Callback overload of [folders]; delivered on the main thread. */
    fun folders(callback: (YarrowResult<List<SavedPlaceFolder>>) -> Unit) {
        runCallback(callback) { folders() }
    }

    /** Callback overload of [createFolder]; delivered on the main thread. */
    fun createFolder(
        name: String,
        description: String? = null,
        isShownOnMap: Boolean = true,
        callback: (YarrowResult<SavedPlaceFolder?>) -> Unit,
    ) {
        runCallback(callback) { createFolder(name, description, isShownOnMap) }
    }

    /** Callback overload of [updateFolder]; delivered on the main thread. */
    fun updateFolder(
        id: Int,
        name: String? = null,
        description: String? = null,
        isShownOnMap: Boolean? = null,
        callback: (YarrowResult<SavedPlaceFolder?>) -> Unit,
    ) {
        runCallback(callback) { updateFolder(id, name, description, isShownOnMap) }
    }

    /** Callback overload of [deleteFolder]; delivered on the main thread. */
    fun deleteFolder(id: Int, callback: (YarrowResult<Unit>) -> Unit) {
        runCallback(callback) { deleteFolder(id) }
    }

    /** Callback overload of [places]; delivered on the main thread. */
    fun places(inFolder: Int? = null, callback: (YarrowResult<List<SavedPlace>>) -> Unit) {
        runCallback(callback) { places(inFolder) }
    }

    /** Callback overload of [savePlace]; delivered on the main thread. */
    fun savePlace(
        name: String,
        at: Coordinate,
        type: SavedPlaceType = SavedPlaceType.CUSTOM,
        address: String? = null,
        folderId: Int? = null,
        callback: (YarrowResult<SavedPlace?>) -> Unit,
    ) {
        runCallback(callback) { savePlace(name, at, type, address, folderId) }
    }

    /** Callback overload of [updatePlace]; delivered on the main thread. */
    fun updatePlace(
        id: Int,
        folderId: Int?,
        name: String? = null,
        type: SavedPlaceType? = null,
        coordinate: Coordinate? = null,
        address: String? = null,
        callback: (YarrowResult<SavedPlace?>) -> Unit,
    ) {
        runCallback(callback) { updatePlace(id, folderId, name, type, coordinate, address) }
    }

    /** Callback overload of [deletePlace]; delivered on the main thread. */
    fun deletePlace(id: Int, callback: (YarrowResult<Unit>) -> Unit) {
        runCallback(callback) { deletePlace(id) }
    }

    internal companion object {
        /**
         * The `folder_id` sent for a place outside any folder: `UpdatePlaceSchema` requires an
         * integer, and 0 is protobuf's "unset" (the decoder reads a `folder_id` of 0 as no folder).
         */
        const val NO_FOLDER_ID = 0

        /** Whether `SavePlaceSchema` / `UpdatePlaceSchema` accept the point: finite, |lat| <= 90, |lng| <= 180. */
        fun isStorable(coordinate: Coordinate): Boolean =
            coordinate.latitude.isFinite() && coordinate.longitude.isFinite() &&
                coordinate.latitude in -90.0..90.0 && coordinate.longitude in -180.0..180.0

        /**
         * Checked client-side: the backend answers 422 outside its ranges, and a NaN or infinite
         * value (e.g. from an uninitialised location fix) cannot be encoded as JSON at all.
         */
        private fun validate(coordinate: Coordinate) {
            if (!isStorable(coordinate)) {
                throw YarrowError.Unsupported("(${coordinate.latitude}, ${coordinate.longitude}) is not a valid coordinate.")
            }
        }
    }
}
