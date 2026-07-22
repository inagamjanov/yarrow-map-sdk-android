//
//  DistanceMatrixManager.kt
//  YarrowMapSDK
//
//  Distance/duration matrix, modeled on the Mapbox Matrix API surface. The backend has no matrix
//  endpoint yet, so results are derived from pairwise route requests with bounded concurrency. A
//  failed pair yields `null` rather than failing the whole matrix.
//

package uz.yarrow.map_sdk.service

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.DistanceMatrix
import uz.yarrow.map_sdk.model.RouteProfile

class DistanceMatrixManager {

    private val routing = RoutingManager()

    /**
     * Computes distance and duration matrices between [sources] and [destinations]. `result.distances[i][j]`
     * and `result.durations[i][j]` describe `sources[i]` → `destinations[j]`. [maxConcurrent] caps the
     * number of in-flight route requests.
     */
    suspend fun matrix(
        sources: List<Coordinate>,
        destinations: List<Coordinate>,
        profile: RouteProfile = RouteProfile.CAR,
        maxConcurrent: Int = 6,
    ): DistanceMatrix = coroutineScope {
        val rows = sources.size
        val cols = destinations.size
        val distances = MutableList(rows) { MutableList<Double?>(cols) { null } }
        val durations = MutableList(rows) { MutableList<Double?>(cols) { null } }
        if (rows == 0 || cols == 0) return@coroutineScope DistanceMatrix(distances, durations)

        val semaphore = Semaphore(maxConcurrent.coerceAtLeast(1))
        val cells = sources.indices.flatMap { i ->
            destinations.indices.map { j ->
                async {
                    semaphore.withPermit {
                        // Identical endpoints need no network round-trip (this also skips the a→a
                        // diagonal that optimizeOrder's square matrix would otherwise request).
                        if (sources[i] == destinations[j]) {
                            Cell(i, j, 0.0, 0.0)
                        } else {
                            val leg = runCatching {
                                routing.route(sources[i], destinations[j], profile).primary
                            }.getOrNull()
                            Cell(i, j, leg?.distance, leg?.duration)
                        }
                    }
                }
            }
        }
        cells.awaitAll().forEach { cell ->
            distances[cell.i][cell.j] = cell.distance
            durations[cell.i][cell.j] = cell.duration
        }
        DistanceMatrix(distances, durations)
    }

    private data class Cell(val i: Int, val j: Int, val distance: Double?, val duration: Double?)

    // MARK: - Waypoint order optimization (open-path TSP)

    /**
     * Orders [stops] to minimize total travel from [start] (courier / multi-drop dispatch).
     * Builds a full matrix over `[start] + stops` — that is `(n+1)²` route requests — then runs
     * nearest-neighbour + 2-opt over the durations (distances when a duration is missing).
     * Returns the visiting order as indices into [stops]. Capped at 10 stops to bound request volume.
     */
    suspend fun optimizeOrder(
        start: Coordinate,
        stops: List<Coordinate>,
        profile: RouteProfile = RouteProfile.CAR,
    ): List<Int> {
        if (stops.size <= 1) return stops.indices.toList()
        if (stops.size > 10) {
            throw uz.yarrow.map_sdk.core.YarrowError.Unsupported(
                "optimizeOrder supports up to 10 stops (${stops.size} requested) — the pairwise matrix grows quadratically."
            )
        }

        val nodes = listOf(start) + stops
        val matrix = matrix(nodes, nodes, profile)

        fun cost(i: Int, j: Int): Double =
            matrix.durations[i][j] ?: matrix.distances[i][j] ?: 1e12

        // Nearest neighbour from the start node (index 0).
        val visited = BooleanArray(nodes.size)
        visited[0] = true
        val order = mutableListOf<Int>()
        var current = 0
        repeat(nodes.size - 1) {
            var best = -1
            var bestCost = Double.MAX_VALUE
            for (j in 1 until nodes.size) {
                if (!visited[j] && cost(current, j) < bestCost) {
                    best = j
                    bestCost = cost(current, j)
                }
            }
            visited[best] = true
            order.add(best)
            current = best
        }

        // 2-opt improvement on the open path start → order[0] → … → order[last].
        fun pathCost(path: List<Int>): Double {
            var total = cost(0, path.first())
            for (k in 0 until path.size - 1) total += cost(path[k], path[k + 1])
            return total
        }

        var improved = true
        var bestOrder = order.toList()
        var bestCostValue = pathCost(bestOrder)
        while (improved) {
            improved = false
            for (i in 0 until bestOrder.size - 1) {
                for (j in i + 1 until bestOrder.size) {
                    val candidate = bestOrder.toMutableList()
                    candidate.subList(i, j + 1).reverse()
                    val candidateCost = pathCost(candidate)
                    if (candidateCost < bestCostValue) {
                        bestOrder = candidate
                        bestCostValue = candidateCost
                        improved = true
                    }
                }
            }
        }

        // Node indices (1-based into `nodes`) → indices into `stops`.
        return bestOrder.map { it - 1 }
    }
}
