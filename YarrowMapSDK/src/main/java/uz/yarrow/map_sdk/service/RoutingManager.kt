//
//  RoutingManager.kt
//  YarrowMapSDK
//
//  Route requests via `POST /api/routing/route`. The transport encodes coordinates in the order each
//  host expects and RouteDTO normalises the geometry, so a lat/lng swap cannot reach the renderer.
//

package uz.yarrow.map_sdk.service

import uz.yarrow.map_sdk.core.Endpoint
import uz.yarrow.map_sdk.core.Transport
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.core.send
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.Route
import uz.yarrow.map_sdk.model.RouteProfile
import uz.yarrow.map_sdk.model.dto.RouteResponseDTO
import uz.yarrow.map_sdk.support.YarrowResult

class RoutingManager {

    private val transport = Transport()

    // MARK: Point-to-point

    suspend fun route(from: Coordinate, to: Coordinate, profile: RouteProfile = RouteProfile.CAR): Route =
        route(listOf(from, to), profile)

    // MARK: Multi-waypoint

    suspend fun route(waypoints: List<Coordinate>, profile: RouteProfile = RouteProfile.CAR): Route {
        if (waypoints.size < 2) {
            throw YarrowError.Unsupported("A route needs at least two waypoints.")
        }
        val coords = waypoints.map { it.latitude to it.longitude }
        val dto: RouteResponseDTO = transport.send(Endpoint.route(profile.wireValue, coords))
        val route = dto.mapped()
        if (route.legs.isEmpty()) throw YarrowError.NoResults
        return route
    }

    /** String-profile overload (maps legacy "driving"/"walking"/… onto [RouteProfile]). */
    suspend fun route(waypoints: List<Coordinate>, profile: String): Route =
        route(waypoints, RouteProfile.fromString(profile))

    // MARK: Callback overload

    fun route(
        from: Coordinate,
        to: Coordinate,
        profile: RouteProfile = RouteProfile.CAR,
        callback: (YarrowResult<Route>) -> Unit,
    ) {
        runCallback(callback) { route(from, to, profile) }
    }
}
