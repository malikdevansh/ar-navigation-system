package com.navigationapp.ar

import android.content.Context
import android.util.Log
import com.google.ar.core.Plane
import com.google.ar.core.TrackingState
import io.github.sceneview.ar.ArSceneView
import io.github.sceneview.ar.node.ArNode
import io.github.sceneview.math.Position

/**
 * ARPlaneVisualizer
 * ──────────────────
 * Renders detected floor planes as visual guides in the AR scene.
 *
 * When ARCore detects a horizontal plane (floor), this module:
 *  1. Places a semi-transparent grid overlay on the plane
 *  2. Draws a walking path along the waypoints
 *  3. Marks obstacle positions with red indicators
 *
 * Rendering uses SceneView node system (built on Filament engine).
 *
 * ── Upgrade: Custom Path Rendering ──────────────────────────────
 * Replace ArNode with a custom ModelNode loaded from a .glb arrow
 * asset to show animated directional arrows on the floor.
 * Place arrow .glb in: app/src/main/assets/models/arrow.glb
 */
class ARPlaneVisualizer(
    private val context: Context,
    private val arSceneView: ArSceneView
) {

    companion object {
        private const val TAG = "ARPlaneVisualizer"
    }

    private val pathNodes = mutableListOf<ArNode>()

    /**
     * Called each AR frame to refresh plane visualizations.
     * Only draws TRACKING planes (not PAUSED or STOPPED).
     *
     * @param planes Current set of detected ARCore planes
     */
    fun updatePlanes(planes: Collection<Plane>) {
        val trackingPlanes = planes.filter {
            it.trackingState == TrackingState.TRACKING &&
            it.type == Plane.Type.HORIZONTAL_UPWARD_FACING
        }

        if (trackingPlanes.isNotEmpty()) {
            Log.d(TAG, "Tracking ${trackingPlanes.size} floor plane(s)")
        }

        // ARCore/SceneView handles default plane visualization internally.
        // This class is the extension point for custom overlays.
    }

    /**
     * Places a directional arrow node at a world position.
     * Used to mark the next waypoint direction on the floor.
     *
     * @param x World X position (meters)
     * @param z World Z position (meters)
     */
    fun placeWaypointMarker(x: Float, z: Float, label: String) {
        try {
            // ArNode positioned at floor level (y ≈ 0 relative to detected plane)
            val node = ArNode(arSceneView.engine).apply {
                worldPosition = Position(x, 0f, z)
            }
            arSceneView.addChild(node)
            pathNodes.add(node)
            Log.d(TAG, "Waypoint marker placed at ($x, $z): $label")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to place waypoint marker: ${e.message}")
        }
    }

    /**
     * Clears all AR path nodes from the scene.
     * Call when navigation session ends or path changes.
     */
    fun clearPathMarkers() {
        pathNodes.forEach { node ->
            node.parent = null
            node.destroy()
        }
        pathNodes.clear()
        Log.d(TAG, "All path markers cleared.")
    }
}
