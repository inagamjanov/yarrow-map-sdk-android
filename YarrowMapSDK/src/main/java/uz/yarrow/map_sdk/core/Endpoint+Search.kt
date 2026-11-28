// Search endpoints added for iOS parity, as extensions of the Endpoint catalogue.

@file:JvmName("EndpointSearch")

package uz.yarrow.map_sdk.core

/**
 * `GET /api/search/categories` - the top-level POI categories, raw `{categories:[{id,name}]}`.
 * The spec lists no `api_key` parameter and the live endpoint answers identically with or without
 * it; the key is sent anyway so that, if the gateway starts requiring it (as it does for
 * `GET /api/search/`), this call keeps working.
 */
internal fun Endpoint.searchCategories(): ApiRequest =
    ApiRequest(host = TransportHost.GATEWAY, path = "search/categories", unwrap = Unwrap.Raw)
