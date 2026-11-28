// Error type for all SDK services, thrown from the suspend API or delivered in a YarrowResult by
// the callback API. The message is presentable enough to show directly in UI.

package uz.yarrow.map_sdk.core

/** The error type surfaced by every SDK service. */
sealed class YarrowError(message: String) : Exception(message) {

    /** `YarrowMaps.configure(accessToken = ...)` was never called. */
    object NotConfigured : YarrowError(
        "YarrowMaps is not configured. Call YarrowMaps.configure(accessToken = ...) first."
    )

    /** The request URL could not be built (bad host / path). */
    object InvalidURL : YarrowError("The request URL could not be constructed.")

    /** Transport-level failure (no connection, timeout, ...). */
    data class Network(val detail: String) : YarrowError(detail)

    /**
     * Non-2xx HTTP response, or a 2xx envelope that reported `success: false` (then `status`
     * is 200). Carries the status and any server-provided message.
     */
    data class Http(val status: Int, val serverMessage: String?) :
        YarrowError(serverMessage ?: "HTTP error $status.")

    /** A 2xx body that could not be decoded into the expected model. */
    data class Decoding(val detail: String) : YarrowError("Failed to decode the response: $detail")

    /** The request succeeded but returned no results. */
    object NoResults : YarrowError("No results.")

    /** The requested capability has no backing endpoint yet, or a request body cannot be encoded. */
    data class Unsupported(val detail: String) : YarrowError(detail)

    /**
     * No usable device location: permission denied, or no fix arrived in time. Raised by
     * navigation when it must route from the user's position.
     */
    data class LocationUnavailable(val detail: String) : YarrowError(detail)

    /**
     * Routing has no route between these points: one of them lies outside the area the routing
     * service covers. The service does not say so (it snaps such a point to its nearest covered
     * road, kilometres away), so `RoutingManager` detects it from the returned route's ends.
     */
    data class OutsideCoverage(val detail: String) : YarrowError(detail)
}
