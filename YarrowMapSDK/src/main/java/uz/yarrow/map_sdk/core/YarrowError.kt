//
//  YarrowError.kt
//  YarrowMapSDK
//
//  The error type used by all SDK services, thrown from the suspend API or delivered in a
//  YarrowResult from the callback-based API. Extends Exception so it can be thrown, and provides a
//  presentable [message] for showing directly in UI.
//

package uz.yarrow.map_sdk.core

/** The error type surfaced by every SDK service. */
sealed class YarrowError(message: String) : Exception(message) {

    /** `YarrowMaps.configure(accessToken = …)` was never called. */
    object NotConfigured : YarrowError(
        "YarrowMaps is not configured. Call YarrowMaps.configure(accessToken = …) first."
    )

    /** The request URL could not be built (bad host / path). */
    object InvalidURL : YarrowError("The request URL could not be constructed.")

    /** Transport-level failure (no connection, timeout, …). */
    data class Network(val detail: String) : YarrowError(detail)

    /** Non-2xx HTTP response. Carries the status and any server-provided message. */
    data class Http(val status: Int, val serverMessage: String?) :
        YarrowError(serverMessage ?: "HTTP error $status.")

    /** A 2xx body that could not be decoded into the expected model. */
    data class Decoding(val detail: String) : YarrowError("Failed to decode the response: $detail")

    /** The request succeeded but returned no results. */
    object NoResults : YarrowError("No results.")

    /** The requested capability has no backing endpoint yet. */
    data class Unsupported(val detail: String) : YarrowError(detail)
}
