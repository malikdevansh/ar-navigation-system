package com.navigationapp.ml

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.YuvImage
import android.media.Image
import android.util.Log
import org.opencv.android.Utils
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * FramePreprocessor
 * ──────────────────
 * Converts raw CameraX/ARCore frames to Bitmap for TFLite input.
 *
 * Pipeline:
 *  CameraX Image (YUV_420_888)
 *    → YuvImage
 *    → JPEG ByteArray
 *    → Bitmap (ARGB_8888)
 *    → [Optional] OpenCV Mat operations
 *    → Resized/normalized Bitmap for ObjectDetector
 *
 * OpenCV operations used:
 *  - Brightness/contrast normalization (CLAHE) for low-light
 *  - Gaussian blur for noise reduction
 *  - Color space conversion if needed
 */
class FramePreprocessor {

    companion object {
        private const val TAG = "FramePreprocessor"
        private const val JPEG_QUALITY = 90
    }

    /**
     * Convert CameraX YUV_420_888 Image → Bitmap ready for ML inference.
     *
     * @param image Raw image from CameraX ImageAnalysis.Analyzer
     * @return Bitmap in ARGB_8888 format, or null on failure
     */
    fun yuvImageToBitmap(image: Image): Bitmap? {
        return try {
            val nv21 = extractNv21Safely(image)

            // Using OpenCV for extremely fast NV21 -> ARGB conversion (~5ms instead of ~80ms)
            val yuvMat = Mat(image.height + image.height / 2, image.width, CvType.CV_8UC1)
            yuvMat.put(0, 0, nv21)

            val rgbMat = Mat()
            Imgproc.cvtColor(yuvMat, rgbMat, Imgproc.COLOR_YUV2RGBA_NV21)

            // Execute Mathematical Rotation correction so AI Model receives portrait reality
            val rotatedMat = Mat()
            Core.rotate(rgbMat, rotatedMat, Core.ROTATE_90_CLOCKWISE)

            val bitmap = Bitmap.createBitmap(rotatedMat.cols(), rotatedMat.rows(), Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(rotatedMat, bitmap)

            // Release memory immediately
            yuvMat.release()
            rgbMat.release()
            rotatedMat.release()

            bitmap
        } catch (e: Exception) {
            Log.e(TAG, "YUV→Bitmap fast OpenCV conversion failed: ${e.message}")
            null
        }
    }

    /**
     * Safely extracts NV21 byte array from CameraX YUV_420_888 Image.
     * Prevents hardware-dependent plane interleaving static corruption.
     */
    private fun extractNv21Safely(image: Image): ByteArray {
        val width = image.width
        val height = image.height
        val nv21 = ByteArray(width * height * 3 / 2)
        
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        
        val yBuffer = yPlane.buffer
        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer
        
        yBuffer.rewind()
        uBuffer.rewind()
        vBuffer.rewind()
        
        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        var pos = 0
        
        if (yRowStride == width && yPixelStride == 1) {
            yBuffer.get(nv21, 0, width * height)
            pos = width * height
        } else {
            val rowData = ByteArray(yRowStride)
            for (row in 0 until height) {
                yBuffer.position(row * yRowStride)
                yBuffer.get(rowData, 0, minOf(yRowStride, yBuffer.remaining()))
                for (col in 0 until width) {
                    nv21[pos++] = rowData[col * yPixelStride]
                }
            }
        }
        
        val uvRowStride = vPlane.rowStride
        val uvPixelStride = vPlane.pixelStride
        val uvWidth = width / 2
        val uvHeight = height / 2
        
        val vRowData = ByteArray(uvRowStride)
        val uRowData = ByteArray(uvRowStride)
        
        for (row in 0 until uvHeight) {
            vBuffer.position(row * uvRowStride)
            vBuffer.get(vRowData, 0, minOf(uvRowStride, vBuffer.remaining()))
            uBuffer.position(row * uvRowStride)
            uBuffer.get(uRowData, 0, minOf(uvRowStride, uBuffer.remaining()))
            
            for (col in 0 until uvWidth) {
                nv21[pos++] = vRowData[col * uvPixelStride]
                nv21[pos++] = uRowData[col * uvPixelStride]
            }
        }
        return nv21
    }


    /**
     * Apply OpenCV CLAHE (Contrast Limited Adaptive Histogram Equalization)
     * to improve detection in poorly lit indoor environments.
     *
     * @param bitmap Input bitmap
     * @return Enhanced bitmap
     */
    fun enhanceLowLight(bitmap: Bitmap): Bitmap {
        return try {
            val mat = Mat()
            Utils.bitmapToMat(bitmap, mat)

            // Convert BGR → LAB for luminance-only processing
            val labMat = Mat()
            Imgproc.cvtColor(mat, labMat, Imgproc.COLOR_BGR2Lab)

            // Split channels: [L, a, b]
            val channels = ArrayList<Mat>()
            Core.split(labMat, channels)

            // Apply CLAHE to L channel only
            val clahe = Imgproc.createCLAHE(2.0, Size(8.0, 8.0))
            val lChannel = channels[0]
            clahe.apply(lChannel, lChannel)

            // Merge back and convert to BGR
            Core.merge(channels, labMat)
            Imgproc.cvtColor(labMat, mat, Imgproc.COLOR_Lab2BGR)

            // Convert back to Android Bitmap
            val result = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(mat, result)

            mat.release()
            labMat.release()
            channels.forEach { it.release() }

            result
        } catch (e: Exception) {
            Log.w(TAG, "Low-light enhancement failed (OpenCV): ${e.message}")
            bitmap  // Return original on failure
        }
    }

    /**
     * Crop the center square of a bitmap.
     * Useful when camera aspect ratio ≠ model input aspect ratio.
     */
    fun centerCrop(bitmap: Bitmap, targetSize: Int): Bitmap {
        val size = minOf(bitmap.width, bitmap.height)
        val xOffset = (bitmap.width - size) / 2
        val yOffset = (bitmap.height - size) / 2
        val cropped = Bitmap.createBitmap(bitmap, xOffset, yOffset, size, size)
        return Bitmap.createScaledBitmap(cropped, targetSize, targetSize, true)
    }
}
