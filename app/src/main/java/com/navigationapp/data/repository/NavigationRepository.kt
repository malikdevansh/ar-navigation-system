package com.navigationapp.data.repository

import com.navigationapp.domain.model.IndoorMap
import com.navigationapp.domain.model.Waypoint

/**
 * NavigationRepository
 * ─────────────────────
 * Data layer: abstracts the source of indoor map data.
 *
 * Current implementation: hardcoded sample map.
 * Production upgrade path:
 *  1. Load map from local JSON file in assets/
 *  2. Sync from remote API (building management system)
 *  3. Store in Room database for offline use
 */
class NavigationRepository {

    /**
     * Returns a sample indoor map for testing.
     * Replace with Room DB query or asset loader in production.
     */
    fun getSampleMap(): IndoorMap {
        return IndoorMap(
            id = "floor_1",
            name = "Building A - Floor 1",
            width = 30f,
            height = 20f,
            waypoints = listOf(
                Waypoint(id = 0,  x = 0f,  z = 0f,   label = "Entrance"),
                Waypoint(id = 1,  x = 5f,  z = 0f,   label = "Corridor Start"),
                Waypoint(id = 2,  x = 10f, z = 0f,   label = "Elevator"),
                Waypoint(id = 3,  x = 15f, z = 5f,   label = "Left Turn"),
                Waypoint(id = 4,  x = 20f, z = 5f,   label = "Room 101",     isDestination = true)
            )
        )
    }

    /**
     * Returns the next waypoint toward destination given current position.
     * Simple nearest-waypoint logic — replace with A* for production.
     */
    fun getNextWaypoint(currentX: Float, currentZ: Float, map: IndoorMap): Waypoint? {
        return map.waypoints
            .filterNot { it.isDestination.not() && it.x < currentX }
            .minByOrNull { wp ->
                val dx = wp.x - currentX
                val dz = wp.z - currentZ
                Math.sqrt((dx * dx + dz * dz).toDouble()).toFloat()
            }
    }
}
