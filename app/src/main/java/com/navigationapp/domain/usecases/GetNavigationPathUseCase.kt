package com.navigationapp.domain.usecases

import com.navigationapp.data.repository.NavigationRepository
import com.navigationapp.domain.model.IndoorMap
import com.navigationapp.domain.model.Waypoint

/**
 * GetNavigationPathUseCase
 * ─────────────────────────
 * Retrieves a sorted waypoint path from the repository
 * for a given map and destination ID.
 *
 * In production, this would:
 *  1. Load map from Room DB (or remote API)
 *  2. Run A* pathfinding between current pos and destination
 *  3. Return ordered List<Waypoint>
 *
 * Current: returns the full waypoint list of the sample map.
 */
class GetNavigationPathUseCase(
    private val repository: NavigationRepository = NavigationRepository()
) {

    /**
     * @param mapId       The building floor map identifier
     * @param destId      Target waypoint ID (isDestination = true)
     * @return Ordered list of waypoints from start to destination,
     *         or empty list if map/destination not found
     */
    suspend fun execute(mapId: String = "floor_1", destId: Int = -1): List<Waypoint> {
        val map: IndoorMap = repository.getSampleMap()

        // If a specific destination requested, build path up to it
        if (destId >= 0) {
            val destIndex = map.waypoints.indexOfFirst { it.id == destId }
            if (destIndex < 0) return emptyList()
            return map.waypoints.subList(0, destIndex + 1)
        }

        // Default: full route to the last (destination) waypoint
        return map.waypoints
    }

    /**
     * Returns list of all available destinations in the map.
     * Used to populate a destination picker UI.
     */
    suspend fun getAvailableDestinations(mapId: String = "floor_1"): List<Waypoint> {
        return repository.getSampleMap().waypoints.filter { it.isDestination || it.label.isNotEmpty() }
    }
}
