// Public-transport (bus) endpoints on the gateway: the station catalogue, live vehicle positions,
// and arrival predictions. Verified against the live gateway: every endpoint answers with or
// without api_key (the key is still sent, like every gateway call, so usage is attributed to the
// project), bodies are raw JSON objects rather than the {success,message,data} envelope, and the
// response language does not follow Accept-Language.

@file:JvmName("EndpointTransit")

package uz.yarrow.map_sdk.core

/**
 * `GET /api/bus/stations`: every stop the backend knows, nationwide (~15k rows, ~2 MB, served
 * uncompressed). Body: `{data: [station], updated_at}`. There is no server-side area filter, which
 * is why `TransitManager` caches this list.
 */
internal fun Endpoint.transitStations(): ApiRequest =
    ApiRequest(host = TransportHost.GATEWAY, path = "bus/stations", unwrap = Unwrap.Raw)

/**
 * `GET /api/bus/vehicles?route_id=`: live vehicle positions. The backend treats a missing
 * `route_id` and `route_id=0` alike (all vehicles), so the parameter is only sent for a route.
 * An unknown route answers `{updated_at}` with no `data` key at all.
 */
internal fun Endpoint.transitVehicles(routeId: Int?): ApiRequest =
    ApiRequest(
        host = TransportHost.GATEWAY, path = "bus/vehicles",
        query = mapOf("route_id" to routeId?.toString()), unwrap = Unwrap.Raw,
    )

/**
 * `GET /api/bus/stations/{station_id}/`: the arrival board of one stop,
 * `{station, data: [arrival], routes: [route], updated_at, message?}`.
 *
 * The trailing slash is load-bearing: the backend answers 404 `Not Found` without it (no redirect).
 * An unknown station is 404 `{"detail": "Station ... was not found"}`.
 */
internal fun Endpoint.transitStationArrivals(stationId: Int): ApiRequest =
    ApiRequest(host = TransportHost.GATEWAY, path = "bus/stations/$stationId/", unwrap = Unwrap.Raw)

/**
 * `GET /api/bus/{bus_id}`: upcoming arrivals of one bus, the same request as [Endpoint.busArrivals].
 * Unlike the station board this path has NO trailing slash (with one it is 404). Every id has
 * answered 502 `{"detail": "Bus service unavailable"}` so far, so the body shape is unverified.
 */
internal fun Endpoint.transitBusArrivals(busId: Int): ApiRequest = busArrivals(busId)
