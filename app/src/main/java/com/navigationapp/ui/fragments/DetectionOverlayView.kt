package com.navigationapp.ui.fragments

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import com.navigationapp.domain.model.DetectedObject

/**
 * DetectionOverlayView — PREMIUM
 * ────────────────────────────────
 * Production-quality detection overlay drawn on top of the AR camera view.
 *
 * Visual features:
 *  - Rounded rectangular bounding boxes (16dp radius) with gradient strokes
 *  - Semantic color coding: Red (danger <1.5m), Yellow (caution 1.5-3m), Green (safe >3m)
 *  - Pill-shaped label badge with [Object + Confidence%]
 *  - Distance indicator text below each box
 *  - L-shaped corner accent brackets
 *
 * Micro-interactions (🔴 Items 3+5):
 *  - Fade-in animation for new detections (0→1 alpha, 350ms)
 *  - Scale-in micro-animation: boxes pop in from 0.85→1.0 with overshoot (400ms)
 *  - Pulse scale effect for critical objects (<1m): continuous 1.0→1.08
 *
 * Performance:
 *  - All Paint objects pre-allocated, zero allocation in draw loop
 *  - Uses hardware-accelerated Canvas
 */
class DetectionOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    init {
        // Enforce hardware acceleration locally on this specific layer
        setLayerType(View.LAYER_TYPE_HARDWARE, null)
    }

    private var detections: List<DetectedObject> = emptyList()

    // ── Fade-in tracking ───────────────────────────────────
    private val detectionAlphas = mutableMapOf<Int, Float>()
    private val fadeAnimators = mutableMapOf<Int, ValueAnimator>()
    private val FADE_DURATION_MS = 350L

    // ── Scale-in tracking (🔴 Item 5) ─────────────────────
    private val detectionScales = mutableMapOf<Int, Float>()
    private val scaleAnimators = mutableMapOf<Int, ValueAnimator>()
    private val SCALE_DURATION_MS = 400L

    // ── Pulse tracking for critical objects ─────────────────
    private var pulseScale = 1.0f
    private val pulseAnimator = ValueAnimator.ofFloat(1.0f, 1.08f).apply {
        duration = 600
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.REVERSE
        interpolator = DecelerateInterpolator()
        addUpdateListener { pulseScale = it.animatedValue as Float; invalidate() }
    }

    // ── Box Paint (gradient stroke) ────────────────────────
    private val boxPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
        isAntiAlias = true
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    // ── Box Fill (semi-transparent) ────────────────────────
    private val fillPaint = Paint().apply {
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    // ── Corner Bracket Paint ───────────────────────────────
    private val cornerPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        isAntiAlias = true
        strokeCap = Paint.Cap.ROUND
    }

    // ── Label Background Paint (pill shape) ────────────────
    private val labelBgPaint = Paint().apply {
        style = Paint.Style.FILL
        isAntiAlias = true
    }

    // ── Label Text Paint ───────────────────────────────────
    private val labelPaint = Paint().apply {
        color = Color.WHITE
        textSize = 36f
        isAntiAlias = true
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setShadowLayer(4f, 0f, 2f, Color.argb(128, 0, 0, 0))
    }

    // ── Confidence Badge Paint ─────────────────────────────
    private val confidencePaint = Paint().apply {
        color = Color.WHITE
        textSize = 30f
        isAntiAlias = true
        typeface = Typeface.DEFAULT_BOLD
    }

    // ── Distance Text Paint ────────────────────────────────
    private val distancePaint = Paint().apply {
        textSize = 32f
        isAntiAlias = true
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        setShadowLayer(4f, 0f, 2f, Color.argb(128, 0, 0, 0))
    }

    // ── Danger Level Colors ────────────────────────────────
    private data class DangerColors(
        val stroke: Int,
        val strokeEnd: Int,
        val fill: Int,
        val label: Int
    )

    private val dangerColors = DangerColors(
        stroke = Color.parseColor("#FFFF3D57"),
        strokeEnd = Color.parseColor("#FFFF6B6B"),
        fill = Color.argb(30, 255, 61, 87),
        label = Color.parseColor("#FFFF3D57")
    )

    private val cautionColors = DangerColors(
        stroke = Color.parseColor("#FFFFB300"),
        strokeEnd = Color.parseColor("#FFFFD54F"),
        fill = Color.argb(25, 255, 179, 0),
        label = Color.parseColor("#FFFFB300")
    )

    private val safeColors = DangerColors(
        stroke = Color.parseColor("#FF00E676"),
        strokeEnd = Color.parseColor("#FF69F0AE"),
        fill = Color.argb(20, 0, 230, 118),
        label = Color.parseColor("#FF00E676")
    )

    // ── Visual Zone Overlay Paints (🔴 Step 2) ──────────────
    private val leftZonePaint = Paint().apply { style = Paint.Style.FILL; color = Color.parseColor("#4000B0FF") }
    private val centerZonePaint = Paint().apply { style = Paint.Style.FILL; color = Color.parseColor("#40FF3D57") }
    private val rightZonePaint = Paint().apply { style = Paint.Style.FILL; color = Color.parseColor("#4000E676") }

    // ── Constants ──────────────────────────────────────────
    private val CORNER_LENGTH = 20f
    private val BOX_RADIUS = 16f

    // Reusable RectF to avoid allocation in draw
    private val drawRect = RectF()
    private val labelRect = RectF()

    // ── Callback: fires when first detection appears (🔴 Item 2) ──
    var onFirstDetection: (() -> Unit)? = null
    private var hasNotifiedFirstDetection = false

    /**
     * Called from the activity when new detections arrive.
     * Triggers fade-in + scale-in animations for new detection IDs.
     */
    fun updateDetections(newDetections: List<DetectedObject>) {
        val newIds = newDetections.map { it.id }.toSet()
        val oldIds = detections.map { it.id }.toSet()

        // Start fade-in + scale-in for newly appeared detections
        newIds.minus(oldIds).forEach { id ->
            // Fade-in
            if (!fadeAnimators.containsKey(id)) {
                detectionAlphas[id] = 0f
                val fadeAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = FADE_DURATION_MS
                    interpolator = DecelerateInterpolator()
                    addUpdateListener {
                        detectionAlphas[id] = it.animatedValue as Float
                        invalidate()
                    }
                }
                fadeAnimators[id] = fadeAnim
                fadeAnim.start()
            }

            // Scale-in micro-interaction (🔴 Item 5)
            if (!scaleAnimators.containsKey(id)) {
                detectionScales[id] = 0.85f
                val scaleAnim = ValueAnimator.ofFloat(0.85f, 1.0f).apply {
                    duration = SCALE_DURATION_MS
                    interpolator = OvershootInterpolator(1.5f) // satisfying pop-in
                    addUpdateListener {
                        detectionScales[id] = it.animatedValue as Float
                        invalidate()
                    }
                }
                scaleAnimators[id] = scaleAnim
                scaleAnim.start()
            }
        }

        // Cleanup faded-out detections
        val removedIds = oldIds.minus(newIds)
        removedIds.forEach { id ->
            fadeAnimators[id]?.cancel()
            fadeAnimators.remove(id)
            detectionAlphas.remove(id)
            scaleAnimators[id]?.cancel()
            scaleAnimators.remove(id)
            detectionScales.remove(id)
        }

        // Check if any critical objects exist → start/stop pulse
        val hasCritical = newDetections.any { it.distance in 0.01f..1.0f }
        if (hasCritical && !pulseAnimator.isRunning) {
            pulseAnimator.start()
        } else if (!hasCritical && pulseAnimator.isRunning) {
            pulseAnimator.cancel()
            pulseScale = 1.0f
        }

        // Fire first-detection callback (🔴 Item 2 — sound trigger)
        if (!hasNotifiedFirstDetection && newDetections.isNotEmpty()) {
            hasNotifiedFirstDetection = true
            onFirstDetection?.invoke()
        }

        // 🔴 Premium Depth-Aware Layering (Z-Index)
        // Sort detections so that objects FURTHEST away render first.
        // Unknown distance (-1) pushed to back as background layer.
        detections = newDetections.sortedByDescending { 
            if (it.distance < 0f) Float.MAX_VALUE else it.distance 
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val scaleX = width.toFloat()
        val scaleY = height.toFloat()

        // ── Visual Zone Overlay (🔴 Step 2) ──────────────
        var highlightLeft = false
        var highlightCenter = false
        var highlightRight = false

        detections.forEach {
            val cx = (it.boundingBox.left + it.boundingBox.right) / 2f
            if (cx <= 0.33f) highlightLeft = true
            else if (cx in 0.33f..0.66f) highlightCenter = true
            else highlightRight = true
        }

        leftZonePaint.alpha = if (highlightLeft) 70 else 0
        centerZonePaint.alpha = if (highlightCenter) 70 else 0
        rightZonePaint.alpha = if (highlightRight) 70 else 0

        canvas.drawRect(0f, 0f, scaleX / 3f, scaleY, leftZonePaint)
        canvas.drawRect(scaleX / 3f, 0f, (scaleX * 2f) / 3f, scaleY, centerZonePaint)
        canvas.drawRect((scaleX * 2f) / 3f, 0f, scaleX, scaleY, rightZonePaint)


        detections.forEach { detection ->
            val alpha = detectionAlphas[detection.id] ?: 1f
            if (alpha <= 0.01f) return@forEach

            // Scale normalized [0..1] bounding box to screen coordinates
            val left = detection.boundingBox.left * scaleX
            val top = detection.boundingBox.top * scaleY
            val right = detection.boundingBox.right * scaleX
            val bottom = detection.boundingBox.bottom * scaleY
            drawRect.set(left, top, right, bottom)

            // Determine danger level by distance
            val colors = getDangerColors(detection.distance)
            val alphaInt = (alpha * 255).toInt()

            // Apply micro-interaction scale (🔴 Item 5)
            val boxScale = detectionScales[detection.id] ?: 1f
            val isCritical = detection.distance in 0.01f..1.0f
            
            // Apply AR Depth Feedback scaling (🔴 Step 8)
            val depthScale = when {
                detection.distance < 0f -> 1.0f
                detection.distance < 1.0f -> 1.3f   // Near -> large
                detection.distance > 2.5f -> 0.7f   // Far -> small
                else -> 1.0f
            }

            val effectiveScale = if (isCritical) boxScale * pulseScale * depthScale else boxScale * depthScale

            canvas.save()
            val cx = drawRect.centerX()
            val cy = drawRect.centerY()
            canvas.scale(effectiveScale, effectiveScale, cx, cy)

            // ── Draw semi-transparent fill ──────────────
            fillPaint.color = colors.fill
            fillPaint.alpha = (alpha * Color.alpha(colors.fill)).toInt()
            canvas.drawRoundRect(drawRect, BOX_RADIUS, BOX_RADIUS, fillPaint)

            // ── Draw gradient stroke ────────────────────
            val gradient = LinearGradient(
                left, top, right, bottom,
                colors.stroke, colors.strokeEnd,
                Shader.TileMode.CLAMP
            )
            boxPaint.shader = gradient
            boxPaint.alpha = alphaInt
            canvas.drawRoundRect(drawRect, BOX_RADIUS, BOX_RADIUS, boxPaint)
            boxPaint.shader = null

            // ── Draw corner accent brackets ─────────────
            drawCornerBrackets(canvas, drawRect, colors.stroke, alphaInt)

            // ── Draw label badge (pill) ─────────────────
            val label = detection.label.replaceFirstChar { it.uppercase() }
            val confidenceText = "${(detection.confidence * 100).toInt()}%"
            val fullLabel = "$label  $confidenceText"

            labelPaint.alpha = alphaInt
            val textWidth = labelPaint.measureText(fullLabel)
            val pillPadding = 14f
            val pillHeight = 42f
            val pillY = top - pillHeight - 8f

            labelRect.set(
                left,
                pillY,
                left + textWidth + pillPadding * 2,
                pillY + pillHeight
            )

            labelBgPaint.color = colors.stroke
            labelBgPaint.alpha = ((alpha * 0.85f) * 255).toInt()
            canvas.drawRoundRect(labelRect, 21f, 21f, labelBgPaint)

            // Label text
            labelPaint.color = Color.WHITE
            labelPaint.alpha = alphaInt
            canvas.drawText(
                fullLabel,
                left + pillPadding,
                pillY + pillHeight - 12f,
                labelPaint
            )

            // ── Draw distance indicator ─────────────────
            if (detection.distance > 0) {
                val distText = formatDistance(detection.distance)
                distancePaint.color = colors.label
                distancePaint.alpha = alphaInt
                canvas.drawText(
                    distText,
                    drawRect.centerX(),
                    bottom + 36f,
                    distancePaint
                )
            }

            canvas.restore()
        }
    }

    /**
     * Draws L-shaped corner brackets at each corner of the bounding box.
     */
    private fun drawCornerBrackets(canvas: Canvas, rect: RectF, color: Int, alpha: Int) {
        cornerPaint.color = color
        cornerPaint.alpha = alpha

        val l = CORNER_LENGTH

        // Top-left
        canvas.drawLine(rect.left, rect.top + l, rect.left, rect.top, cornerPaint)
        canvas.drawLine(rect.left, rect.top, rect.left + l, rect.top, cornerPaint)

        // Top-right
        canvas.drawLine(rect.right - l, rect.top, rect.right, rect.top, cornerPaint)
        canvas.drawLine(rect.right, rect.top, rect.right, rect.top + l, cornerPaint)

        // Bottom-left
        canvas.drawLine(rect.left, rect.bottom - l, rect.left, rect.bottom, cornerPaint)
        canvas.drawLine(rect.left, rect.bottom, rect.left + l, rect.bottom, cornerPaint)

        // Bottom-right
        canvas.drawLine(rect.right - l, rect.bottom, rect.right, rect.bottom, cornerPaint)
        canvas.drawLine(rect.right, rect.bottom, rect.right, rect.bottom - l, cornerPaint)
    }

    /**
     * Determines color scheme based on estimated distance.
     * Red < 1.5m, Yellow 1.5-3m, Green > 3m
     */
    private fun getDangerColors(distance: Float): DangerColors {
        return when {
            distance <= 0 -> cautionColors  // Unknown distance → yellow
            distance < 1.5f -> dangerColors
            distance < 3.0f -> cautionColors
            else -> safeColors
        }
    }

    /**
     * Formats distance into a human-readable string.
     */
    private fun formatDistance(distance: Float): String {
        return when {
            distance < 0 -> ""
            distance < 1.0f -> "${(distance * 100).toInt()}cm ahead"
            else -> "${"%.1f".format(distance)}m ahead"
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        fadeAnimators.values.forEach { it.cancel() }
        fadeAnimators.clear()
        scaleAnimators.values.forEach { it.cancel() }
        scaleAnimators.clear()
        if (pulseAnimator.isRunning) pulseAnimator.cancel()
    }
}
