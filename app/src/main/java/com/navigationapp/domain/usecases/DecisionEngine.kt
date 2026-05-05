package com.navigationapp.domain.usecases

import android.util.Log
import com.navigationapp.domain.model.*

/**
 * Priority classifications for Detected Objects
 */
enum class EventPriority {
    P0_CRITICAL, // Immediate physical collision risk
    P1_PATH,     // Important route markers (Stairs, Doors)
    P2_BACKGROUND // Generic objects (Chair, Couch)
}

/**
 * DecisionEngine
 * ────────────────
 * Robotics Intelligence processor. Validates physical conditions over N frames
 * to completely eliminate "Phantom Speech" and UI flickering.
 *
 * GUARD 1 — Single Source of Truth:
 *   'internal' visibility ensures no external module can instantiate a second engine.
 *   Only NavigationEngine (same module) holds the authoritative instance.
 */
internal class DecisionEngine {

    // ── Guard Utilities ───────────────────────────────────────

    /**
     * Unified guard logger. All invariant violations route through here.
     * Tag convention: NAV_GUARD2, NAV_GUARD5, NAV_GUARD6, NAV_GUARD9, NAV_GUARD12
     */
    private fun guardLog(tag: String, message: String) {
        Log.e("NAV_GUARD", "[$tag] $message")
    }

    /**
     * Canonical safe fallback instruction.
     * Every guard violation returns this (or a low-urgency variant) via this helper.
     * Contract: DETECT → LOG → CORRECT → CONTINUE
     */
    private fun safeStop(
        message: String,
        urgency: Urgency = Urgency.LOW,
        obstacleWarning: String? = null
    ) = NavigationInstruction(
        instruction = message,
        direction = Direction.STOP,
        obstacleWarning = obstacleWarning,
        urgency = urgency
    )

    // ── State ─────────────────────────────────────────────────

    // Temporal Stability: Adaptive thresholding used instead of static frames
    private var historicalInstruction: NavigationInstruction? = null
    private var candidateInstruction: NavigationInstruction? = null
    private var consistencyCount = 0
    private var emptyFramesConsecutive = 0
    private var lastEvadeDirection: Direction = Direction.RIGHT
    private var lastEvadeChangeTime: Long = 0L
    private val AVOIDANCE_RADIUS_METERS = 5.0f

    private var lastPose: ARPose? = null
    private var lastPoseTime: Long = 0L
    private var stableFramesConsecutive = 0
    private var highMotionStartTime: Long = 0L
    private var watchdogRecoveryFrames = 0

    // GUARD 9 — Watchdog Containment
    @Volatile private var forceSafeMode = false
    private var totalConsecutiveWatchdogs = 0

    // Last known safe instruction — returned on NaN/spike rejection (GUARD 12)
    private var lastSafeInstruction: NavigationInstruction = safeStop("Scanning. Stay still.")

    // GUARD 4 — Reset Atomicity: synchronized block guarantees no partial reset state
    fun triggerWatchdogReset(escalationFactor: Int = 1) {
        synchronized(this) {
            totalConsecutiveWatchdogs++
            // GUARD 9: Escalate to permanent safe mode after 3 consecutive watchdog triggers
            if (totalConsecutiveWatchdogs > 3) {
                forceSafeMode = true
                guardLog("NAV_GUARD9", "forceSafeMode ACTIVATED after $totalConsecutiveWatchdogs consecutive watchdog timeouts")
            }
            watchdogRecoveryFrames = (2 * escalationFactor).coerceAtMost(15)
            historicalInstruction = null
            candidateInstruction = null
            consistencyCount = 0
            emptyFramesConsecutive = 0
            stableFramesConsecutive = 0
            highMotionStartTime = 0L
            // GUARD 4: Hysteresis timer and direction memory zeroed atomically
            lastEvadeChangeTime = 0L
            lastEvadeDirection = Direction.RIGHT
        }
    }

    /** Releases safe-mode lock. Call only on confirmed full session restart. */
    fun clearForceSafeMode() {
        synchronized(this) {
            forceSafeMode = false
            totalConsecutiveWatchdogs = 0
        }
    }

    fun execute(detections: List<DetectedObject>, currentPose: ARPose? = null): NavigationInstruction {
        Log.d("DecisionEngine", "execute: detections=${detections.size} pose=${currentPose != null} watchdogs=$totalConsecutiveWatchdogs safeMode=$forceSafeMode")

        // GUARD 9: forceSafeMode is permanent until session restart — always return STOP
        if (forceSafeMode) {
            val safeMode = NavigationInstruction(
                instruction = "System stabilizing. Stay still.",
                direction = Direction.STOP,
                obstacleWarning = "STOP",
                urgency = Urgency.CRITICAL
            )
            return validateInvariant(safeMode, currentSpeed = 0f, emptyFrames = emptyFramesConsecutive)
        }

        if (watchdogRecoveryFrames > 0) {
            watchdogRecoveryFrames--
            val recovering = NavigationInstruction(
                instruction = "Scanning. Recovering.",
                direction = Direction.STOP,
                obstacleWarning = null,
                urgency = Urgency.LOW
            )
            return validateInvariant(recovering, currentSpeed = 0f, emptyFrames = emptyFramesConsecutive)
        }
        
        // Motion calculation for CLEAR validation
        var currentSpeed = 0f
        if (currentPose != null && lastPose != null) {
            val dt = (System.currentTimeMillis() - lastPoseTime) / 1000f
            if (dt > 0.001f) {
                val dx = currentPose.tx - lastPose!!.tx
                val dy = currentPose.ty - lastPose!!.ty
                val dz = currentPose.tz - lastPose!!.tz
                val rawSpeed = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz) / dt

                // GUARD 12 — Pose Safety Clamp: NaN or impossible spike → return last safe instruction
                if (rawSpeed.isNaN() || rawSpeed > 10f) {
                    guardLog("NAV_GUARD12", "Invalid speed=$rawSpeed — returning lastSafeInstruction")
                    return lastSafeInstruction
                }

                currentSpeed = rawSpeed.coerceIn(0f, 10f)
                // Micro-pose noise filter (prevent false motion locks under very slow jitter)
                if (currentSpeed < 0.05f) currentSpeed = 0f
            }
        }
        if (currentPose != null) {
            lastPose = currentPose
            lastPoseTime = System.currentTimeMillis()
        }

        if (currentSpeed < 0.5f) {
            stableFramesConsecutive++
            highMotionStartTime = 0L
        } else {
            stableFramesConsecutive = 0
            if (highMotionStartTime == 0L) highMotionStartTime = System.currentTimeMillis()
        }

        // 2. & 4. Motion-Aware Decision Gating (Block during high motion blur or until stabilized)
        if (currentSpeed >= 0.5f || stableFramesConsecutive < 3) {
            // 3. CRITICAL Priority Override
            if (historicalInstruction?.urgency == Urgency.CRITICAL || historicalInstruction?.direction == Direction.STOP) {
                return NavigationInstruction(
                    instruction = "Scanning. Stay still.",
                    direction = Direction.STOP,
                    obstacleWarning = "STOP",
                    urgency = Urgency.CRITICAL
                )
            }
            
            // 1. Motion Gating Saturation Edge Case (prevent permanent freeze)
            if (highMotionStartTime > 0L && (System.currentTimeMillis() - highMotionStartTime > 2000L)) {
                return NavigationInstruction(
                    instruction = "Scanning. Slow down.",
                    direction = Direction.STOP,
                    obstacleWarning = null,
                    urgency = Urgency.LOW
                )
            }
            
            return historicalInstruction ?: NavigationInstruction(
                instruction = "Scanning. Slow down.",
                direction = Direction.STOP,
                obstacleWarning = null,
                urgency = Urgency.LOW
            )
        }
        
        // Safety Mode & 5. Confidence Collapse Handling
        val peakConfidence = detections.maxOfOrNull { it.confidence } ?: 0f
        if (peakConfidence in 0.01f..0.3f && detections.isNotEmpty()) {
            return validateConsistency(
                NavigationInstruction(
                    instruction = "Scanning. Uncertain environment.",
                    direction = Direction.STOP,
                    obstacleWarning = "Uncertain environment",
                    urgency = Urgency.LOW
                )
            )
        }

        val relevantObstacles = detections.filter { 
            (it.distance in 0.01f..AVOIDANCE_RADIUS_METERS) || (it.distance < 0f && it.boundingBox.height() > 0.4f) 
        }.sortedWith(compareBy({ if (it.distance > 0f) it.distance else Float.MAX_VALUE }, { -it.confidence }))

        if (relevantObstacles.isEmpty()) {
            emptyFramesConsecutive++
            
            // 15. Auto-release STOP state with re-evaluation
            if (historicalInstruction?.direction == Direction.STOP && emptyFramesConsecutive > 8) {
                lastEvadeDirection = Direction.FORWARD
                historicalInstruction = null
            }
            
            // 6. Movement-based memory invalidation
            if (emptyFramesConsecutive > 15) {
                lastEvadeDirection = Direction.FORWARD
                historicalInstruction = null
            }
            
            // GUARD 6 — CLEAR Gate: both conditions must be met, never crash
            val isClearValid = emptyFramesConsecutive >= 8 && currentSpeed < 0.5f
            return if (isClearValid) {
                val clearInstruction = validateConsistency(
                    NavigationInstruction(
                        instruction = "Path clear.",
                        direction = Direction.FORWARD,
                        obstacleWarning = null,
                        urgency = Urgency.NORMAL
                    )
                )
                // GUARD 6: Post-construction safety check — degrade to lastSafeInstruction if gate no longer holds
                // (validateConsistency may return historicalInstruction which was constructed under different conditions)
                if (clearInstruction.direction == Direction.FORWARD &&
                    (emptyFramesConsecutive < 8 || currentSpeed >= 0.5f)) {
                    guardLog("NAV_GUARD6", "CLEAR rejected post-consistency — emptyFrames=$emptyFramesConsecutive speed=$currentSpeed")
                    return validateInvariant(lastSafeInstruction, currentSpeed, emptyFramesConsecutive)
                }
                validateInvariant(clearInstruction, currentSpeed, emptyFramesConsecutive)
            } else if (emptyFramesConsecutive >= 4) {
                // INVARIANT 3: CRITICAL persistence — dropout can NEVER emit a lateral direction
                val lastWasCritical = historicalInstruction?.urgency == Urgency.CRITICAL
                val lastWasStop = historicalInstruction?.direction == Direction.STOP
                val forceStop = lastWasCritical || lastWasStop

                // 5. Dropout Safety Logic (CRITICAL + dropout -> force 'Stay still')
                val safeDirText = when {
                    forceStop -> " Stay still."
                    historicalInstruction?.direction == Direction.LEFT ||
                    historicalInstruction?.direction == Direction.SOFT_LEFT -> " Keep veering left."
                    historicalInstruction?.direction == Direction.RIGHT ||
                    historicalInstruction?.direction == Direction.SOFT_RIGHT -> " Keep veering right."
                    else -> " Move phone slightly."
                }
                
                validateConsistency(
                    NavigationInstruction(
                        instruction = "Scanning.$safeDirText",
                        // INVARIANT 3: CRITICAL or STOP last state → direction MUST be STOP, no exceptions
                        direction = if (forceStop) Direction.STOP else (historicalInstruction?.direction ?: Direction.FORWARD),
                        obstacleWarning = if (forceStop) historicalInstruction?.obstacleWarning else null,
                        urgency = if (lastWasCritical) Urgency.CRITICAL else Urgency.LOW
                    )
                )
            } else {
                // 1..3 frames of empty space -> return exact history to prevent UI jitter
                historicalInstruction ?: NavigationInstruction(
                    instruction = "Scanning. Move phone slightly.",
                    direction = Direction.FORWARD,
                    obstacleWarning = null,
                    urgency = Urgency.LOW
                )
            }
        }

        emptyFramesConsecutive = 0

        // 2. Prioritize closest obstacle only
        val closestObstacle = relevantObstacles.first()
        val cx = (closestObstacle.boundingBox.left + closestObstacle.boundingBox.right) / 2f
        val width = closestObstacle.boundingBox.width()
        val label = closestObstacle.label.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        
        var leftBlocked = false
        var centerBlocked = false
        var rightBlocked = false

        if (width > 0.5f && cx in 0.2f..0.8f) {
            leftBlocked = true; centerBlocked = true; rightBlocked = true
        } else if (cx <= 0.33f) {
            leftBlocked = true
        } else if (cx in 0.33f..0.66f) {
            centerBlocked = true
        } else {
            rightBlocked = true
        }

        val isCritical = closestObstacle.distance in 0.01f..1.0f
        // 4. Pre-critical warning layer (1.0m to 1.5m)
        val isPreCritical = closestObstacle.distance > 1.0f && closestObstacle.distance <= 1.5f
        val isWarning = closestObstacle.distance > 1.5f && closestObstacle.distance < 2.5f

        val leftClearance = relevantObstacles.filter { (it.boundingBox.left + it.boundingBox.right) / 2f < 0.5f }.minOfOrNull { it.distance } ?: Float.MAX_VALUE
        val rightClearance = relevantObstacles.filter { (it.boundingBox.left + it.boundingBox.right) / 2f >= 0.5f }.minOfOrNull { it.distance } ?: Float.MAX_VALUE

        // 1. Critical obstacle interrupt (no delay)
        if (isCritical) {
            val criticalInstruction = if (centerBlocked || (leftBlocked && rightBlocked)) {
                NavigationInstruction(
                    instruction = "CRITICAL. $label extremely close. STOP.",
                    direction = Direction.STOP,
                    obstacleWarning = "STOP",
                    urgency = Urgency.CRITICAL
                )
            } else {
                val evadeDir = if (leftBlocked) Direction.RIGHT else Direction.LEFT
                val evadeText = if (leftBlocked) "Move right" else "Move left"
                lastEvadeDirection = evadeDir
                NavigationInstruction(
                    instruction = "CRITICAL. $label very close. $evadeText.",
                    direction = evadeDir,
                    obstacleWarning = evadeText,
                    urgency = Urgency.CRITICAL
                )
            }
            historicalInstruction = criticalInstruction
            return criticalInstruction
        }

        // 3. Distance-based urgency (SOFT / HARD / CRITICAL)
        val avoidLeft = if (isWarning) Direction.SOFT_LEFT else Direction.LEFT
        val avoidRight = if (isWarning) Direction.SOFT_RIGHT else Direction.RIGHT
        val avoidLeftText = if (isWarning) "Veer left" else "Move left"
        val avoidRightText = if (isWarning) "Veer right" else "Move right"
        val currentUrgency = if (isPreCritical) Urgency.HIGH else if (isWarning) Urgency.NORMAL else Urgency.HIGH

        // Multi-Object Reasoning UI
        val proposed = when {
            leftBlocked && centerBlocked && rightBlocked -> NavigationInstruction(
                instruction = "Path completely blocked ahead. Stop.",
                direction = Direction.STOP,
                obstacleWarning = "Stop",
                urgency = currentUrgency
            )
            leftBlocked && centerBlocked -> {
                lastEvadeDirection = Direction.RIGHT
                NavigationInstruction(
                    instruction = "$label ahead on left. $avoidRightText.",
                    direction = avoidRight,
                    obstacleWarning = avoidRightText,
                    urgency = currentUrgency
                )
            }
            rightBlocked && centerBlocked -> {
                lastEvadeDirection = Direction.LEFT
                NavigationInstruction(
                    instruction = "$label ahead on right. $avoidLeftText.",
                    direction = avoidLeft,
                    obstacleWarning = avoidLeftText,
                    urgency = currentUrgency
                )
            }
            centerBlocked -> {
                // 1. Direction memory with validation (no stubborn bias)
                val preferLeft = lastEvadeDirection == Direction.LEFT
                var goLeft = preferLeft

                if (preferLeft && leftClearance < rightClearance) {
                    goLeft = false
                } else if (!preferLeft && rightClearance < leftClearance) {
                    goLeft = true
                }

                // 8. Apply hysteresis lock (≈600ms) to prevent oscillation
                val currentTime = System.currentTimeMillis()
                val lockDuration = currentTime - lastEvadeChangeTime
                val isLocked = (lockDuration < 600L)
                val currentClearance = if (preferLeft) leftClearance else rightClearance
                
                // Override flip if we're locked AND current direction is still relatively safe
                // 6. Direction Lock Starvation Prevention: break lock if > 2000ms
                if (isLocked && currentClearance > 1.0f && lockDuration < 2000L) {
                    goLeft = preferLeft
                }

                if (goLeft != preferLeft) {
                    lastEvadeChangeTime = currentTime
                }

                val chosenDir = if (goLeft) avoidLeft else avoidRight
                val chosenText = if (goLeft) avoidLeftText else avoidRightText
                lastEvadeDirection = if (goLeft) Direction.LEFT else Direction.RIGHT

                NavigationInstruction(
                    instruction = "$label ahead. $chosenText.",
                    direction = chosenDir,
                    obstacleWarning = chosenText,
                    urgency = currentUrgency
                )
            }
            leftBlocked -> {
                lastEvadeDirection = Direction.RIGHT
                NavigationInstruction(
                    instruction = "$label on left. $avoidRightText.",
                    direction = avoidRight,
                    obstacleWarning = null,
                    urgency = Urgency.NORMAL
                )
            }
            rightBlocked -> {
                lastEvadeDirection = Direction.LEFT
                NavigationInstruction(
                    instruction = "$label on right. $avoidLeftText.",
                    direction = avoidLeft,
                    obstacleWarning = null,
                    urgency = Urgency.NORMAL
                )
            }
            else -> NavigationInstruction(
                instruction = "Path clear.",
                direction = Direction.FORWARD,
                obstacleWarning = null,
                urgency = Urgency.NORMAL
            )
        }

        val result = validateConsistency(proposed)
        val safe = validateInvariant(result, currentSpeed, emptyFramesConsecutive)
        lastSafeInstruction = safe
        return safe
    }

    /**
     * GUARD 14 — Regression Tripwire.
     *
     * CONTRACT: DETECT → LOG → CORRECT → CONTINUE
     *   - Detects violations, logs them via guardLog(), returns a corrected safe instruction.
     *   - Pipeline never dies. Caller always uses the returned value.
     *   - eng/userdebug builds additionally throw to surface violations during development.
     *
     * INVARIANT: always returns a valid, safe NavigationInstruction.
     */
    private fun validateInvariant(
        instruction: NavigationInstruction,
        currentSpeed: Float,
        emptyFrames: Int
    ): NavigationInstruction {

        // GUARD 5: FORWARD during motion — degrade to STOP
        if (instruction.direction == Direction.FORWARD && currentSpeed >= 0.5f) {
            val msg = "FORWARD at speed=$currentSpeed emptyFrames=$emptyFrames — overriding to STOP"
            guardLog("NAV_GUARD5", msg)
            if (android.os.Build.TYPE == "eng" || android.os.Build.TYPE == "userdebug") {
                error("[NAV_GUARD5] $msg")
            }
            return safeStop("Scanning. Slow down.")
        }

        // GUARD 2 (runtime re-check): CRITICAL + FORWARD — validateConsistency can return a stale
        // historicalInstruction built before an urgency state transition.
        if (instruction.urgency == Urgency.CRITICAL && instruction.direction == Direction.FORWARD) {
            val msg = "CRITICAL + FORWARD at emission — overriding to STOP"
            guardLog("NAV_GUARD2", msg)
            if (android.os.Build.TYPE == "eng" || android.os.Build.TYPE == "userdebug") {
                error("[NAV_GUARD2] $msg")
            }
            return safeStop("CRITICAL. Stop immediately.", urgency = Urgency.CRITICAL, obstacleWarning = "STOP")
        }

        return instruction // Valid — pass through unchanged
    }

    private fun validateConsistency(proposed: NavigationInstruction): NavigationInstruction {
        // 2. Use strict confirmation thresholds to prevent oscillation
        val adaptiveThreshold = when (proposed.urgency) {
            Urgency.HIGH -> 2
            Urgency.NORMAL -> 4
            Urgency.LOW -> 5
            Urgency.CRITICAL -> 0
        }

        if (historicalInstruction?.instruction == proposed.instruction) {
            consistencyCount = 0
            candidateInstruction = null
            return proposed
        }

        if (candidateInstruction?.instruction == proposed.instruction) {
            consistencyCount++
        } else {
            consistencyCount = 1
            candidateInstruction = proposed
        }

        return if (consistencyCount >= adaptiveThreshold) {
            historicalInstruction = proposed
            candidateInstruction = null
            proposed
        } else {
            historicalInstruction ?: proposed
        }
    }
}
