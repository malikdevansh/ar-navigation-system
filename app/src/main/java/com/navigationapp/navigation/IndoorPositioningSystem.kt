package com.navigationapp.navigation

import android.util.Log
import com.navigationapp.domain.model.ARPose
import com.navigationapp.domain.model.Waypoint
import kotlin.math.*

/**
 * IndoorPositioningSystem
 * ────────────────────────
 * Derives indoor position from ARCore pose data.
 *
 * ARCore provides world-relative pose via VIO (Visual-Inertial Odometry):
 *  - Tracks camera position relative to the point where AR session started
 *  - Accumulates drift over time (~1-2% of distance traveled)
 *  - No GPS; no WiFi fingerprinting required
 *
 * This class:
 *  1. Maintains a running position estimate (X, Z on floor plane)
 *  2. Provides heading (yaw) in degrees
 *  3. Supports optional floor-anchor correction (reset drift)
 *  4. Converts AR world coords → building map coords via affine transform
 *
 * Upgrade paths:
 *  - Add WiFi RSSI fingerprinting as a secondary signal
 *  - Fuse with BLE beacon ranging (iBeacon / Eddystone)
 *  - Apply Kalman filter to smooth pose noise
 */
class IndoorPositioningSystem {

    companion object {
        private const val TAG = "IndoorPositioning"

        // How often to log position (every N updates)
        private const val LOG_INTERVAL = 30
    }

    // Current position in AR world coordinates (meters)
    var currentX: Float = 0f
        private set
    var currentZ: Float = 0f
        private set
    var currentHeading: Float = 0f  // degrees, 0=north/forward
        private set

    // Transform from AR origin to building map origin
    // Set this when a known reference point is anchored
    private var mapOffsetX: Float = 0f
    private var mapOffsetZ: Float = 0f
    private var mapRotationDeg: Float = 0f

    // Path history for dead-reckoning / drift detection
    private val positionHistory = ArrayDeque<Pair<Float, Float>>()

    private var updateCount = 0

    // ── Position Update ──────────────────────────────────────

    /**
     * Update position from a new ARCore pose.
     * Should be called on every AR frame (~30 Hz).
     *
     * @param pose The current ARCore camera pose
     */
    fun updateFromPose(pose: ARPose) {
        currentX = pose.tx
        currentZ = pose.tz
        currentHeading = quaternionToYaw(pose.qx, pose.qy, pose.qz, pose.qw)

        positionHistory.addLast(Pair(currentX, currentZ))
        if (positionHistory.size > 100) positionHistory.removeFirst()

        updateCount++
        if (updateCount % LOG_INTERVAL == 0) {
            Log.v(TAG, "Position: (%.2f, %.2f) Heading: %.1f°".format(currentX, currentZ, currentHeading))
        }
    }

    // ── Map Coordinate Transform ─────────────────────────────

    /**
     * Set the transform aligning AR world origin to building map.
     *
     * Call this when the user scans a known reference point
     * (e.g., a QR code at a known building coordinate).
     *
     * @param mapX Known building X of current AR position
     * @param mapZ Known building Z of current AR position
     * @param rotationDeg Rotation needed to align AR forward with map north
     */
    fun setMapAnchor(mapX: Float, mapZ: Float, rotationDeg: Float) {
        mapOffsetX    = mapX - currentX
        mapOffsetZ    = mapZ - currentZ
        mapRotationDeg = rotationDeg
        Log.d(TAG, "Map anchor set: offset=(${mapOffsetX}, ${mapOffsetZ}), rotation=${rotationDeg}°")
    }

    /**
     * Returns position in building map coordinates.
     */
    fun getMapPosition(): Pair<Float, Float> {
        val rad = Math.toRadians(mapRotationDeg.toDouble()).toFloat()
        val sinR = sin(rad)
        val cosR = cos(rad)

        val localX = currentX + mapOffsetX
        val localZ = currentZ + mapOffsetZ

        // Apply rotation
        val mapX = localX * cosR - localZ * sinR
        val mapZ = localX * sinR + localZ * cosR
        return Pair(mapX, mapZ)
    }

    // ── Distance Utilities ───────────────────────────────────

    /**
     * Straight-line distance to a target waypoint in AR world coordinates.
     */
    fun distanceTo(waypoint: Waypoint): Float {
        val dx = waypoint.x - currentX
        val dz = waypoint.z - currentZ
        return sqrt(dx * dx + dz * dz)
    }

    /**
     * Bearing to waypoint relative to current heading.
     * Positive = turn right, Negative = turn left.
     */
    fun relativeBearingTo(waypoint: Waypoint): Float {
        val dx = waypoint.x - currentX
        val dz = waypoint.z - currentZ
        val absoluteBearing = Math.toDegrees(atan2(dx.toDouble(), dz.toDouble())).toFloat()
        return normalizeAngle(absoluteBearing - currentHeading)
    }

    // ── Drift Detection ──────────────────────────────────────

    /**
     * Estimate total path length traveled this session.
     * High values may indicate significant VIO drift.
     */
    fun totalDistanceTraveled(): Float {
        if (positionHistory.size < 2) return 0f
        var total = 0f
        for (i in 1 until positionHistory.size) {
            val (x1, z1) = positionHistory[i - 1]
            val (x2, z2) = positionHistory[i]
            total += sqrt((x2-x1).pow(2) + (z2-z1).pow(2))
        }
        return total
    }

    // ── Math Helpers ─────────────────────────────────────────

    private fun quaternionToYaw(qx: Float, qy: Float, qz: Float, qw: Float): Float {
        val sinYaw = 2f * (qw * qy + qz * qx)
        val cosYaw = 1f - 2f * (qx * qx + qy * qy)
        return Math.toDegrees(atan2(sinYaw.toDouble(), cosYaw.toDouble())).toFloat()
    }

    private fun normalizeAngle(angle: Float): Float {
        var a = angle % 360f
        if (a > 180f) a -= 360f
        if (a < -180f) a += 360f
        return a
    }

    /** Reset position to origin (call when new AR session starts) */
    fun reset() {
        currentX = 0f
        currentZ = 0f
        currentHeading = 0f
        positionHistory.clear()
        updateCount = 0
        Log.d(TAG, "Indoor positioning reset.")
    }
}
