// User reviews (a 1-5 star rating plus optional text) of places, routes, stops and trips, and
// their average rating, over /api/map-service/feedback. Every call acts on behalf of a signed-in
// user (even reading ratings: the spec puts all map-service endpoints behind HTTPBearer), so the
// manager takes an authorization callback that supplies the current access token, as
// MapEditorManager does.

package uz.yarrow.map_sdk.service

import com.google.gson.JsonElement
import uz.yarrow.map_sdk.core.Endpoint
import uz.yarrow.map_sdk.core.Transport
import uz.yarrow.map_sdk.core.allFeedback
import uz.yarrow.map_sdk.core.createFeedback
import uz.yarrow.map_sdk.core.deleteFeedback
import uz.yarrow.map_sdk.core.feedback
import uz.yarrow.map_sdk.core.feedbackRating
import uz.yarrow.map_sdk.core.myFeedback
import uz.yarrow.map_sdk.core.send
import uz.yarrow.map_sdk.core.updateFeedback
import uz.yarrow.map_sdk.model.Feedback
import uz.yarrow.map_sdk.model.FeedbackRating
import uz.yarrow.map_sdk.model.FeedbackTarget
import uz.yarrow.map_sdk.model.dto.FeedbackCreateBody
import uz.yarrow.map_sdk.model.dto.FeedbackDTO
import uz.yarrow.map_sdk.model.dto.FeedbackPatchBody
import uz.yarrow.map_sdk.model.dto.FeedbackRatingDTO
import uz.yarrow.map_sdk.model.dto.MapServiceItemDTO
import uz.yarrow.map_sdk.model.dto.MapServiceListDTO
import uz.yarrow.map_sdk.support.JsonValue
import uz.yarrow.map_sdk.support.YarrowResult

/**
 * Submits, lists, edits, and deletes reviews, and reads average ratings.
 *
 * ```
 * val feedback = FeedbackManager { session.accessToken }
 * feedback.submitFeedback(FeedbackTarget.place(place.id), rating = 5, text = "Great pharmacy")
 * val rating = feedback.rating(FeedbackTarget.place(place.id))     // rating.average, rating.count
 * val reviews = feedback.feedback(FeedbackTarget.place(place.id))
 * ```
 *
 * **Errors.** Failures surface as `YarrowError`. Observed live: without a token every endpoint
 * answers `401 {"detail":"Not authenticated"}` (`YarrowError.Http(401, "Not authenticated")`);
 * with an invalid or expired token the gateway answers `502 {"detail":"Auth service unavailable"}`
 * (`YarrowError.Http(502, ...)`) rather than a 401: treat that as "sign in again" too. A rating
 * outside 1..5 is rejected by the backend with HTTP 422. `properties` that cannot be sent as JSON
 * (a NaN or infinite `JsonValue.Num`) throw `YarrowError.Unsupported` before any request.
 *
 * **Responses.** The backend documents request bodies only. Results are decoded leniently from
 * whatever the endpoints return (see [Feedback]); mutations return the affected review when the
 * response carries it, and `null` when the backend only acknowledges. A review list or rating in
 * a shape the SDK cannot read throws `YarrowError.Decoding` rather than reading as "no reviews" or
 * "average 0". A delete succeeds on any 2xx, including one with an empty body.
 *
 * @param authorization called before each request to obtain the user's current access token;
 *   return `null` when no user is signed in.
 */
class FeedbackManager(
    private val authorization: () -> String? = { null },
) {

    private val transport = Transport()

    /** Convenience for a fixed token. */
    constructor(token: String) : this({ token })

    // --- Submit ---

    /**
     * Reviews an object (`POST /api/map-service/feedback`).
     *
     * @param target what is being reviewed, e.g. `FeedbackTarget.place(place.id)`.
     * @param rating stars, 1..5 (validated by the backend).
     * @param text optional review text.
     * @param properties optional free-form attributes stored with the review. Numbers must be
     *   finite: JSON has no NaN or infinity, so such a value throws `YarrowError.Unsupported`. A
     *   `JsonValue.Null` member is sent as JSON `null`, as on iOS.
     * @return the new review (the response's fields, completed from the request when the backend
     *   echoes only the new id), or `null` when the response carries no id at all.
     */
    suspend fun submitFeedback(
        target: FeedbackTarget,
        rating: Int,
        text: String? = null,
        properties: Map<String, JsonValue>? = null,
    ): Feedback? {
        val body = FeedbackCreateBody(
            objectId = target.id, objectType = target.type.wireValue, rating = rating, text = text, properties = properties,
        )
        val json = transport.send<JsonElement?>(Endpoint.createFeedback(body, authorization()))
        return MapServiceItemDTO.decode(json, FeedbackDTO)?.mapped(creating = body)
    }

    // --- Read ---

    /**
     * Reviews of one object (`GET /api/map-service/feedback/object`). A review whose response
     * omits the object type or id gets them from [target].
     *
     * Throws `YarrowError.Decoding` when the response is not a recognisable review list, e.g. an
     * object summary without its reviews, which is never read as a review.
     */
    suspend fun feedback(target: FeedbackTarget): List<Feedback> {
        val json = transport.send<JsonElement?>(Endpoint.feedback(target, authorization()))
        return MapServiceListDTO.decode(json, FeedbackDTO).mapNotNull { it.mapped(target = target) }
    }

    /**
     * The average rating of one object (`GET /api/map-service/feedback/rating`). `average` is `0`
     * when the object has no ratings yet (the backend answers `null`, `{}`, or a zero count).
     *
     * Throws `YarrowError.Decoding` when the response holds no average the SDK can find (an unknown
     * field name, or a count of ratings without their average) rather than reporting `0`.
     */
    suspend fun rating(target: FeedbackTarget): FeedbackRating {
        val json = transport.send<JsonElement?>(Endpoint.feedbackRating(target, authorization()))
        return FeedbackRatingDTO.decode(json).mapped(target)
    }

    /** The signed-in user's own reviews (`GET /api/map-service/feedback/me`). */
    suspend fun myFeedback(): List<Feedback> {
        val json = transport.send<JsonElement?>(Endpoint.myFeedback(authorization()))
        return MapServiceListDTO.decode(json, FeedbackDTO).mapNotNull { it.mapped() }
    }

    /** Every review visible to the caller (`GET /api/map-service/feedback`). */
    suspend fun allFeedback(): List<Feedback> {
        val json = transport.send<JsonElement?>(Endpoint.allFeedback(authorization()))
        return MapServiceListDTO.decode(json, FeedbackDTO).mapNotNull { it.mapped() }
    }

    // --- Update / delete ---

    /**
     * Edits a review (`PATCH /api/map-service/feedback/{id}`). Only the non-`null` arguments are
     * sent; omitted fields stay unchanged.
     *
     * @return the updated review when the response echoes it in full, otherwise `null`.
     */
    suspend fun updateFeedback(id: Int, rating: Int? = null, text: String? = null): Feedback? {
        val body = FeedbackPatchBody(rating = rating, text = text)
        val json = transport.send<JsonElement?>(Endpoint.updateFeedback(id, body, authorization()))
        // An acknowledgement (or a bare id) cannot describe the review's other fields, so it is
        // not turned into a partial model.
        val review = MapServiceItemDTO.decode(json, FeedbackDTO)?.takeIf { it.isComplete } ?: return null
        return review.mapped()
    }

    /**
     * Deletes a review (`DELETE /api/map-service/feedback/{id}`). Any 2xx is success, whatever its
     * body (none, `null`, or an acknowledgement).
     */
    suspend fun deleteFeedback(id: Int) {
        transport.send<JsonElement?>(Endpoint.deleteFeedback(id, authorization()))
    }

    // --- Callback overloads ---

    /** Callback overload of [submitFeedback]; delivered on the main thread. */
    fun submitFeedback(
        target: FeedbackTarget,
        rating: Int,
        text: String? = null,
        properties: Map<String, JsonValue>? = null,
        callback: (YarrowResult<Feedback?>) -> Unit,
    ) {
        runCallback(callback) { submitFeedback(target, rating, text, properties) }
    }

    /** Callback overload of [feedback]; delivered on the main thread. */
    fun feedback(target: FeedbackTarget, callback: (YarrowResult<List<Feedback>>) -> Unit) {
        runCallback(callback) { feedback(target) }
    }

    /** Callback overload of [rating]; delivered on the main thread. */
    fun rating(target: FeedbackTarget, callback: (YarrowResult<FeedbackRating>) -> Unit) {
        runCallback(callback) { rating(target) }
    }

    /** Callback overload of [myFeedback]; delivered on the main thread. */
    fun myFeedback(callback: (YarrowResult<List<Feedback>>) -> Unit) {
        runCallback(callback) { myFeedback() }
    }

    /** Callback overload of [allFeedback]; delivered on the main thread. */
    fun allFeedback(callback: (YarrowResult<List<Feedback>>) -> Unit) {
        runCallback(callback) { allFeedback() }
    }

    /** Callback overload of [updateFeedback]; delivered on the main thread. */
    fun updateFeedback(
        id: Int,
        rating: Int? = null,
        text: String? = null,
        callback: (YarrowResult<Feedback?>) -> Unit,
    ) {
        runCallback(callback) { updateFeedback(id, rating, text) }
    }

    /** Callback overload of [deleteFeedback]; delivered on the main thread. */
    fun deleteFeedback(id: Int, callback: (YarrowResult<Unit>) -> Unit) {
        runCallback(callback) { deleteFeedback(id) }
    }
}
