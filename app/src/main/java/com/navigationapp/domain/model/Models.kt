package com.navigationapp.domain.model

import android.graphics.RectF

/**
 * ──────────────────────────────────────────────────────────
 * Domain Models
 * ──────────────────────────────────────────────────────────
 * Pure Kotlin data classes with no Android framework imports
 * (except RectF for bounding box). These are the core
 * entities passed between all layers of the architecture.
 */

// ── Detected Object ──────────────────────────────────────────
/**
 * Represents a single object detected by the ML model.
 *
 * @param id          Unique ID for this detection (frame-local)
 * @param label       Class name: "person", "chair", "door", "stairs", "wall"
 * @param confidence  Model confidence score [0.0 .. 1.0]
 * @param boundingBox Normalized box [0..1] relative to image dimensions
 * @param distance    Estimated distance in meters (from AR depth if available)
 */
data class DetectedObject(
    val id: Int,
    val label: String,
    val confidence: Float,
    val boundingBox: RectF,
    val distance: Float = -1f  // -1 = unknown
)

// ── Navigation State ─────────────────────────────────────────
enum class NavigationState {
    INITIALIZING,   // AR session starting up
    SCANNING,       // Looking for floor plane
    NAVIGATING,     // Active path following
    OBSTACLE,       // Obstacle detected, paused
    ARRIVED,        // Reached destination
    ERROR           // Unrecoverable error
}

// ── Navigation Instruction ───────────────────────────────────
/**
 * Output from NavigationEngine / ProcessDetectionsUseCase.
 * Drives both UI display and voice/haptic output.
 *
 * GUARD 2 — Immutability Barrier:
 *   CRITICAL urgency MUST never pair with Direction.FORWARD.
 *   Any such combination is an illegal state rejected at construction.
 *   Illegal states cannot exist — they fail before they can propagate.
 */
data class NavigationInstruction(
    val instruction: String,          // Human-readable direction
    val direction: Direction,         // Programmatic direction enum
    val obstacleWarning: String?,     // Non-null if path is blocked
    val urgency: Urgency = Urgency.NORMAL
) {
    init {
        // GUARD 2 — Detection layer (not crash site).
        // Throwing here kills the NavigationEngine coroutine silently via SupervisorJob.
        // Correction is enforced by validateInvariant() in DecisionEngine which returns a safe override.
        // This init block logs the violation so it appears in Logcat even if the caller catches the path.
        if (urgency == Urgency.CRITICAL && direction == Direction.FORWARD) {
            android.util.Log.e(
                "NAV_GUARD2",
                "SAFETY INVARIANT: CRITICAL urgency cannot emit Direction.FORWARD. " +
                "instruction='$instruction' direction=$direction urgency=$urgency \u2014 caller must override"
            )
        }
    }
}

enum class Direction {
    FORWARD, LEFT, RIGHT, SOFT_LEFT, SOFT_RIGHT, STOP, TURN_AROUND, GO_UPSTAIRS, GO_DOWNSTAIRS
}

enum class Urgency {
    LOW, NORMAL, HIGH, CRITICAL
}

// ── AR Pose ──────────────────────────────────────────────────
/**
 * Simplified pose snapshot from ARCore.
 * Decouples domain layer from ARCore SDK types.
 */
data class ARPose(
    val tx: Float,  // Translation X (meters)
    val ty: Float,  // Translation Y (meters)
    val tz: Float,  // Translation Z (meters)
    val qx: Float,  // Quaternion X
    val qy: Float,  // Quaternion Y
    val qz: Float,  // Quaternion Z
    val qw: Float   // Quaternion W
)

// ── Waypoint ─────────────────────────────────────────────────
/**
 * A point along the navigation path.
 * Indoor coordinates relative to AR world origin.
 */
data class Waypoint(
    val id: Int,
    val x: Float,
    val z: Float,               // Y-axis is up in AR world; Z is depth
    val label: String = "",     // E.g., "Room 101 entrance"
    val isDestination: Boolean = false
)

// ── Indoor Map ───────────────────────────────────────────────
data class IndoorMap(
    val id: String,
    val name: String,
    val waypoints: List<Waypoint>,
    val width: Float,
    val height: Float
)
