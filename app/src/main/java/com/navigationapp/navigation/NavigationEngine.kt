package com.navigationapp.navigation

import android.util.Log
import com.navigationapp.domain.model.*
import com.navigationapp.domain.usecases.DecisionEngine
import com.navigationapp.feedback.HapticFeedbackManager
import com.navigationapp.feedback.VoiceGuidanceManager
import kotlinx.coroutines.*
import kotlin.math.*

/**
 * NavigationEngine
 * ─────────────────
 * The core path-planning and real-time guidance engine.
 *
 * Responsibilities:
 *  1. Maintain the current navigation path (list of Waypoints)
 *  2. Track device progress along the path using AR pose
 *  3. Process ML detections → NavigationInstruction (via UseCase)
 *  4. Drive VoiceGuidance + HapticFeedback outputs
 *  5. Detect arrival at destination
 *
 * Threading:
 *  - processDetections() called from ML background coroutine
 *  - Feedback calls are dispatched to main thread internally
 *
 * Path planning algorithm:
 *  Current: Waypoint list + greedy nearest-next selection
 *  Upgrade path: A* on a 2D grid map → smoother routes
 */
class NavigationEngine(
    private val voiceGuidance: VoiceGuidanceManager,
    private val hapticFeedback: HapticFeedbackManager
) {

    companion object {
        private const val TAG = "NavigationEngine"

        // Meters within which a waypoint is considered "reached"
        private const val WAYPOINT_REACH_RADIUS = 1.5f

        // Minimum seconds between consecutive voice announcements
        private const val TURN_THRESHOLD_DEG = 20f
    }

    private val decisionEngine = DecisionEngine()

    // GUARD 1 — Single Source of Truth Authority Flag.
    // Any code path that emits a NavigationInstruction must check this.
    // Set to false on destroy() to hard-stop any in-flight coroutine emissions.
    @Volatile private var isAuthoritative = true

    // RULE 1/2: Single certified output path. Activity wires this to ViewModel.updateNavigationInstruction().
    // No other code path is permitted to write arrowDirection, arrowUrgency, or obstacleAlert.
    var onInstructionReady: ((NavigationInstruction) -> Unit)? = null

    // Current navigation session state
    private var navigationState: NavigationState = NavigationState.INITIALIZING
    private var waypointList: List<Waypoint> = emptyList()
    private var currentWaypointIndex: Int = 0

    // Heading tracking
    private var lastKnownHeading: Float = 0f  // degrees

    // Coroutine scope for internal async work
    private val engineScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    // ── Session Control ──────────────────────────────────────

    /**
     * Start a navigation session with a given waypoint path.
     * Called when user selects a destination.
     *
     * @param waypoints Ordered list from start → destination
     */
    fun startNavigation(waypoints: List<Waypoint>) {
        waypointList = waypoints
        currentWaypointIndex = 0
        navigationState = NavigationState.NAVIGATING
        // GUARD 9: New session clears watchdog safe-mode lock from prior session
        decisionEngine.clearForceSafeMode()
        Log.d(TAG, "Navigation started: ${waypoints.size} waypoints.")
        voiceGuidance.speak("Navigation started. ${waypoints.size} checkpoints ahead.")
        hapticFeedback.pulseStart()
    }

    fun stopNavigation() {
        navigationState = NavigationState.INITIALIZING
        waypointList = emptyList()
        engineScope.coroutineContext.cancelChildren()
        voiceGuidance.speak("Navigation stopped.")
        Log.d(TAG, "Navigation stopped by user.")
    }

    // ── Core Processing Loop ─────────────────────────────────

    /**
     * Called every inference frame (~10 Hz) with fresh ML detections.
     * Runs entirely on the background thread from ARSessionManager.
     *
     * Pipeline:
     *  detections → UseCase → NavigationInstruction → Feedback
     */
    fun processDetections(detections: List<DetectedObject>, currentPose: ARPose?) {
        // GUARD 1: Authority check — reject any emission after destroy()
        if (!isAuthoritative) {
            Log.w(TAG, "GUARD 1: processDetections called after destroy() — ignoring")
            return
        }
        engineScope.launch {
            // 1. Get stabilized human-intelligent instruction from the Decision Engine
            val instruction = decisionEngine.execute(detections, currentPose)

            // 2. Update pose-based progress if we have AR position
            if (currentPose != null && navigationState == NavigationState.NAVIGATING) {
                updateWaypointProgress(currentPose)
            }

            // 3. Determine combined instruction (obstacle takes priority)
            val finalInstruction = when {
                instruction.urgency == Urgency.CRITICAL -> instruction
                navigationState == NavigationState.NAVIGATING -> mergeWithPathGuidance(instruction, currentPose)
                else -> instruction
            }

            // 4. Deliver feedback (debounced)
            deliverFeedback(finalInstruction)

            // GUARD 1: Re-check authority before emitting to ViewModel
            // (coroutine may have been in-flight when destroy() was called)
            if (!isAuthoritative) return@launch

            // RULE 1/2: Propagate certified final instruction to ViewModel on main thread.
            // This is the ONLY write path for arrow direction, urgency, and obstacle alert.
            withContext(Dispatchers.Main) {
                onInstructionReady?.invoke(finalInstruction)
            }
        }
    }

    // ── Waypoint Progress ────────────────────────────────────

    /**
     * Checks if the device has reached the current target waypoint.
     * Advances to next waypoint or announces arrival at destination.
     */
    private fun updateWaypointProgress(pose: ARPose) {
        if (waypointList.isEmpty() || currentWaypointIndex >= waypointList.size) return

        val target = waypointList[currentWaypointIndex]
        val distance = distanceToWaypoint(pose, target)

        Log.v(TAG, "Distance to waypoint ${target.label}: ${String.format("%.1f", distance)}m")

        if (distance < WAYPOINT_REACH_RADIUS) {
            if (target.isDestination) {
                onArrived(target)
            } else {
                // Advance to next waypoint
                currentWaypointIndex++
                val next = waypointList.getOrNull(currentWaypointIndex)
                if (next != null) {
                    voiceGuidance.speak("Checkpoint reached. Heading to ${next.label}.")
                    hapticFeedback.pulseCheckpoint()
                    Log.d(TAG, "Advanced to waypoint: ${next.label}")
                }
            }
        }
    }

    /**
     * Euclidean distance in XZ plane (floor plane in AR world).
     * Y axis is vertical (up) in ARCore — we ignore elevation.
     */
    private fun distanceToWaypoint(pose: ARPose, waypoint: Waypoint): Float {
        val dx = waypoint.x - pose.tx
        val dz = waypoint.z - pose.tz
        return sqrt(dx * dx + dz * dz)
    }

    // ── Path Guidance Merging ────────────────────────────────

    /**
     * Merges obstacle-avoidance instruction with path-following guidance.
     * Obstacle warnings always take priority.
     * If path is clear, compute turn direction toward next waypoint.
     */
    private fun mergeWithPathGuidance(obstacleInstruction: NavigationInstruction, pose: ARPose?): NavigationInstruction {
        // Obstacle and Safety states take priority (including Scanning and Pre-Critical warnings)
        val isSafetyState = obstacleInstruction.obstacleWarning != null || 
                            obstacleInstruction.urgency != Urgency.NORMAL ||
                            obstacleInstruction.instruction.contains("Scanning") ||
                            obstacleInstruction.instruction.contains("Detection lost")
                            
        if (isSafetyState) return obstacleInstruction

        // No pose → cannot compute direction
        pose ?: return obstacleInstruction

        val target = waypointList.getOrNull(currentWaypointIndex) ?: return obstacleInstruction

        // Compute bearing to next waypoint
        val dx = target.x - pose.tx
        val dz = target.z - pose.tz
        val targetBearing = Math.toDegrees(atan2(dx.toDouble(), dz.toDouble())).toFloat()

        // Derive current heading from quaternion
        val currentHeading = quaternionToHeading(pose.qx, pose.qy, pose.qz, pose.qw)

        // Relative angle to turn
        val relativeAngle = normalizeAngle(targetBearing - currentHeading)

        val (direction, text) = when {
            relativeAngle > TURN_THRESHOLD_DEG  -> Direction.RIGHT to "Turn right toward ${target.label}."
            relativeAngle < -TURN_THRESHOLD_DEG -> Direction.LEFT  to "Turn left toward ${target.label}."
            else                                 -> Direction.FORWARD to "Continue straight toward ${target.label}."
        }

        return NavigationInstruction(
            instruction = text,
            direction = direction,
            obstacleWarning = null,
            urgency = Urgency.NORMAL
        )
    }

    // ── Feedback Delivery ────────────────────────────────────

    /**
     * Feedback delivery dynamically managed by VoiceGuidance internally.
     */
    private suspend fun deliverFeedback(instruction: NavigationInstruction) {
        val isCritical = instruction.urgency == Urgency.CRITICAL

        withContext(Dispatchers.Main) {
            // Voice output leverages internalized semantic Hash Map cooldowns
            voiceGuidance.speak(
                text = instruction.instruction, 
                queueMode = if (isCritical) FLUSH else ADD,
                isCritical = isCritical
            )

            // Haptic patterns by urgency
            when (instruction.urgency) {
                Urgency.CRITICAL -> hapticFeedback.pulseCritical()
                Urgency.HIGH     -> hapticFeedback.pulseWarning()
                Urgency.NORMAL   -> hapticFeedback.pulseSoft()
                Urgency.LOW      -> { /* no haptic for low urgency */ }
            }
        }
    }

    // ── Arrival ──────────────────────────────────────────────

    private fun onArrived(destination: Waypoint) {
        navigationState = NavigationState.ARRIVED
        engineScope.launch(Dispatchers.Main) {
            voiceGuidance.speak("You have arrived at your destination: ${destination.label}.")
            hapticFeedback.pulseArrival()
        }
        Log.d(TAG, "Arrived at destination: ${destination.label}")
    }

    // ── Math Helpers ─────────────────────────────────────────

    /**
     * Converts ARCore quaternion to yaw (heading) in degrees.
     * Yaw = rotation around Y axis (vertical).
     */
    private fun quaternionToHeading(qx: Float, qy: Float, qz: Float, qw: Float): Float {
        val sinYaw = 2f * (qw * qy + qz * qx)
        val cosYaw = 1f - 2f * (qx * qx + qy * qy)
        return Math.toDegrees(atan2(sinYaw.toDouble(), cosYaw.toDouble())).toFloat()
    }

    /** Normalize angle to [-180, 180] range. */
    private fun normalizeAngle(angle: Float): Float {
        var a = angle % 360f
        if (a > 180f)  a -= 360f
        if (a < -180f) a += 360f
        return a
    }

    // TTS queue mode constants (mirrors TextToSpeech constants)
    private val FLUSH = android.speech.tts.TextToSpeech.QUEUE_FLUSH
    private val ADD   = android.speech.tts.TextToSpeech.QUEUE_ADD

    fun destroy() {
        // GUARD 1: Revoke authority — blocks any in-flight coroutine from emitting after teardown
        isAuthoritative = false
        // GUARD 13: Null all listener references to prevent memory leaks
        onInstructionReady = null
        engineScope.cancel()
    }
    
    fun triggerWatchdogReset(escalationFactor: Int = 1) {
        decisionEngine.triggerWatchdogReset(escalationFactor)
    }

    /** Exposed for session restart path — clears watchdog safe-mode lock. */
    fun clearDecisionSafeMode() {
        decisionEngine.clearForceSafeMode()
    }
}
