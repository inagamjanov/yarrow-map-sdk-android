// Typed requests for the gateway's map-service API (/api/map-service/...): feedback (reviews and
// ratings), place folders, and saved places.
//
// Every endpoint acts on behalf of a signed-in user (the spec's HTTPBearer security plus an
// optional access_token cookie), so each request carries the user's token in bearerToken. The
// project api_key rides along as everywhere else; these endpoints do not require it. Paths take no
// trailing slash: /api/map-service/folders/ is a 404 (verified live).
//
// Request bodies go through ApiRequest.sortedJsonBody: sorted keys, so the wire bytes are
// deterministic (stable logs, byte-exact tests), slashes unescaped (addresses often contain them),
// null fields omitted. A body that cannot be encoded (a NaN or infinite number, which JSON cannot
// represent, e.g. in feedback properties) throws YarrowError.Unsupported naming the field, so
// nothing is sent.

@file:JvmName("EndpointMapService")

package uz.yarrow.map_sdk.core

import uz.yarrow.map_sdk.model.FeedbackTarget
import uz.yarrow.map_sdk.model.dto.FeedbackCreateBody
import uz.yarrow.map_sdk.model.dto.FeedbackPatchBody
import uz.yarrow.map_sdk.model.dto.FolderCreateBody
import uz.yarrow.map_sdk.model.dto.FolderPatchBody
import uz.yarrow.map_sdk.model.dto.SavedPlaceCreateBody
import uz.yarrow.map_sdk.model.dto.SavedPlacePatchBody

private fun mapServiceRequest(
    path: String,
    token: String?,
    method: HttpMethod = HttpMethod.GET,
    query: Map<String, String?> = emptyMap(),
    body: Map<String, Any?>? = null,
): ApiRequest = ApiRequest(
    host = TransportHost.GATEWAY,
    path = path,
    method = method,
    query = query,
    bodyData = body?.let { ApiRequest.sortedJsonBody(it) },
    bearerToken = token,
    unwrap = Unwrap.Raw,
)

/** The `object_type` / `object_id` query pair of a per-object feedback request. */
private fun FeedbackTarget.query(): Map<String, String?> =
    mapOf("object_type" to type.wireValue, "object_id" to id.toString())

// --- Feedback ---

/** `GET /api/map-service/feedback`: all feedback visible to the caller. */
internal fun Endpoint.allFeedback(token: String?): ApiRequest =
    mapServiceRequest("map-service/feedback", token)

/** `GET /api/map-service/feedback/me`: the signed-in user's own feedback. */
internal fun Endpoint.myFeedback(token: String?): ApiRequest =
    mapServiceRequest("map-service/feedback/me", token)

/** `GET /api/map-service/feedback/object?object_type=&object_id=`: feedback on one object. */
internal fun Endpoint.feedback(target: FeedbackTarget, token: String?): ApiRequest =
    mapServiceRequest("map-service/feedback/object", token, query = target.query())

/** `GET /api/map-service/feedback/rating?object_type=&object_id=`: one object's average rating. */
internal fun Endpoint.feedbackRating(target: FeedbackTarget, token: String?): ApiRequest =
    mapServiceRequest("map-service/feedback/rating", token, query = target.query())

/** `POST /api/map-service/feedback` with a `SaveFeedbackSchema` body. */
internal fun Endpoint.createFeedback(body: FeedbackCreateBody, token: String?): ApiRequest =
    mapServiceRequest("map-service/feedback", token, HttpMethod.POST, body = body.toWire())

/** `PATCH /api/map-service/feedback/{id}` with an `UpdateFeedbackSchema` body. */
internal fun Endpoint.updateFeedback(id: Int, body: FeedbackPatchBody, token: String?): ApiRequest =
    mapServiceRequest("map-service/feedback/$id", token, HttpMethod.PATCH, body = body.toWire())

/** `DELETE /api/map-service/feedback/{id}`. */
internal fun Endpoint.deleteFeedback(id: Int, token: String?): ApiRequest =
    mapServiceRequest("map-service/feedback/$id", token, HttpMethod.DELETE)

// --- Place folders ---

/** `GET /api/map-service/folders`: the signed-in user's folders. */
internal fun Endpoint.placeFolders(token: String?): ApiRequest =
    mapServiceRequest("map-service/folders", token)

/** `POST /api/map-service/folders` with a `SaveFolderSchema` body. */
internal fun Endpoint.createPlaceFolder(body: FolderCreateBody, token: String?): ApiRequest =
    mapServiceRequest("map-service/folders", token, HttpMethod.POST, body = body.toWire())

/** `PATCH /api/map-service/folders/{id}` with an `UpdateFolderSchema` body. */
internal fun Endpoint.updatePlaceFolder(id: Int, body: FolderPatchBody, token: String?): ApiRequest =
    mapServiceRequest("map-service/folders/$id", token, HttpMethod.PATCH, body = body.toWire())

/** `DELETE /api/map-service/folders/{id}`. */
internal fun Endpoint.deletePlaceFolder(id: Int, token: String?): ApiRequest =
    mapServiceRequest("map-service/folders/$id", token, HttpMethod.DELETE)

// --- Saved places ---

/**
 * `GET /api/map-service/places[?folder_id=]`: the signed-in user's saved places, optionally
 * limited to one folder (`null` omits the parameter).
 */
internal fun Endpoint.savedPlaces(folderId: Int?, token: String?): ApiRequest =
    mapServiceRequest("map-service/places", token, query = mapOf("folder_id" to folderId?.toString()))

/** `POST /api/map-service/places` with a `SavePlaceSchema` body. */
internal fun Endpoint.createSavedPlace(body: SavedPlaceCreateBody, token: String?): ApiRequest =
    mapServiceRequest("map-service/places", token, HttpMethod.POST, body = body.toWire())

/** `PATCH /api/map-service/places/{id}` with an `UpdatePlaceSchema` body. */
internal fun Endpoint.updateSavedPlace(id: Int, body: SavedPlacePatchBody, token: String?): ApiRequest =
    mapServiceRequest("map-service/places/$id", token, HttpMethod.PATCH, body = body.toWire())

/** `DELETE /api/map-service/places/{id}`. */
internal fun Endpoint.deleteSavedPlace(id: Int, token: String?): ApiRequest =
    mapServiceRequest("map-service/places/$id", token, HttpMethod.DELETE)
