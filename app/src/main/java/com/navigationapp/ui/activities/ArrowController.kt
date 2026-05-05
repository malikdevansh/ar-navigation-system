package com.navigationapp.ui.activities

import android.animation.ValueAnimator
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.content.ContextCompat
import com.navigationapp.R
import com.navigationapp.domain.model.Direction

/**
 * ArrowController
 * ─────────────────
 * Handles native 2.5D physical projection and rotation of the spatial navigation arrow.
 * Uses continuous LERP implementation to mathematically smooth the arrow's tracking.
 * Includes Failsafe speed alterations.
 */
class ArrowController(private val activity: ARNavigationActivity) {
    private var spatialArrowView: ImageView? = null
    private var currentAngle = 0f

    fun setupArrowUI(rootView: ViewGroup) {
        if (spatialArrowView != null) return

        // Construct dynamic 2.5D projected matrix
        spatialArrowView = ImageView(activity).apply {
            setImageResource(R.drawable.ic_navigation_arrow)
            setColorFilter(ContextCompat.getColor(activity, R.color.safe))
            layoutParams = FrameLayout.LayoutParams(400, 400).apply {
                gravity = android.view.Gravity.CENTER_HORIZONTAL or android.view.Gravity.BOTTOM
                bottomMargin = 250
            }
            // Simulate physical floor anchor by projecting perspective
            rotationX = 65f
            cameraDistance = 8000f
            elevation = -10f
        }

        rootView.addView(spatialArrowView)
    }

    /**
     * GUARD 10 — Arrow Truth Binding.
     * This is the ONLY permitted entry point for arrow updates driven by the certified pipeline.
     * Accepts the full NavigationInstruction — arrow cannot re-interpret or modify direction meaning.
     * The isScanning flag is derived from the instruction itself, not computed independently.
     */
    fun updateArrow(instruction: com.navigationapp.domain.model.NavigationInstruction) {
        val isScanning = instruction.instruction.startsWith("Scanning")
        updateDirection(instruction.direction, isScanning, instruction.urgency, confidence = 1.0f)
    }

    /**
     * Executes Continuous Spatial Tracking with FailSafes.
     * RULE 11: Arrow state is authoritative — STOP must be visually distinct from FORWARD.
     */
    fun updateDirection(direction: Direction, isScanning: Boolean, urgency: com.navigationapp.domain.model.Urgency = com.navigationapp.domain.model.Urgency.NORMAL, confidence: Float = 1.0f) {
        val isStop = direction == Direction.STOP

        val targetRotation = when (direction) {
            Direction.FORWARD   -> 0f
            Direction.LEFT      -> -90f
            Direction.RIGHT     -> 90f
            Direction.SOFT_LEFT -> -45f
            Direction.SOFT_RIGHT -> 45f
            Direction.STOP      -> 0f  // Angle is irrelevant — arrow is hidden for STOP
            else                -> 0f
        }

        val targetColor = if (isStop) {
            ContextCompat.getColor(activity, R.color.danger)
        } else {
            ContextCompat.getColor(activity, R.color.safe)
        }

        spatialArrowView?.let { node ->
            if (isStop) {
                // RULE 11: STOP is unambiguous — hide arrow immediately. No LERP, no rotation.
                node.animate().alpha(0f).setDuration(150).start()
                node.setColorFilter(targetColor)
                // Snap angle to 0 so resume from STOP starts clean
                currentAngle = 0f
                return@let
            }

            // Restore arrow visibility when not in STOP
            if (node.alpha < 0.1f) {
                node.animate().cancel()
                node.alpha = 0f
                node.animate().alpha(if (isScanning) 0.5f else 0.5f + (0.5f * confidence)).setDuration(200).start()
            }

            // 9. Adaptive Arrow Motion (UI Layer)
            val lerpFactor = if (isScanning) {
                0.05f
            } else {
                when (urgency) {
                    com.navigationapp.domain.model.Urgency.CRITICAL -> 1.0f // fast snap
                    com.navigationapp.domain.model.Urgency.HIGH     -> 0.15f
                    else                                             -> 0.08f // NORMAL -> smooth LERP
                }
            }
            // 11. Angular deadzone to prevent micro-jitter
            if (kotlin.math.abs(targetRotation - currentAngle) > 1.5f) {
                currentAngle = lerp(currentAngle, targetRotation, lerpFactor)
            } else {
                currentAngle = targetRotation
            }

            node.rotation = currentAngle
            node.setColorFilter(targetColor)
            
            // 9 & 10. Adaptive arrow visual confidence (alpha + scale)
            val targetAlpha = if (isScanning) 0.5f else 0.5f + (0.5f * confidence)
            val targetScale = if (isScanning) 0.8f else 0.8f + (0.2f * confidence)
            
            node.alpha = lerp(node.alpha, targetAlpha, 0.1f)
            node.scaleX = lerp(node.scaleX, targetScale, 0.1f)
            node.scaleY = lerp(node.scaleY, targetScale, 0.1f)
        }
    }

    private fun lerp(start: Float, end: Float, fraction: Float): Float {
        return start + (end - start) * fraction
    }
}
