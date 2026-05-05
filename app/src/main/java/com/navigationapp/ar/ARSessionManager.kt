package com.navigationapp.ar

import android.graphics.Bitmap
import android.graphics.RectF
import android.util.Log
import androidx.annotation.OptIn
import androidx.lifecycle.LifecycleOwner
import com.google.ar.core.*
import com.google.ar.core.exceptions.*
import com.navigationapp.domain.model.ARPose
import com.navigationapp.domain.model.DetectedObject
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.YuvImage
import java.io.ByteArrayOutputStream
import com.navigationapp.ml.ObjectDetector
import com.navigationapp.navigation.NavigationEngine
import io.github.sceneview.ar.ArSceneView
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.pow
import kotlin.math.sqrt

enum class ARSessionState {
    CREATED,
    INITIALIZED,
    RUNNING,
    PAUSED,
    DESTROYED
}

class ARSessionManager(
    private val arSceneView: ArSceneView,
    private val objectDetector: ObjectDetector,
    private val navigationEngine: NavigationEngine
) {

    companion object {
        private const val TAG = "ARSessionManager"
        private const val DISTANCE_THRESHOLD_METERS = 0.02 
    }

    private val arSession: Session? get() = arSceneView.arSession
    private val mlScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    
    // Limits TFLite overlapping
    private val isInferencing = AtomicBoolean(false)

    var onDetectionsListener: ((List<DetectedObject>) -> Unit)? = null
    var onPoseUpdateListener: ((ARPose) -> Unit)? = null
    var onSessionReady: (() -> Unit)? = null
    private var hasNotifiedReady = false

    // Adaptive Performance Metrics
    private var frameCount = 0L // 🔴 Step 2: Smart Frame skip counter
    private var mlFallbackTriggerMs = 300L
    private var lastInferenceTime = 0L
    private var emptyFramesCounter = 0

    // Temporal Memory
    private var lastValidDetections = listOf<DetectedObject>()
    private var lastValidDetectionsTime = 0L

    // Reusable memory block (🔴 Step 5: No reallocation)
    private var reusableBitmap: Bitmap? = null
    private val bitmapOptions = BitmapFactory.Options().apply { inMutable = true }
    
    // 🔴 Fallback UI Observer
    var onTrackingFallbackListener: ((Boolean) -> Unit)? = null
    private var currentFallbackState = false

    // Predictive Spatial Core
    private var smoothedPose: ARPose? = null
    private var lastRawPose: ARPose? = null
    private var lastInferredPose: ARPose? = null
    private var consecutiveWatchdogs = 0
    private var lastPoseTimestamp: Long = 0L
    private var currentVelocity = FloatArray(3) // [vx, vy, vz]
    
    // Smooth Factors
    private val alphaTrans = 0.25f 
    private val alphaRot = 0.35f 

    // Neural Confidence Target Tracker
    private val objectTracker = TemporalObjectTracker()

    var currentState = ARSessionState.CREATED
        private set

    init {
        arSceneView.onArSessionCreated = { session ->
            val config = session.config
            config.updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
            config.focusMode = Config.FocusMode.AUTO
            config.instantPlacementMode = Config.InstantPlacementMode.LOCAL_Y_UP
            try { session.configure(config) } catch (e: Exception) {
                Log.e(TAG, "onArSessionCreated: session.configure failed: ${e.message}")
            }
            // SceneView owns the ARCore session lifecycle — it has already called session.resume()
            // internally before this callback fires. Calling it again throws CameraNotAvailableException.
            // Just transition state to RUNNING so the onFrame gate opens.
            currentState = ARSessionState.RUNNING
            Log.d(TAG, "STATE: ARSession created by SceneView → RUNNING")
        }

        arSceneView.onFrame = { _ ->
            if (currentState == ARSessionState.RUNNING) {
                // Notify UI that AR is live (first frame = camera is working)
                if (!hasNotifiedReady) {
                    hasNotifiedReady = true
                    Log.d(TAG, "STATE: AR first frame received — session is READY")
                    onSessionReady?.invoke()
                }

                val arFrame = arSceneView.currentFrame
                if (arFrame != null) {
                    val currentSmoothedPose = getPredictiveSmoothedPose(arFrame.camera.pose)
                    currentSmoothedPose.let { 
                        onPoseUpdateListener?.invoke(it) 
                    }
                    
                    // 🔴 1. TRACKING CHECK & 2. SAFE HIT TEST & 3. VALIDATION
                    val camera = arFrame.camera
                    var hasPlaneTracking = false
                    
                    if (camera.trackingState == TrackingState.TRACKING) {
                        try {
                            val width = arSceneView.width.toFloat()
                            val height = arSceneView.height.toFloat()
                            if (width > 0 && height > 0) {
                                val hitResults = arFrame.frame.hitTest(width / 2f, height / 2f)
                                for (hit in hitResults) {
                                    val trackable = hit.trackable
                                    // 🔴 Step 4: Allow both Plane and Point for absolute anchor placement stability
                                    if ((trackable is Plane && trackable.isPoseInPolygon(hit.hitPose)) || trackable is Point) {
                                        hasPlaneTracking = true
                                        break
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "HitTest failed: ${e.message}")
                        }
                    }
                    
                    // 🔴 4. FALLBACK SYSTEM — show/hide overlay based on plane tracking
                    // NOTE: ML inference runs regardless of plane tracking state.
                    // hasPlaneTracking only controls the fallback UI banner — it does NOT block the vision pipeline.
                    if (!hasPlaneTracking) {
                        if (!currentFallbackState) {
                            currentFallbackState = true
                            onTrackingFallbackListener?.invoke(true)
                        }
                    } else {
                        if (currentFallbackState) {
                            currentFallbackState = false
                            onTrackingFallbackListener?.invoke(false)
                        }
                    }

                    // FRAME_CHECK heartbeat — confirms frame pipeline is alive
                    // Filter: adb logcat -s FRAME_CHECK
                    Log.d("FRAME_CHECK", "Frame alive | tracking=${camera.trackingState} | planes=$hasPlaneTracking | state=$currentState")

                    // ML inference runs on any TRACKING frame — plane detection is not a prerequisite
                    if (camera.trackingState == TrackingState.TRACKING) {
                        if (shouldProcessFrame(currentSmoothedPose)) {
                            processARFrame(arFrame.frame, currentSmoothedPose)
                        }
                    } else {
                        // Not tracking — emit empty so NavigationEngine stays in STOP/scanning state
                        onDetectionsListener?.invoke(emptyList())
                        navigationEngine.processDetections(emptyList(), currentSmoothedPose)
                    }
                    
                    logPerformanceMetrics()
                }
            }
        }
    }

    fun initSession() {
        if (currentState == ARSessionState.DESTROYED) return
        arSceneView.apply {
            // 🔴 6. FORCE PLANE DETECTION
            planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
            depthEnabled = true 
            lightEstimationMode = Config.LightEstimationMode.ENVIRONMENTAL_HDR
            instantPlacementEnabled = true
        }
    }

    private fun getPredictiveSmoothedPose(rawPose: Pose): ARPose {
        val currentTime = System.currentTimeMillis()
        val newRaw = ARPose(
            tx = rawPose.tx(), ty = rawPose.ty(), tz = rawPose.tz(),
            qx = rawPose.qx(), qy = rawPose.qy(), qz = rawPose.qz(), qw = rawPose.qw()
        )

        val prevRaw = lastRawPose
        val prevSmoothed = smoothedPose 

        if (prevRaw == null || prevSmoothed == null) {
            smoothedPose = newRaw
            lastRawPose = newRaw
            lastPoseTimestamp = currentTime
            return newRaw
        }

        val dt = (currentTime - lastPoseTimestamp) / 1000f 
        lastPoseTimestamp = currentTime
        lastRawPose = newRaw

        if (dt > 0.001f && dt < 0.5f) { 
            val vx = (newRaw.tx - prevRaw.tx) / dt
            val vy = (newRaw.ty - prevRaw.ty) / dt
            val vz = (newRaw.tz - prevRaw.tz) / dt

            val alphaV = 0.3f
            currentVelocity[0] = currentVelocity[0] * (1 - alphaV) + vx * alphaV
            currentVelocity[1] = currentVelocity[1] * (1 - alphaV) + vy * alphaV
            currentVelocity[2] = currentVelocity[2] * (1 - alphaV) + vz * alphaV
        }
        
        val predictedTx = prevSmoothed.tx + currentVelocity[0] * dt
        val predictedTy = prevSmoothed.ty + currentVelocity[1] * dt
        val predictedTz = prevSmoothed.tz + currentVelocity[2] * dt

        val optimalSmoothed = ARPose(
            tx = predictedTx + alphaTrans * (newRaw.tx - predictedTx),
            ty = predictedTy + alphaTrans * (newRaw.ty - predictedTy),
            tz = predictedTz + alphaTrans * (newRaw.tz - predictedTz),
            qx = prevSmoothed.qx + alphaRot * (newRaw.qx - prevSmoothed.qx),
            qy = prevSmoothed.qy + alphaRot * (newRaw.qy - prevSmoothed.qy),
            qz = prevSmoothed.qz + alphaRot * (newRaw.qz - prevSmoothed.qz),
            qw = prevSmoothed.qw + alphaRot * (newRaw.qw - prevSmoothed.qw)
        )

        smoothedPose = optimalSmoothed
        return optimalSmoothed
    }

    private fun shouldProcessFrame(currentPose: ARPose?): Boolean {
        if (currentPose == null) return false
        val currentTime = System.currentTimeMillis()

        // 5. Stabilize inference FPS (~5 FPS) -> 200ms delay
        val dynamicTimeLimit = 200L
        val dynamicDistanceLimit = if (emptyFramesCounter > 3) 0.0 else DISTANCE_THRESHOLD_METERS

        if (currentTime - lastInferenceTime > dynamicTimeLimit) return true

        val lastPose = lastInferredPose ?: return true
        val distanceMoved = sqrt(
            (currentPose.tx - lastPose.tx).pow(2) +
            (currentPose.ty - lastPose.ty).pow(2) +
            (currentPose.tz - lastPose.tz).pow(2)
        )

        if (distanceMoved < 0.005 && emptyFramesCounter > 0) {
            return false
        }

        return distanceMoved >= dynamicDistanceLimit
    }

    private fun processARFrame(frame: com.google.ar.core.Frame, capturedPose: ARPose?) {
        if (!isInferencing.compareAndSet(false, true)) {
            return
        }

        try {
            val image = frame.acquireCameraImage()

            try {
                if (image.format != android.graphics.ImageFormat.YUV_420_888) {
                    Log.w(TAG, "Unsupported image format: ${image.format}. Skipping frame.")
                    return
                }

                // DIAG 1 — Frame intake confirmation
                // Filter: adb logcat -s CAM_DIAG
                val imageWidth = image.width
                val imageHeight = image.height
                Log.d("CAM_DIAG", "Frame received: ${imageWidth}x${imageHeight} format=YUV_420_888")

                val nv21 = ByteArray(imageWidth * imageHeight * 3 / 2)
                
                val yPlane = image.planes[0]
                val yBuffer = yPlane.buffer
                val yRowStride = yPlane.rowStride
                var pos = 0
                
                for (row in 0 until imageHeight) {
                    yBuffer.position(row * yRowStride)
                    yBuffer.get(nv21, pos, imageWidth)
                    pos += imageWidth
                }

                val uPlane = image.planes[1]
                val vPlane = image.planes[2]
                val uBuffer = uPlane.buffer
                val vBuffer = vPlane.buffer
                val uvWidth = imageWidth / 2
                val uvHeight = imageHeight / 2
                val uRowStride = uPlane.rowStride
                val uPixelStride = uPlane.pixelStride
                val vRowStride = vPlane.rowStride
                val vPixelStride = vPlane.pixelStride

                val uRowData = ByteArray(uRowStride)
                val vRowData = ByteArray(vRowStride)

                for (row in 0 until uvHeight) {
                    uBuffer.position(row * uRowStride)
                    uBuffer.get(uRowData, 0, minOf(uRowStride, uBuffer.remaining()))
                    
                    vBuffer.position(row * vRowStride)
                    vBuffer.get(vRowData, 0, minOf(vRowStride, vBuffer.remaining()))

                    for (col in 0 until uvWidth) {
                        nv21[pos++] = vRowData[col * vPixelStride] // V
                        nv21[pos++] = uRowData[col * uPixelStride] // U
                    }
                }

                // DIAG 2 — NV21 Y-plane sanity check
                // Samples the center Y luma byte. If 0 → black image. If 255 → overexposed/white.
                // Expected range: 80–200 for a normal indoor scene.
                val centerYOffset = (imageHeight / 2) * imageWidth + (imageWidth / 2)
                val centerY = nv21[centerYOffset].toInt() and 0xFF
                Log.d("CAM_DIAG", "NV21 center-Y luma=$centerY (expected 80-200 for normal scene)")
                if (centerY < 5)  Log.e("CAM_DIAG", "BLACK IMAGE DETECTED — NV21 conversion or camera feed broken")
                if (centerY > 250) Log.w("CAM_DIAG", "OVEREXPOSED IMAGE — may cause low confidence detections")

                lastInferenceTime = System.currentTimeMillis()
                lastInferredPose = capturedPose

                mlScope.launch {
                    try {
                        // 🔴 Step 2: Auto reset after 500ms
                        val result = withTimeoutOrNull(500L) {
                            val yuvMat = org.opencv.core.Mat(imageHeight + imageHeight / 2, imageWidth, org.opencv.core.CvType.CV_8UC1)
                            yuvMat.put(0, 0, nv21)
                            
                            val rgbMat = org.opencv.core.Mat()
                            org.opencv.imgproc.Imgproc.cvtColor(yuvMat, rgbMat, org.opencv.imgproc.Imgproc.COLOR_YUV2RGBA_NV21)

                            val rotatedMat = org.opencv.core.Mat()
                            org.opencv.core.Core.rotate(rgbMat, rotatedMat, org.opencv.core.Core.ROTATE_90_CLOCKWISE)

                            if (reusableBitmap == null || reusableBitmap!!.width != rotatedMat.cols() || reusableBitmap!!.height != rotatedMat.rows()) {
                                reusableBitmap = Bitmap.createBitmap(rotatedMat.cols(), rotatedMat.rows(), Bitmap.Config.ARGB_8888)
                            }
                            
                            org.opencv.android.Utils.matToBitmap(rotatedMat, reusableBitmap!!)

                            // DIAG 3 — Bitmap pixel sanity check
                            // Samples center pixel after conversion. Shows actual RGB values going into model.
                            // Purple/green noise = wrong color space. All zeros = broken Mat.
                            val bmp = reusableBitmap!!
                            val cx = bmp.width / 2
                            val cy = bmp.height / 2
                            val centerPixel = bmp.getPixel(cx, cy)
                            val r = (centerPixel shr 16) and 0xFF
                            val g = (centerPixel shr 8) and 0xFF
                            val b = centerPixel and 0xFF
                            Log.d("CAM_DIAG", "Bitmap center RGB=($r,$g,$b) size=${bmp.width}x${bmp.height}")
                            if (r == 0 && g == 0 && b == 0) Log.e("CAM_DIAG", "CENTER PIXEL IS BLACK — bitmap conversion failed or pure black scene")
                            if (r > 200 && g < 50 && b > 200) Log.e("CAM_DIAG", "PURPLE TINT DETECTED — COLOR_YUV2RGBA_NV21 color channel order mismatch")

                            yuvMat.release()
                            rgbMat.release()
                            rotatedMat.release()

                            runMLInference(reusableBitmap!!, capturedPose)
                            true
                        }
                        if (result == null) {
                            Log.w(TAG, "TIMEOUT: Pipeline hit 500ms lock reset! Clearing isInferencing force and performing full reset.")
                            // 15. Watchdog timeout + full reset
                            consecutiveWatchdogs++
                            objectTracker.clear()
                            emptyFramesCounter = 0
                            lastValidDetections = emptyList()
                            navigationEngine.triggerWatchdogReset(consecutiveWatchdogs)
                        } else {
                            consecutiveWatchdogs = 0
                        }

                    } catch (e: Exception) {
                        Log.e(TAG, "Pipeline conversion/execution crashed: ${e.message}")
                    } finally {
                        // 🔴 1. Backpressure Control: Guaranteed strict release
                        isInferencing.set(false)
                    }
                }
            } finally {
                image.close() // 🔴 15. PERFORMANCE SAFETY: ALWAYS CLOSE IMAGEPROXY
            }



        } catch (e: NotYetAvailableException) {
            Log.w(TAG, "Frame threw NotYetAvailableException. Camera buffer not full yet.")
            isInferencing.set(false)
        } catch (e: Throwable) { // Catch-all for Error/Exception
            Log.e(TAG, "Fatal processARFrame exception: ${e.message}")
            isInferencing.set(false)
        }
    }

    private suspend fun runMLInference(bitmap: Bitmap, syncPose: ARPose?) {
        try {
            if (currentState != ARSessionState.RUNNING) return

            val rawDetections = objectDetector.detectObjects(bitmap)
            val currentTime = System.currentTimeMillis()
            
            // 2. Add temporal memory (reuse last detections for 1 second)
            // 3. Prevent empty detections from triggering "Path clear"
            val activeDetections = if (rawDetections.isEmpty()) {
                if (currentTime - lastValidDetectionsTime < 1000L) {
                    lastValidDetections
                } else {
                    emptyList()
                }
            } else {
                lastValidDetections = rawDetections
                lastValidDetectionsTime = currentTime
                rawDetections
            }
            
            if (activeDetections.isEmpty()) {
                emptyFramesCounter++
            } else {
                emptyFramesCounter = 0
            }
            
            // 🔴 3. Zero-Detection Failsafe
            if (emptyFramesCounter >= 3) {
                // Trigger aggressive scan mode downstream
                withContext(Dispatchers.Main) {
                    Log.d(TAG, "DEBUG: UI Update Dispatched (Zero Detections)")
                    onDetectionsListener?.invoke(emptyList())
                    navigationEngine.processDetections(emptyList(), syncPose)
                }
                return
            }
            
            val trackedDetections = objectTracker.processFrameDetections(activeDetections)
            val enrichedDetections = enrichWithDepth(trackedDetections)
            
            // 🔴 4. Ensure UI always updates & 5. Continuous logging
            withContext(Dispatchers.Main) {
                Log.d(TAG, "DEBUG: UI Update Dispatched (${enrichedDetections.size} targets routing to Decision Engine)")
                onDetectionsListener?.invoke(enrichedDetections)
                navigationEngine.processDetections(enrichedDetections, syncPose)
            }
            
        } catch (e: Exception) {
            Log.e(TAG, "ML inference explicitly crashed: ${e.message}")
        }
    }

    private fun enrichWithDepth(detections: List<DetectedObject>): List<DetectedObject> {
        val session = arSession ?: return detections
        return detections.map { detection ->
            val estimatedDistance = if (session.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) {
                -1f 
            } else {
                val boxHeight = detection.boundingBox.height()
                if (boxHeight > 0) (1.5f / boxHeight).coerceIn(0.3f, 10f) else -1f
            }
            detection.copy(distance = estimatedDistance)
        }
    }

    fun resume() {
        if (currentState == ARSessionState.RUNNING || currentState == ARSessionState.DESTROYED) return

        // NOTE: arSession may still be null here — ARCore session creation is async (onArSessionCreated).
        // The state MUST be set to RUNNING so onFrame's gate passes when frames start arriving.
        // arSession?.resume() is null-safe and will be a no-op until the session is bound.
        // The real ARCore session.resume() call will be re-attempted on the next resume() via onArSessionCreated.
        val wasPaused = currentState == ARSessionState.PAUSED
        try {
            arSession?.resume()  // null-safe: no-op if session not yet created
            currentState = ARSessionState.RUNNING
            Log.d(TAG, "STATE: ARSession resumed → RUNNING (arSession=${if (arSession != null) "bound" else "pending—will resume on creation"})")
            if (wasPaused) {
                navigationEngine.clearDecisionSafeMode()
            }
        } catch (e: Exception) {
            // Still mark RUNNING so frames are processed — log for visibility
            currentState = ARSessionState.RUNNING
            Log.e(TAG, "resume() caught exception but marking RUNNING: ${e.message}")
        }
    }

    fun pause() {
        if (currentState == ARSessionState.PAUSED || currentState == ARSessionState.DESTROYED) return 
        if (arSession == null) return

        try {
            arSession?.pause()
            currentState = ARSessionState.PAUSED
            // INVARIANT 9: Reset watchdog escalation on controlled pause — new resume is a clean lifecycle
            consecutiveWatchdogs = 0
        } catch (e: Exception) {
            Log.e(TAG, "Failed to pause AR session: ${e.message}")
        }
    }

    fun destroy() {
        if (currentState == ARSessionState.DESTROYED) return
        try {
            mlScope.cancel()
            currentState = ARSessionState.DESTROYED
            // INVARIANT 13: Explicit null-out to release large native bitmap allocation and stale detection refs
            reusableBitmap = null
            lastValidDetections = emptyList()
            lastInferredPose = null
            smoothedPose = null
        } catch (e: Exception) {}
    }

    private var lastFrameTime = System.nanoTime()

    private fun logPerformanceMetrics() {
        val currentTime = System.nanoTime()
        val frameTime = (currentTime - lastFrameTime) / 1_000_000 
        lastFrameTime = currentTime

        val estFps = 1000f / frameTime.coerceAtLeast(1)
        when {
            estFps < 22 -> mlFallbackTriggerMs = 800L 
            estFps > 28 -> mlFallbackTriggerMs = 300L 
        }
    }

    private inner class TemporalObjectTracker {
        private var trackCache = mutableListOf<DetectedObject>()
        private var idCounter = 0
        private val MAX_CENTROID_DRIFT = 0.15f 

        fun clear() {
            trackCache.clear()
            idCounter = 0
        }

        fun processFrameDetections(newDetections: List<DetectedObject>): List<DetectedObject> {
            val smoothedDetections = mutableListOf<DetectedObject>()
            val unassignedCache = trackCache.toMutableList()

            for (newDet in newDetections) {
                var bestMatch: DetectedObject? = null
                var minDiff = Float.MAX_VALUE

                val newCx = newDet.boundingBox.centerX()
                val newCy = newDet.boundingBox.centerY()

                val iterator = unassignedCache.iterator()
                while (iterator.hasNext()) {
                    val cachedDet = iterator.next()
                    if (cachedDet.label == newDet.label) {
                        val cCx = cachedDet.boundingBox.centerX()
                        val cCy = cachedDet.boundingBox.centerY()
                        val diff = sqrt((newCx - cCx).pow(2) + (newCy - cCy).pow(2))

                        if (diff < MAX_CENTROID_DRIFT && diff < minDiff) {
                            minDiff = diff
                            bestMatch = cachedDet
                        }
                    }
                }

                if (bestMatch != null) {
                    unassignedCache.remove(bestMatch)
                    val alphaBox = 0.2f 
                    val sLeft = bestMatch.boundingBox.left + alphaBox * (newDet.boundingBox.left - bestMatch.boundingBox.left)
                    val sTop = bestMatch.boundingBox.top + alphaBox * (newDet.boundingBox.top - bestMatch.boundingBox.top)
                    val sRight = bestMatch.boundingBox.right + alphaBox * (newDet.boundingBox.right - bestMatch.boundingBox.right)
                    val sBottom = bestMatch.boundingBox.bottom + alphaBox * (newDet.boundingBox.bottom - bestMatch.boundingBox.bottom)

                    val sConf = bestMatch.confidence + 0.1f * (newDet.confidence - bestMatch.confidence)

                    smoothedDetections.add(
                        newDet.copy(
                            id = bestMatch.id, 
                            boundingBox = RectF(sLeft, sTop, sRight, sBottom),
                            confidence = sConf
                        )
                    )
                } else {
                    smoothedDetections.add(newDet.copy(id = ++idCounter))
                }
            }

            trackCache = smoothedDetections
            return smoothedDetections
        }
    }
}
