package com.navigationapp

import android.app.Application
import android.util.Log
import dagger.hilt.android.HiltAndroidApp
import org.opencv.android.OpenCVLoader

/**
 * ARNavApplication
 * ────────────────
 * Application entry point. Initializes global systems before any Activity starts.
 *
 * OpenCV MUST be initialized here — before any Mat/Imgproc/Core call in any
 * thread. Calling Mat() before this triggers UnsatisfiedLinkError (JNI not loaded).
 */
@HiltAndroidApp
class ARNavApplication : Application() {
    override fun onCreate() {
        super.onCreate()

        // ── OpenCV native library initialization ──────────────────────────────
        // Must run before ANY OpenCV class is touched (Mat, Imgproc, Core, etc.)
        // initDebug() loads the bundled libopencv_java4.so synchronously.
        if (OpenCVLoader.initDebug()) {
            Log.d("BOOT", "OpenCV loaded successfully: ${OpenCVLoader.OPENCV_VERSION}")
        } else {
            Log.e("BOOT", "OpenCV initialization FAILED — Mat calls will crash with UnsatisfiedLinkError")
        }

        // ── Global crash telemetry ─────────────────────────────────────────────
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            Log.e("CRITICAL_CRASH", "Uncaught exception on thread ${thread.name}", throwable)
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }
}
