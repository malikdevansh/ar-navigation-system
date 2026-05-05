package com.navigationapp.data.local

import android.content.Context
import androidx.room.*

// ── Entity ───────────────────────────────────────────────────────────────────

/**
 * WaypointEntity
 * ──────────────
 * Room entity persisting indoor map waypoints to SQLite.
 * Loaded once per building, then accessed offline.
 */
@Entity(tableName = "waypoints")
data class WaypointEntity(
    @PrimaryKey val id: Int,
    val mapId: String,
    val x: Float,
    val z: Float,
    val label: String,
    val isDestination: Boolean
)

// ── DAO ──────────────────────────────────────────────────────────────────────

@Dao
interface WaypointDao {

    @Query("SELECT * FROM waypoints WHERE mapId = :mapId ORDER BY id ASC")
    suspend fun getWaypointsForMap(mapId: String): List<WaypointEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(waypoints: List<WaypointEntity>)

    @Query("DELETE FROM waypoints WHERE mapId = :mapId")
    suspend fun clearMap(mapId: String)

    @Query("SELECT COUNT(*) FROM waypoints WHERE mapId = :mapId")
    suspend fun countForMap(mapId: String): Int
}

// ── Database ──────────────────────────────────────────────────────────────────

/**
 * LocalMapDatabase
 * ─────────────────
 * Room database — single source of truth for indoor map data.
 *
 * Versioning: increment version and add Migration when schema changes.
 *
 * Usage:
 *   val db = LocalMapDatabase.getInstance(context)
 *   val waypoints = db.waypointDao().getWaypointsForMap("floor_1")
 */
@Database(
    entities = [WaypointEntity::class],
    version = 1,
    exportSchema = false
)
abstract class LocalMapDatabase : RoomDatabase() {

    abstract fun waypointDao(): WaypointDao

    companion object {
        @Volatile private var INSTANCE: LocalMapDatabase? = null

        fun getInstance(context: Context): LocalMapDatabase {
            return INSTANCE ?: synchronized(this) {
                Room.databaseBuilder(
                    context.applicationContext,
                    LocalMapDatabase::class.java,
                    "indoor_nav.db"
                )
                .fallbackToDestructiveMigration()  // Replace with Migration objects in production
                .build()
                .also { INSTANCE = it }
            }
        }
    }
}
