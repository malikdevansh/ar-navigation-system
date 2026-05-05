package com.navigationapp.ui.activities

import android.Manifest
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.AnimationUtils
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.navigationapp.R
import com.navigationapp.ar.ARSessionManager
import com.navigationapp.databinding.ActivityArNavigationBinding
import com.navigationapp.domain.model.Direction
import com.navigationapp.feedback.HapticFeedbackManager
import com.navigationapp.feedback.VoiceGuidanceManager
import com.navigationapp.ml.ObjectDetector
import com.navigationapp.navigation.NavigationEngine
import com.navigationapp.viewmodel.ARNavigationViewModel
import io.github.sceneview.math.Position
import io.github.sceneview.math.Rotation
import io.github.sceneview.node.ViewNode
import kotlinx.coroutines.launch

/**
 * ARNavigationActivity — PREMIUM v2
 * ───────────────────────────────────
 * Production-quality AR navigation screen with:
 *  - Dynamic rotating scanning text (🔴1)
 *  - Sound effects + haptic feedback on detection (🔴2)
 *  - Gradient loader with radial glow + pulse
 *  - AI status chip with pulse animation
 *  - Glassmorphism bottom panel with slide-up entrance
 *  - Animated confidence bar with gradient fill (🔴4)
 *  - Smooth text crossfade on every state change
 */
class ARNavigationActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "ARNavigationActivity"
        private const val CAMERA_PERMISSION_CODE = 101
        private const val TEXT_ROTATE_INTERVAL_MS = 2500L
        private const val TIMEOUT_FAILSAFE_MS = 3000L
    }

    private lateinit var arrowController: ArrowController

    private lateinit var binding: ActivityArNavigationBinding
    private val viewModel: ARNavigationViewModel by viewModels()

    // Core subsystems
    private lateinit var arSessionManager: ARSessionManager
    private lateinit var objectDetector: ObjectDetector
    private lateinit var navigationEngine: NavigationEngine
    private lateinit var voiceGuidance: VoiceGuidanceManager
    private lateinit var hapticFeedback: HapticFeedbackManager

    // Loading overlay views
    private lateinit var loadingOverlay: FrameLayout
    private lateinit var loadingRing: ImageView
    private lateinit var loadingText: TextView
    private lateinit var loaderGlow: View

    // Demo Mode properties
    private var isDemoModeActive = false
    private var lastFrameTimeMs = 0L

    // Animation holders for cleanup
    private var glowPulseAnimator: AnimatorSet? = null
    private var aiChipPulseAnimator: ObjectAnimator? = null

    // 🔴1 — Dynamic rotating text
    private val handler = Handler(Looper.getMainLooper())
    private var scanTextIndex = 0
    private val scanningMessages = arrayOf(
        "Scanning environment…",
        "Analyzing surroundings…",
        "Building spatial map…",
        "Detecting obstacles…",
        "Mapping your path…"
    )
    private var isTextRotating = false

    // 🔴2 — Sound effects
    private var toneGenerator: ToneGenerator? = null

    private var isArReady = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Immersive edge-to-edge
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Initialize tone generator for detection sounds (🔴2)
        try {
            toneGenerator = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 60)
        } catch (e: Exception) {
            Log.w(TAG, "ToneGenerator init failed: ${e.message}")
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "Camera permission missing, requesting.")
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), CAMERA_PERMISSION_CODE)
        } else {
            Log.d(TAG, "Camera permission granted, initializing.")
            setupARUI()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)

        if (requestCode == CAMERA_PERMISSION_CODE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                Log.d(TAG, "Camera permission granted by user.")
                setupARUI()
            } else {
                Log.e(TAG, "Camera permission denied.")
                if (!ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.CAMERA)) {
                    showPermissionSettingsDialog()
                } else {
                    finish()
                }
            }
        }
    }

    private fun showPermissionSettingsDialog() {
        AlertDialog.Builder(this, com.google.android.material.R.style.MaterialAlertDialog_Material3)
            .setTitle("Camera Permission Required")
            .setMessage("AR Navigation requires Camera access to detect obstacles. Please enable it in Settings.")
            .setPositiveButton("Settings") { _, _ ->
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                intent.data = Uri.fromParts("package", packageName, null)
                startActivity(intent)
                finish()
            }
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .setCancelable(false)
            .show()
    }

    /**
     * Initializes the full AR UI with loading state.
     */
    private fun setupARUI() {
        if (isArReady && ::arSessionManager.isInitialized) return
        Log.d("BOOT", "setupARUI: start")

        try {
            binding = ActivityArNavigationBinding.inflate(layoutInflater)
            setContentView(binding.root)
            Log.d("BOOT", "setupARUI: layout inflated")
        } catch (e: Exception) {
            Log.e("BOOT", "FATAL: layout inflate failed", e)
            return
        }

        try {
            loadingOverlay = findViewById(R.id.loadingOverlayInclude)
            loadingRing = findViewById(R.id.ivLoadingRing)
            loadingText = findViewById(R.id.tvLoadingText)
            loaderGlow = findViewById(R.id.viewLoaderGlow)
            showLoadingOverlay()
            startAiChipPulse()
            Log.d("BOOT", "setupARUI: loading overlay ready")
        } catch (e: Exception) {
            Log.e("BOOT", "Loading overlay init failed (non-fatal): ${e.message}")
        }

        try {
            arrowController = ArrowController(this)
            Log.d("BOOT", "setupARUI: ArrowController ready")
        } catch (e: Exception) {
            Log.e("BOOT", "ArrowController init failed (non-fatal): ${e.message}")
        }

        try {
            setupDemoMode()
            Log.d("BOOT", "setupARUI: DemoMode ready")
        } catch (e: Exception) {
            Log.e("BOOT", "DemoMode init failed (non-fatal): ${e.message}")
        }

        initSubsystems()
        setupObservers()
        startNavigationSession()

        isArReady = true
        Log.d("BOOT", "setupARUI: complete")

        handler.postDelayed({
            Log.d(TAG, "STATE: Timeout failsafe check at ${TIMEOUT_FAILSAFE_MS}ms")
            viewModel.forceReady()
        }, TIMEOUT_FAILSAFE_MS)

        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            Log.d("BOOT", "setupARUI: lifecycle RESUMED — calling arSessionManager.resume()")
            arSessionManager.resume()
        }
    }

    // ────────────────────────────────────────────────────────
    //  🔴1 — DYNAMIC ROTATING SCANNING TEXT
    // ────────────────────────────────────────────────────────

    private val textRotateRunnable = object : Runnable {
        override fun run() {
            if (!isTextRotating) return

            scanTextIndex = (scanTextIndex + 1) % scanningMessages.size
            val nextMessage = scanningMessages[scanTextIndex]

            // Crossfade to next message
            loadingText.animate()
                .alpha(0f)
                .translationY(-10f)
                .setDuration(200)
                .withEndAction {
                    loadingText.text = nextMessage
                    loadingText.translationY = 10f
                    loadingText.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .setDuration(300)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
                .start()

            handler.postDelayed(this, TEXT_ROTATE_INTERVAL_MS)
        }
    }

    private fun startTextRotation() {
        isTextRotating = true
        handler.postDelayed(textRotateRunnable, TEXT_ROTATE_INTERVAL_MS)
    }

    private fun stopTextRotation() {
        isTextRotating = false
        handler.removeCallbacks(textRotateRunnable)
    }

    // ────────────────────────────────────────────────────────
    //  🔴2 — SOUND EFFECTS
    // ────────────────────────────────────────────────────────

    /**
     * Plays a soft beep when detection first starts.
     * Uses ToneGenerator for low-latency playback.
     */
    private fun playDetectionBeep() {
        try {
            toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
        } catch (e: Exception) {
            Log.w(TAG, "Beep failed: ${e.message}")
        }
    }

    /**
     * Plays a warning tone for obstacle alerts.
     */
    private fun playObstacleWarningTone() {
        try {
            toneGenerator?.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 200)
        } catch (e: Exception) {
            Log.w(TAG, "Warning tone failed: ${e.message}")
        }
    }

    // ────────────────────────────────────────────────────────
    //  PREMIUM LOADER ANIMATIONS
    // ────────────────────────────────────────────────────────

    /**
     * Shows the scanning/loading overlay with premium animations.
     */
    private fun showLoadingOverlay() {
        loadingOverlay.visibility = View.VISIBLE
        loadingOverlay.alpha = 1f
        binding.bottomPanel.alpha = 0f

        // 1. Smooth rotation on gradient ring
        val rotateAnim = AnimationUtils.loadAnimation(this, R.anim.rotate_loader)
        loadingRing.startAnimation(rotateAnim)

        // 2. Pulsing glow halo
        val scaleX = ObjectAnimator.ofFloat(loaderGlow, View.SCALE_X, 0.8f, 1.2f).apply {
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
        }
        val scaleY = ObjectAnimator.ofFloat(loaderGlow, View.SCALE_Y, 0.8f, 1.2f).apply {
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
        }
        val alpha = ObjectAnimator.ofFloat(loaderGlow, View.ALPHA, 0.3f, 0.8f).apply {
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
        }

        glowPulseAnimator = AnimatorSet().apply {
            playTogether(scaleX, scaleY, alpha)
            duration = 2000
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }

        // 3. Fade-in text with stagger
        loadingText.alpha = 0f
        loadingText.translationY = 20f
        loadingText.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(600)
            .setStartDelay(300)
            .setInterpolator(DecelerateInterpolator())
            .start()

        val subtext = findViewById<TextView>(R.id.tvLoadingSubtext)
        subtext?.let {
            it.alpha = 0f
            it.translationY = 15f
            it.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(500)
                .setStartDelay(500)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }

        // 4. Start dynamic rotating text (🔴1)
        startTextRotation()
    }

    /**
     * Hides loading overlay with smooth crossfade.
     */
    private fun hideLoadingOverlay() {
        // Stop rotating text
        stopTextRotation()

        // Fade out overlay
        loadingOverlay.animate()
            .alpha(0f)
            .setDuration(500)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                loadingOverlay.visibility = View.GONE
                loadingRing.clearAnimation()
                glowPulseAnimator?.cancel()
                glowPulseAnimator = null
            }
            .start()

        // Slide-up + fade-in bottom panel
        binding.bottomPanel.translationY = 120f
        binding.bottomPanel.alpha = 0f
        binding.bottomPanel.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(600)
            .setStartDelay(250)
            .setInterpolator(DecelerateInterpolator(1.5f))
            .start()

        // Fade-in top status bar
        binding.topStatusBar.alpha = 0f
        binding.topStatusBar.animate()
            .alpha(1f)
            .setDuration(400)
            .setStartDelay(400)
            .start()

        // Play start beep (🔴2)
        playDetectionBeep()
        hapticFeedback.pulseStart()
    }

    // ────────────────────────────────────────────────────────
    //  AI CHIP PULSE
    // ────────────────────────────────────────────────────────

    private fun startAiChipPulse() {
        aiChipPulseAnimator = ObjectAnimator.ofFloat(
            binding.chipAiStatus, View.ALPHA, 1f, 0.6f
        ).apply {
            duration = 1500
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }

    // ────────────────────────────────────────────────────────
    //  LIFECYCLE
    // ────────────────────────────────────────────────────────

    override fun onResume() {
        super.onResume()
        if (isArReady && ::arSessionManager.isInitialized) {
            arSessionManager.resume()
        }
    }

    override fun onPause() {
        super.onPause()
        if (isArReady && ::arSessionManager.isInitialized) {
            arSessionManager.pause()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // Clean up everything to prevent leaks
        stopTextRotation()
        handler.removeCallbacksAndMessages(null) // Remove timeout failsafe
        glowPulseAnimator?.cancel()
        aiChipPulseAnimator?.cancel()
        toneGenerator?.release()
        toneGenerator = null
        if (::arSessionManager.isInitialized) arSessionManager.destroy()
        if (::objectDetector.isInitialized) objectDetector.close()
        if (::voiceGuidance.isInitialized) voiceGuidance.shutdown()
    }

    // ────────────────────────────────────────────────────────
    //  DEMO MODE
    // ────────────────────────────────────────────────────────

    private fun setupDemoMode() {
        val btnDemo = findViewById<View>(R.id.btnToggleDemo)
        val demoPanel = findViewById<View>(R.id.demoPanel)

        btnDemo?.setOnClickListener {
            isDemoModeActive = !isDemoModeActive
            demoPanel?.visibility = if (isDemoModeActive) View.VISIBLE else View.GONE
        }
    }

    // ────────────────────────────────────────────────────────
    //  SUBSYSTEM INIT
    // ────────────────────────────────────────────────────────

    private fun initSubsystems() {
        Log.d("BOOT", "initSubsystems: start")

        try {
            voiceGuidance = VoiceGuidanceManager(this)
            Log.d("BOOT", "initSubsystems: VoiceGuidanceManager ready")
        } catch (e: Exception) {
            Log.e("BOOT", "VoiceGuidanceManager failed (non-fatal): ${e.message}")
        }

        try {
            hapticFeedback = HapticFeedbackManager(this)
            Log.d("BOOT", "initSubsystems: HapticFeedbackManager ready")
        } catch (e: Exception) {
            Log.e("BOOT", "HapticFeedbackManager failed (non-fatal): ${e.message}")
        }

        try {
            Log.d("BOOT", "initSubsystems: loading ObjectDetector (TFLite model)")
            objectDetector = ObjectDetector(this)
            Log.d("BOOT", "initSubsystems: ObjectDetector ready — model=${objectDetector.activeModelName}")
        } catch (e: Exception) {
            Log.e("BOOT", "FATAL: ObjectDetector init failed", e)
            return  // Cannot continue without detector
        }

        try {
            navigationEngine = NavigationEngine(voiceGuidance, hapticFeedback)
            navigationEngine.onInstructionReady = { instruction ->
                viewModel.updateNavigationInstruction(instruction)
            }
            Log.d("BOOT", "initSubsystems: NavigationEngine ready")
        } catch (e: Exception) {
            Log.e("BOOT", "FATAL: NavigationEngine init failed", e)
            return
        }

        try {
            arSessionManager = ARSessionManager(
                arSceneView = binding.arSceneView,
                objectDetector = objectDetector,
                navigationEngine = navigationEngine
            )
            Log.d("BOOT", "initSubsystems: ARSessionManager created")
        } catch (e: Exception) {
            Log.e("BOOT", "FATAL: ARSessionManager init failed", e)
            return
        }

        try {
            arSessionManager.onDetectionsListener = { detections ->
                viewModel.onDetectionsReceived(detections)
            }
            arSessionManager.onTrackingFallbackListener = { isFallback ->
                runOnUiThread {
                    if (isFallback) showAlertBanner("Move phone to detect surfaces")
                    else if (binding.tvObstacleAlert.text.toString() == "Move phone to detect surfaces") hideAlertBanner()
                }
            }
            arSessionManager.onSessionReady = {
                runOnUiThread {
                    Log.d(TAG, "STATE: AR Session READY callback received")
                    viewModel.setReady()
                }
            }
            Log.d("BOOT", "initSubsystems: ARSessionManager listeners wired")
        } catch (e: Exception) {
            Log.e("BOOT", "ARSessionManager listener wiring failed: ${e.message}")
        }

        try {
            binding.overlayView.onFirstDetection = {
                runOnUiThread {
                    playDetectionBeep()
                    hapticFeedback.pulseSoft()
                }
            }
            Log.d("BOOT", "initSubsystems: overlayView callback wired")
        } catch (e: Exception) {
            Log.e("BOOT", "overlayView.onFirstDetection wiring failed (non-fatal): ${e.message}")
        }

        Log.d("BOOT", "initSubsystems: complete")
    }

    // ────────────────────────────────────────────────────────
    //  LIVEDATA OBSERVERS
    // ────────────────────────────────────────────────────────

    private fun setupObservers() {
        // Detection count — update chip text + dot color
        viewModel.detectedObjects.observe(this) { detections ->
            binding.overlayView.updateDetections(detections)

            val countText = if (detections.isEmpty()) {
                getString(R.string.no_objects)
            } else {
                getString(R.string.objects_detected, detections.size)
            }
            binding.tvDetectionCount.text = countText

            // Semantic dot color
            val dotColor = when {
                detections.isEmpty() -> R.color.safe
                detections.any { it.distance in 0.01f..1.5f } -> R.color.danger
                detections.any { it.distance in 0.01f..3.0f } -> R.color.warning
                else -> R.color.safe
            }
            binding.dotDetection.setBackgroundColor(ContextCompat.getColor(this, dotColor))

            // Demo Mode 
            if (isDemoModeActive) {
                val now = System.currentTimeMillis()
                if (lastFrameTimeMs > 0) {
                    val fps = 1000f / (now - lastFrameTimeMs).coerceAtLeast(1)
                    findViewById<TextView>(R.id.tvDemoFps)?.text = "FPS: %.1f".format(fps)
                }
                lastFrameTimeMs = now
                findViewById<TextView>(R.id.tvDemoCount)?.text = "Count: ${detections.size}"
            }
        }

        // Navigation instruction — smooth text crossfade
        viewModel.navigationInstruction.observe(this) { instruction ->
            binding.tvNavigationInstruction.animate()
                .alpha(0f)
                .setDuration(150)
                .withEndAction {
                    binding.tvNavigationInstruction.text = instruction
                    binding.tvNavigationInstruction.animate()
                        .alpha(1f)
                        .setDuration(250)
                        .start()
                }
                .start()
        }

        // Obstacle alert banner — with SOUND + HAPTIC (🔴2)
        viewModel.obstacleAlert.observe(this) { alert ->
            if (alert != null) {
                showAlertBanner("⚠️ $alert")
                hapticFeedback.pulseObstacleWarning()
                playObstacleWarningTone() // 🔴2 — warning sound on obstacle
            } else {
                hideAlertBanner()
            }
        }

        // 🔴4 — Confidence UI with animated progress bar
        viewModel.confidenceLevel.observe(this) { confidence ->
            val percent = (confidence * 100).toInt()
            val animator = ObjectAnimator.ofInt(binding.progressConfidence, "progress", percent)
            animator.duration = 400
            animator.interpolator = DecelerateInterpolator()
            animator.start()
            binding.tvConfidenceValue.text = "${percent}%"

            if (isDemoModeActive) {
                findViewById<TextView>(R.id.tvDemoConfidence)?.text = "Confidence: ${percent}%"
            }
        }

        // Direction guidance — subtle fade transition
        viewModel.directionGuidance.observe(this) { guidance ->
            binding.tvDirectionGuidance.animate()
                .alpha(0f)
                .setDuration(100)
                .withEndAction {
                    binding.tvDirectionGuidance.text = guidance
                    binding.tvDirectionGuidance.animate()
                        .alpha(1f)
                        .setDuration(200)
                        .start()
                }
                .start()
        }

        // GUARD 10 — Arrow Truth Binding:
        // Arrow must reflect the exact NavigationInstruction state — no independent interpretation.
        // We observe arrowDirection as the trigger but reconstruct a full instruction snapshot
        // to feed updateArrow(), preventing TOCTOU mismatches from separate LiveData reads.
        viewModel.arrowDirection.observe(this) { dir: Direction ->
            val instruction = com.navigationapp.domain.model.NavigationInstruction(
                instruction = viewModel.navigationInstruction.value ?: "",
                direction = dir,
                obstacleWarning = viewModel.obstacleAlert.value,
                urgency = viewModel.arrowUrgency.value ?: com.navigationapp.domain.model.Urgency.NORMAL
            )
            // Ensure arrow is firmly set up in the root view once the AR view starts actively rendering
            arrowController.setupArrowUI(binding.root as android.view.ViewGroup)
            // GUARD 10: Single typed binding — no direction re-interpretation in ArrowController
            arrowController.updateArrow(instruction)

            if (isDemoModeActive) {
                findViewById<TextView>(R.id.tvDemoDirection)?.text = "Dir: ${dir.name}"
            }
        }

        // Loading state
        viewModel.isLoading.observe(this) { isLoading ->
            if (!isLoading) {
                hideLoadingOverlay()
            }
        }

        // Danger level → AI chip color ONLY. Haptic is driven exclusively by NavigationEngine.deliverFeedback().
        // RULE 3: No independent haptic path here — prevents double-pulse and pipeline desynchronization.
        viewModel.dangerLevel.observe(this) { level ->
            val color = when (level) {
                ARNavigationViewModel.DangerLevel.DANGER -> {
                    // Trigger Critical Red Flash (visual only — haptic handled by NavigationEngine)
                    val flashOverlay = findViewById<View>(R.id.flashOverlay)
                    if (flashOverlay?.visibility != View.VISIBLE) {
                        flashOverlay?.apply {
                            visibility = View.VISIBLE
                            alpha = 0f
                            animate().alpha(1f).setDuration(150).withEndAction {
                                animate().alpha(0f).setDuration(250).withEndAction { visibility = View.GONE }.start()
                            }.start()
                        }
                    }
                    R.color.danger
                }
                ARNavigationViewModel.DangerLevel.CAUTION -> R.color.warning
                ARNavigationViewModel.DangerLevel.SAFE -> R.color.secondary
            }
            binding.tvAiStatus.setTextColor(ContextCompat.getColor(this, color))
        }
    }

    // ────────────────────────────────────────────────────────
    //  ALERT BANNER ANIMATIONS
    // ────────────────────────────────────────────────────────

    private fun showAlertBanner(message: String) {
        binding.tvObstacleAlert.text = message
        if (binding.alertBanner.visibility != View.VISIBLE) {
            binding.alertBanner.visibility = View.VISIBLE
            binding.alertBanner.translationY = -100f
            binding.alertBanner.alpha = 0f
            binding.alertBanner.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(350)
                .setInterpolator(DecelerateInterpolator(1.2f))
                .start()
        } else {
            binding.tvObstacleAlert.animate()
                .alpha(0f)
                .setDuration(100)
                .withEndAction {
                    binding.tvObstacleAlert.text = message
                    binding.tvObstacleAlert.animate().alpha(1f).setDuration(150).start()
                }
                .start()
        }
    }

    private fun hideAlertBanner() {
        if (binding.alertBanner.visibility == View.VISIBLE) {
            binding.alertBanner.animate()
                .translationY(-100f)
                .alpha(0f)
                .setDuration(280)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    binding.alertBanner.visibility = View.GONE
                }
                .start()
        }
    }

    // ArrowController operates physics bounds natively now

    // ────────────────────────────────────────────────────────
    //  SESSION START
    // ────────────────────────────────────────────────────────

    private fun startNavigationSession() {
        lifecycleScope.launch {
            try {
                arSessionManager.initSession()
                voiceGuidance.speak(getString(R.string.voice_session_started))
                Log.d(TAG, "AR Session started.")
            } catch (e: Exception) {
                Log.e(TAG, "AR Init failed: ${e.message}")
                voiceGuidance.speak("Hardware error. Please restart the app.")
            }
        }
    }
}
