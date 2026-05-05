package com.navigationapp.viewmodel

import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.navigationapp.domain.model.DetectedObject
import com.navigationapp.domain.model.Direction
import com.navigationapp.domain.model.NavigationState
import kotlinx.coroutines.launch

/**
 * ARNavigationViewModel
 * ──────────────────────
 * Central state holder for the AR navigation screen.
 *
 * STATE FLOW (fixed):
 *  1. App starts → isLoading = true
 *  2. AR session ready OR timeout (3s) → setReady() → isLoading = false
 *  3. Detections arrive → update UI normally
 *
 * Loading is NO LONGER coupled to detections.
 * The app will ALWAYS exit loading within 3 seconds.
 */
class ARNavigationViewModel : ViewModel() {

    companion object {
        private const val TAG = "ARNavViewModel"
    }

    // ── Detected Objects ─────────────────────────────────────
    private val _detectedObjects = MutableLiveData<List<DetectedObject>>(emptyList())
    val detectedObjects: LiveData<List<DetectedObject>> = _detectedObjects

    // ── Navigation Instructions ───────────────────────────────
    private val _navigationInstruction = MutableLiveData<String>("Initializing...")
    val navigationInstruction: LiveData<String> = _navigationInstruction

    // ── Obstacle Alert ────────────────────────────────────────
    private val _obstacleAlert = MutableLiveData<String?>(null)
    val obstacleAlert: LiveData<String?> = _obstacleAlert

    // ── Arrow Direction & Urgency ────────────────────────────────────────
    private val _arrowDirection = MutableLiveData<Direction>(Direction.FORWARD)
    val arrowDirection: LiveData<Direction> = _arrowDirection

    private val _arrowUrgency = MutableLiveData<com.navigationapp.domain.model.Urgency>(com.navigationapp.domain.model.Urgency.NORMAL)
    val arrowUrgency: LiveData<com.navigationapp.domain.model.Urgency> = _arrowUrgency

    // ── Navigation State ─────────────────────────────────────
    private val _navigationState = MutableLiveData<NavigationState>(NavigationState.INITIALIZING)
    val navigationState: LiveData<NavigationState> = _navigationState

    // ── Confidence Level (0..1 average) ──────────────────────
    private val _confidenceLevel = MutableLiveData<Float>(0f)
    val confidenceLevel: LiveData<Float> = _confidenceLevel

    // ── Direction Guidance Text ──────────────────────────────
    private val _directionGuidance = MutableLiveData<String>("Scanning environment…")
    val directionGuidance: LiveData<String> = _directionGuidance

    // ── Danger Level ────────────────────────────────────────
    enum class DangerLevel { SAFE, CAUTION, DANGER }
    private val _dangerLevel = MutableLiveData<DangerLevel>(DangerLevel.SAFE)
    val dangerLevel: LiveData<DangerLevel> = _dangerLevel

    // ── Loading State ───────────────────────────────────────
    private val _isLoading = MutableLiveData<Boolean>(true)
    val isLoading: LiveData<Boolean> = _isLoading

    // INVARIANT 5/8: ViewModel is a pure state renderer.
    // DecisionEngine lives solely in NavigationEngine to avoid dual-state divergence.
    // No shadow engine instantiated here.

    // ── AR/Camera Ready Flags ────────────────────────────────
    private var isArReady = false
    private var hasExitedLoading = false

    // ──────────────────────────────────────────────────────────
    //  READY SIGNALS (Step 2+4: decouple from detections)
    // ──────────────────────────────────────────────────────────

    /**
     * Called when AR session is confirmed running and first frame received.
     * Triggers the loading→ready transition regardless of detections.
     */
    fun setReady() {
        if (hasExitedLoading) return
        isArReady = true
        hasExitedLoading = true
        _isLoading.postValue(false)
        _navigationInstruction.postValue("Path clear.")
        _directionGuidance.postValue("Point camera to detect objects")
        Log.d(TAG, "STATE: UI READY TRIGGERED — loading dismissed")
    }

    /**
     * Timeout failsafe — called from Activity after 3 seconds.
     * Forces exit from loading even if AR init failed somehow.
     */
    fun forceReady() {
        if (hasExitedLoading) return
        Log.w(TAG, "STATE: TIMEOUT FAILSAFE — forcing ready after timeout")
        setReady()
    }

    // ── Public API called by ARSessionManager ─────────────────

    /**
     * Called every inference frame (~5-10 Hz) with fresh detections.
     * Runs DecisionEngine logic on coroutine to avoid blocking the UI thread.
     */
    fun onDetectionsReceived(detections: List<DetectedObject>) {
        // Update raw detection list for overlay rendering only.
        // Navigation decisions are computed exclusively by NavigationEngine's DecisionEngine
        // and pushed via updateNavigationInstruction() to prevent dual-state divergence.
        viewModelScope.launch {
            _detectedObjects.value = detections

            // Calculate peak confidence for HUD display
            val currentPeakConf = detections.maxOfOrNull { it.confidence } ?: 0f
            val prevConf = _confidenceLevel.value ?: 0f
            _confidenceLevel.value = (prevConf * 0.8f) + (currentPeakConf * 0.2f)

            // Determine danger level from closest object
            val closestDistance = detections
                .filter { it.distance > 0 }
                .minByOrNull { it.distance }
                ?.distance

            _dangerLevel.value = when {
                closestDistance == null -> DangerLevel.SAFE
                closestDistance < 1.0f  -> DangerLevel.DANGER
                closestDistance < 3.0f  -> DangerLevel.CAUTION
                else                    -> DangerLevel.SAFE
            }

            // Distance guidance subtitle
            if (closestDistance != null && closestDistance > 0) {
                val distStr = if (closestDistance < 1.0f) {
                    "${(closestDistance * 100).toInt()}cm"
                } else {
                    "${"%.1f".format(closestDistance)}m"
                }
                _directionGuidance.value = "Nearest object $distStr ahead"
            }

            if (!hasExitedLoading) {
                Log.d(TAG, "STATE: First detections received — also triggering ready")
                setReady()
            }
        }
    }

    /**
     * Called by NavigationEngine (via ARSessionManager callback) with the certified instruction.
     * This is the SINGLE source of truth for direction, urgency, and voice state.
     */
    fun updateNavigationInstruction(instruction: com.navigationapp.domain.model.NavigationInstruction) {
        viewModelScope.launch {
            _navigationInstruction.value = instruction.instruction
            _obstacleAlert.value = instruction.obstacleWarning
            _arrowDirection.value = instruction.direction
            _arrowUrgency.value = instruction.urgency

            // Update direction guidance if no distance info was already set
            if (_directionGuidance.value?.startsWith("Nearest") == false) {
                _directionGuidance.value = when {
                    instruction.instruction.contains("Path clear") -> "Path is clear — continue forward"
                    instruction.instruction.startsWith("Scanning")  -> "Scanning environment…"
                    else -> instruction.instruction
                }
            }
        }
    }

    fun setNavigationState(state: NavigationState) {
        _navigationState.value = state
    }

    /**
     * SEALED — DO NOT USE.
     * Writing only the instruction string while leaving direction/urgency/obstacleAlert unchanged
     * creates a guaranteed Voice ≠ Arrow ≠ UI desynchronization (Rule 10).
     * All callers MUST use updateNavigationInstruction(NavigationInstruction) instead.
     */
    @Deprecated(
        message = "Bypasses certified NavigationInstruction write path. Use updateNavigationInstruction().",
        level = DeprecationLevel.ERROR
    )
    fun updateInstruction(instruction: String) {
        Log.e(TAG, "INTEGRITY VIOLATION: updateInstruction(String) called — bypasses certified pipeline. Caller: ${Thread.currentThread().stackTrace[2]}")
        // Intentional no-op. Do NOT write to _navigationInstruction here.
    }

    fun setLoading(loading: Boolean) {
        _isLoading.value = loading
    }
}
