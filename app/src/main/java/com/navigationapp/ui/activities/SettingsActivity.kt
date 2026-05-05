package com.navigationapp.ui.activities

import android.os.Bundle
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import com.navigationapp.R
import com.navigationapp.databinding.ActivitySettingsBinding

/**
 * SettingsActivity
 * ────────────────
 * Modern settings screen with:
 *  - Custom toolbar with back navigation
 *  - Grouped setting cards with section headers
 *  - Slider value labels that update in real-time
 *  - Animated card entrances
 *  - Load/save preferences on open/close
 *  - Voice guidance toggle (new)
 *  - Button press animation
 */
class SettingsActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)

        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        loadPreferences()
        setupUI()
        runEntranceAnimations()
    }

    /**
     * Load saved preferences and populate UI controls.
     */
    private fun loadPreferences() {
        val prefs = getSharedPreferences("nav_prefs", MODE_PRIVATE)

        // Voice guidance
        val voiceEnabled = prefs.getBoolean("voice_enabled", true)
        binding.switchVoice.isChecked = voiceEnabled

        // Speech rate
        val speechRate = prefs.getFloat("tts_speed", 1.0f)
        binding.sliderTtsSpeed.value = speechRate
        binding.tvSpeechRateValue.text = String.format("%.1fx", speechRate)

        // Detection confidence
        val confidence = prefs.getFloat("detection_threshold", 0.4f)
        binding.sliderConfidence.value = confidence
        binding.tvSensitivityValue.text = String.format("%.0f%%", confidence * 100)

        // Haptic feedback
        val hapticEnabled = prefs.getBoolean("haptic_enabled", true)
        binding.switchHaptic.isChecked = hapticEnabled
    }

    private fun setupUI() {
        val prefs = getSharedPreferences("nav_prefs", MODE_PRIVATE)

        // ── Voice Guidance Toggle ───────────────────────
        binding.switchVoice.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("voice_enabled", isChecked).apply()
        }

        // ── TTS Speed Slider ────────────────────────────
        binding.sliderTtsSpeed.addOnChangeListener { _, value, _ ->
            binding.tvSpeechRateValue.text = String.format("%.1fx", value)
            prefs.edit().putFloat("tts_speed", value).apply()
        }

        // ── Detection Confidence Slider ─────────────────
        binding.sliderConfidence.addOnChangeListener { _, value, _ ->
            binding.tvSensitivityValue.text = String.format("%.0f%%", value * 100)
            prefs.edit().putFloat("detection_threshold", value).apply()
        }

        // ── Haptic Toggle ───────────────────────────────
        binding.switchHaptic.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("haptic_enabled", isChecked).apply()
        }

        // ── Back Button ─────────────────────────────────
        binding.btnBack.setOnClickListener {
            animateButtonPress(it)
            it.postDelayed({
                finish()
                overridePendingTransition(R.anim.fade_in, R.anim.fade_out)
            }, 150)
        }

        // ── Save Button ─────────────────────────────────
        binding.btnSave.setOnClickListener {
            animateButtonPress(it)
            it.postDelayed({
                finish()
                overridePendingTransition(R.anim.fade_in, R.anim.fade_out)
            }, 150)
        }
    }

    /**
     * Staggered entrance animation for all settings sections.
     */
    private fun runEntranceAnimations() {
        // Animate the scrollable content children
        val scrollContent = binding.root.findViewById<View>(android.R.id.content)
        scrollContent?.let {
            it.alpha = 0f
            it.translationY = 20f
            it.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(400)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
    }

    /**
     * Scale bounce animation for button presses.
     */
    private fun animateButtonPress(view: View) {
        view.animate()
            .scaleX(0.95f)
            .scaleY(0.95f)
            .setDuration(80)
            .withEndAction {
                view.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(150)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
            .start()
    }
}
