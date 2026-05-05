package com.navigationapp.data.local

import com.navigationapp.domain.model.Waypoint

/**
 * MapDataMapper
 * ─────────────
 * Converts between Room entities (data layer) and domain models.
 * Keeps the domain layer free from Room annotations.
 *
 * Clean Architecture rule: data layer depends on domain, never vice versa.
 */
object MapDataMapper {

    fun WaypointEntity.toDomain(): Waypoint = Waypoint(
        id            = id,
        x             = x,
        z             = z,
        label         = label,
        isDestination = isDestination
    )

    fun Waypoint.toEntity(mapId: String): WaypointEntity = WaypointEntity(
        id            = id,
        mapId         = mapId,
        x             = x,
        z             = z,
        label         = label,
        isDestination = isDestination
    )

    fun List<WaypointEntity>.toDomain(): List<Waypoint> = map { it.toDomain() }
    fun List<Waypoint>.toEntities(mapId: String): List<WaypointEntity> = map { it.toEntity(mapId) }
}
