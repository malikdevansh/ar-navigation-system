package com.navigationapp.ar

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.navigationapp.ml.FramePreprocessor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * CameraManager
 * ──────────────
 * Provides a clean, standalone CameraX pipeline for 2D standard views.
 * 
 * NOTE: If using ARCore (ArSceneView), do NOT bind this class simultaneously, 
 * as ARCore requires exclusive access to the hardware camera.
 */
class CameraManager(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner
) {
    companion object {
        private const val TAG = "CameraManager"
    }

    private var cameraProvider: ProcessCameraProvider? = null
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val framePreprocessor = FramePreprocessor()
    
    // Callback for processed ML frames
    var onFrameBitmap: ((Bitmap) -> Unit)? = null

    fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)

        cameraProviderFuture.addListener({
            cameraProvider = cameraProviderFuture.get()

            // Set up ImageAnalysis for ML
            val imageAnalysis = ImageAnalysis.Builder()
                .setTargetResolution(android.util.Size(640, 480))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .build()

            imageAnalysis.setAnalyzer(cameraExecutor) { imageProxy ->
                processImageProxy(imageProxy)
            }

            try {
                cameraProvider?.unbindAll()
                cameraProvider?.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    imageAnalysis
                )
                Log.d(TAG, "CameraX pipeline started successfully.")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to bind CameraX use cases", e)
            }

        }, ContextCompat.getMainExecutor(context))
    }

    @androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
    private fun processImageProxy(imageProxy: ImageProxy) {
        val image = imageProxy.image
        if (image != null) {
            val bitmap = framePreprocessor.yuvImageToBitmap(image)
            if (bitmap != null) {
                onFrameBitmap?.invoke(bitmap)
            }
        }
        imageProxy.close()
    }

    fun stopCamera() {
        cameraProvider?.unbindAll()
        cameraExecutor.shutdown()
        Log.d(TAG, "CameraX pipeline stopped.")
    }
}
