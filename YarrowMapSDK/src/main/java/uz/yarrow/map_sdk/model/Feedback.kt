// Public value types returned by FeedbackManager: user reviews (a 1-5 rating plus optional text)
// of places, routes, stops and trips, and their average rating (/api/map-service/feedback).
// The backend publishes request schemas only, so responses are decoded tolerantly (see
// model/dto/MapServiceDTO.kt). The author and moderation fields follow the Yarrow web app's review
// mapper, which reads a FLAT author (user_id, user_first_name, user_last_name) and is_accepted.

package uz.yarrow.map_sdk.model

import uz.yarrow.map_sdk.support.JsonValue
import java.time.Instant

/** What a review is about: the backend's `FeedbackObjectType` enum. [wireValue] is sent in requests. */
enum class FeedbackObjectType(val wireValue: String) {
    /** A POI / place, identified by its search id (`YPlace.id`). */
    PLACE("FEEDBACK_OBJECT_TYPE_PLACE"),

    /** A route. */
    ROUTE("FEEDBACK_OBJECT_TYPE_ROUTE"),

    /** A public-transport stop. */
    STOP("FEEDBACK_OBJECT_TYPE_STOP"),

    /** A trip. */
    TRIP("FEEDBACK_OBJECT_TYPE_TRIP");

    companion object {
        private const val PREFIX = "FEEDBACK_OBJECT_TYPE_"

        /**
         * Parses a wire value leniently: the exact enum name as well as the short or lowercase
         * forms (`"PLACE"`, `"place"`), because the response encoding is unverified. `null` when
         * the value is unknown.
         */
        fun fromWire(value: String?): FeedbackObjectType? {
            val name = value?.trim()?.uppercase()?.removePrefix(PREFIX) ?: return null
            return entries.firstOrNull { it.wireValue == PREFIX + name }
        }
    }
}

/**
 * The object a review is attached to: an object type plus that object's id.
 *
 * ```
 * val rating = feedback.rating(FeedbackTarget.place(place.id))
 * ```
 */
data class FeedbackTarget(
    val type: FeedbackObjectType,
    /** The object's id (for places, `YPlace.id`). */
    val id: Int,
) {
    companion object {
        fun place(id: Int): FeedbackTarget = FeedbackTarget(FeedbackObjectType.PLACE, id)
        fun route(id: Int): FeedbackTarget = FeedbackTarget(FeedbackObjectType.ROUTE, id)
        fun stop(id: Int): FeedbackTarget = FeedbackTarget(FeedbackObjectType.STOP, id)
        fun trip(id: Int): FeedbackTarget = FeedbackTarget(FeedbackObjectType.TRIP, id)
    }
}

/**
 * The user who wrote a review, when the backend includes it. Shaped after the gateway's
 * `UserIDSchema` (`id`, `first_name`, `last_name`); the names are optional because a review may
 * carry only the author's id.
 */
data class FeedbackAuthor(
    val id: Int,
    val firstName: String? = null,
    val lastName: String? = null,
    /**
     * The author's avatar, resolved against the Yarrow ID host (`https://id.yarrow.uz`) when the
     * backend sends a path such as `/media/avatars/42.png`. `null` when none is sent: show
     * [DEFAULT_AVATAR_URL] or a placeholder, as the web app does.
     */
    val avatarUrl: String? = null,
) {
    /** "First Last", or whichever part is present; empty when neither is. */
    val displayName: String
        get() = listOfNotNull(firstName, lastName).map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")

    companion object {
        /** The avatar the Yarrow web app shows for users without one. */
        const val DEFAULT_AVATAR_URL = "https://id.yarrow.uz/media/avatars/default.png"
    }
}

/**
 * One review (`/api/map-service/feedback`).
 *
 * Response bodies are undocumented, so every field except [id] is decoded leniently: ids and
 * numbers may arrive as numbers or strings, keys as `snake_case` or `camelCase`, and missing
 * fields fall back to the defaults noted on each property.
 */
data class Feedback(
    /** Server identifier; pass it to `FeedbackManager.updateFeedback` / `deleteFeedback`. */
    val id: Int,
    /**
     * What the review is about. `null` when the backend omits or sends an unknown type (for
     * per-object lookups the SDK fills it in from the request).
     */
    val objectType: FeedbackObjectType?,
    /** The reviewed object's id. `null` when the backend omits it (filled in like [objectType]). */
    val objectId: Int?,
    /** The star rating, 1..5. `0` when the backend omits it. */
    val rating: Int,
    /** The review text, if any. */
    val text: String? = null,
    /** Free-form attributes saved with the review (`properties` in `SaveFeedbackSchema`). */
    val properties: Map<String, JsonValue> = emptyMap(),
    /**
     * The author, when the backend includes their id. The live backend sends the author flat
     * (`user_id`, `user_first_name`, `user_last_name`); a nested `user` object is read too.
     */
    val author: FeedbackAuthor? = null,
    /** Creation time, when the backend reports it. */
    val createdAt: Instant? = null,
    /** Last modification time, when the backend reports it. */
    val updatedAt: Instant? = null,
    /**
     * The author's display name ("First Last"), also when the backend names the author without
     * an id. `null` when no name is sent: show "Anonymous", as the web app does. Defaults to
     * [author]'s display name when that is not empty.
     */
    val authorName: String? = author?.displayName?.takeIf { it.isNotEmpty() },
    /**
     * The author's user id, when sent. Compare it with the signed-in user's id to find the user's
     * own review (the web app does this to offer edit / delete). Defaults to [author]'s id.
     */
    val authorId: Int? = author?.id,
    /** The author's avatar (see [FeedbackAuthor.avatarUrl]). Defaults to [author]'s avatar. */
    val authorAvatarUrl: String? = author?.avatarUrl,
    /**
     * Moderation state (`is_accepted`): `true` once published, `false` while pending review.
     * `null` when the response omits the field. Protobuf replies drop a `false` value, and the web
     * app shows a review without the field as "Pending review", so treat `null` as pending in the
     * user's own list; [isPublished] does.
     */
    val isAccepted: Boolean? = null,
) {
    /** The reviewed object as a [FeedbackTarget], when both its type and id are known. */
    val target: FeedbackTarget?
        get() {
            val type = objectType ?: return null
            val id = objectId ?: return null
            return FeedbackTarget(type, id)
        }

    /**
     * Whether the review is published: `isAccepted == true`. A review without `is_accepted` is
     * pending, as on the web, so count "pending" with `!isPublished`, not `isAccepted == false`.
     */
    val isPublished: Boolean
        get() = isAccepted == true
}

/** The aggregate rating of one object (`GET /api/map-service/feedback/rating`). */
data class FeedbackRating(
    /** The object the rating belongs to (echoed from the request). */
    val target: FeedbackTarget,
    /**
     * The average star rating. `0` when the object has no ratings yet: the backend omits or nulls
     * the value then. A response whose average the SDK cannot find throws `YarrowError.Decoding`
     * instead of reading as `0`.
     */
    val average: Double,
    /** How many ratings the average is over, when the backend reports it. */
    val count: Int? = null,
)
