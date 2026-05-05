package com.navigationapp.feedback

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log

/**
 * HapticFeedbackManager
 * ──────────────────────
 * Provides rich, semantically meaningful vibration patterns
 * for navigation events. Each event type has a distinct pattern
 * so users can distinguish them without audio.
 *
 * Haptic vocabulary:
 *  ─────────────────────────────────────────────────────────
 *  pulseSoft()          → Single gentle tick  (normal guidance)
 *  pulseWarning()       → Double pulse        (obstacle nearby)
 *  pulseCritical()      → Long + short burst  (imminent collision)
 *  pulseObstacleWarn()  → Rapid triple        (immediate stop)
 *  pulseCheckpoint()    → Two medium pulses   (waypoint reached)
 *  pulseArrival()       → Rising pattern      (destination reached)
 *  pulseStart()         → Single medium       (navigation started)
 *  ─────────────────────────────────────────────────────────
 *
 * Uses VibrationEffect API (API 26+).
 * Degrades gracefully on older devices.
 */
class HapticFeedbackManager(private val context: Context) {

    companion object {
        private const val TAG = "HapticFeedbackManager"

        // Amplitude constants [0..255]
        private const val AMP_SOFT     = 60
        private const val AMP_MEDIUM   = 120
        private const val AMP_STRONG   = 200
        private const val AMP_MAX      = 255
    }

    private val vibrator: Vibrator by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vm.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
    }

    private val isHapticEnabled: Boolean
        get() = context.getSharedPreferences("nav_prefs", Context.MODE_PRIVATE)
            .getBoolean("haptic_enabled", true)

    // ── Public Pulse API ─────────────────────────────────────

    /** Single gentle tick — normal navigation feedback */
    fun pulseSoft() = vibrate(
        timings    = longArrayOf(0, 80),
        amplitudes = intArrayOf(0, AMP_SOFT)
    )

    /** Double medium pulse — warning: obstacle in range */
    fun pulseWarning() = vibrate(
        timings    = longArrayOf(0, 120, 80, 120),
        amplitudes = intArrayOf(0, AMP_MEDIUM, 0, AMP_MEDIUM)
    )

    /** Long burst + short — critical: imminent collision */
    fun pulseCritical() = vibrate(
        timings    = longArrayOf(0, 400, 100, 200, 100, 200),
        amplitudes = intArrayOf(0, AMP_MAX, 0, AMP_MAX, 0, AMP_MAX)
    )

    /** Rapid triple tap — obstacle stop warning */
    fun pulseObstacleWarning() = vibrate(
        timings    = longArrayOf(0, 100, 60, 100, 60, 100),
        amplitudes = intArrayOf(0, AMP_STRONG, 0, AMP_STRONG, 0, AMP_STRONG)
    )

    /** Two medium pulses — waypoint checkpoint reached */
    fun pulseCheckpoint() = vibrate(
        timings    = longArrayOf(0, 150, 100, 150),
        amplitudes = intArrayOf(0, AMP_MEDIUM, 0, AMP_MEDIUM)
    )

    /**
     * Rising crescendo pattern — destination arrived!
     * Feels celebratory and distinct from all other patterns.
     */
    fun pulseArrival() = vibrate(
        timings    = longArrayOf(0, 80, 50, 120, 50, 200, 50, 300),
        amplitudes = intArrayOf(0, AMP_SOFT, 0, AMP_MEDIUM, 0, AMP_STRONG, 0, AMP_MAX)
    )

    /** Single medium pulse — navigation session started */
    fun pulseStart() = vibrate(
        timings    = longArrayOf(0, 200),
        amplitudes = intArrayOf(0, AMP_MEDIUM)
    )

    /**
     * Left turn indicator: short-SHORT-long on left side.
     * Pattern inspired by directional buzzer feedback.
     */
    fun pulseTurnLeft() = vibrate(
        timings    = longArrayOf(0, 60, 40, 60, 40, 180),
        amplitudes = intArrayOf(0, AMP_MEDIUM, 0, AMP_MEDIUM, 0, AMP_STRONG)
    )

    /** Right turn indicator: long-short-SHORT */
    fun pulseTurnRight() = vibrate(
        timings    = longArrayOf(0, 180, 40, 60, 40, 60),
        amplitudes = intArrayOf(0, AMP_STRONG, 0, AMP_MEDIUM, 0, AMP_MEDIUM)
    )

    // ── Core Vibrate Helper ──────────────────────────────────

    private fun vibrate(timings: LongArray, amplitudes: IntArray) {
        if (!isHapticEnabled) return
        if (!vibrator.hasVibrator()) {
            Log.w(TAG, "Device has no vibrator.")
            return
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (vibrator.hasAmplitudeControl()) {
                    // Rich haptics with amplitude control (most flagship phones)
                    vibrator.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1))
                } else {
                    // Amplitude not supported — use ON/OFF pattern only
                    vibrator.vibrate(VibrationEffect.createWaveform(timings, -1))
                }
            } else {
                // Legacy API (should not reach here given minSdk 26, kept for safety)
                @Suppress("DEPRECATION")
                vibrator.vibrate(timings, -1)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Vibration failed: ${e.message}")
        }
    }

    /** Cancel any ongoing vibration pattern */
    fun cancel() {
        vibrator.cancel()
    }
}
