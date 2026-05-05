package com.navigationapp.ui.activities

import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.animation.AnimationUtils
import android.view.animation.DecelerateInterpolator
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModelProvider
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.navigationapp.R
import com.navigationapp.databinding.ActivityMainBinding
import com.navigationapp.viewmodel.MainViewModel

/**
 * MainActivity
 * ─────────────
 * Premium home screen with:
 *  - Cascade fade-in entrance animations
 *  - Animated status card with rotating icon
 *  - Button press animations (scale bounce)
 *  - Voice announcement on ready
 *  - Immersive edge-to-edge design
 */
class MainActivity : AppCompatActivity() {

    private lateinit var viewModel: MainViewModel
    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.d("MainActivity", "onCreate started")

        // Edge-to-edge immersive status bar
        WindowCompat.setDecorFitsSystemWindows(window, false)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        viewModel = ViewModelProvider(this).get(MainViewModel::class.java)

        setupObservers()
        setupClickListeners()
        runEntranceAnimations()

        Log.d("MainActivity", "Requesting AR support check and permissions")
        checkPermissionsAndStart()
    }

    private val CAMERA_PERMISSION_CODE = 100

    private fun checkPermissionsAndStart() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.CAMERA),
                CAMERA_PERMISSION_CODE
            )
        } else {
            viewModel.checkArSupport(this)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CAMERA_PERMISSION_CODE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                Log.d("MainActivity", "Camera permission granted.")
                viewModel.checkArSupport(this)
            } else {
                Log.e("MainActivity", "Camera permission denied.")
                binding.tvStatus.text = getString(R.string.camera_permission_required)
                binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.danger))
                binding.btnStartNavigation.isEnabled = false
            }
        }
    }

    private fun setupObservers() {
        viewModel.arStatus.observe(this) { status ->
            Log.d("MainActivity", "AR Status: $status")
            // Animate text change
            binding.tvStatus.animate()
                .alpha(0f)
                .setDuration(150)
                .withEndAction {
                    binding.tvStatus.text = status
                    binding.tvStatus.animate()
                        .alpha(1f)
                        .setDuration(200)
                        .start()
                }
                .start()
        }

        viewModel.isArSupported.observe(this) { isSupported ->
            Log.d("MainActivity", "isArSupported: $isSupported")
            binding.btnStartNavigation.isEnabled = isSupported
            binding.btnStartNavigation.alpha = if (isSupported) 1f else 0.4f

            if (isSupported) {
                // Glow effect on status icon
                binding.ivStatusIcon.setColorFilter(
                    ContextCompat.getColor(this, R.color.safe)
                )
                binding.tvStatus.setTextColor(
                    ContextCompat.getColor(this, R.color.safe)
                )
            }
        }
    }

    private fun setupClickListeners() {
        binding.btnStartNavigation.setOnClickListener { view ->
            // Scale bounce animation
            animateButtonPress(view)
            view.postDelayed({
                val intent = Intent(this, ARNavigationActivity::class.java)
                startActivity(intent)
                overridePendingTransition(R.anim.fade_in, R.anim.fade_out)
            }, 150)
        }

        binding.btnSettings.setOnClickListener { view ->
            animateButtonPress(view)
            view.postDelayed({
                val intent = Intent(this, SettingsActivity::class.java)
                startActivity(intent)
                overridePendingTransition(R.anim.fade_in, R.anim.fade_out)
            }, 150)
        }
    }

    /**
     * Cascade entrance animation: each element fades in with a staggered delay.
     */
    private fun runEntranceAnimations() {
        val views = listOf(
            binding.ivAppIcon,
            binding.tvTitle,
            binding.tvSubtitle,
            binding.tvTagline,
            binding.statusCard,
            binding.btnStartNavigation,
            binding.btnSettings
        )

        views.forEachIndexed { index, view ->
            view.alpha = 0f
            view.translationY = 30f
            view.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(500)
                .setStartDelay(100L + (index * 80L))
                .setInterpolator(DecelerateInterpolator())
                .start()
        }

        // Rotate the scan icon continuously
        val rotateAnim = AnimationUtils.loadAnimation(this, R.anim.rotate_loader)
        binding.ivStatusIcon.startAnimation(rotateAnim)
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

    override fun onResume() {
        super.onResume()
        Log.d("MainActivity", "onResume")
    }
}
