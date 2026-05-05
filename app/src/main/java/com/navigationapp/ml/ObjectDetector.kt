package com.navigationapp.ml

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.util.Log
import com.navigationapp.domain.model.DetectedObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.task.core.BaseOptions
import org.tensorflow.lite.support.image.TensorImage
import org.tensorflow.lite.support.image.ops.ResizeOp
import org.tensorflow.lite.support.common.ops.NormalizeOp
import org.tensorflow.lite.support.image.ImageProcessor
import org.tensorflow.lite.DataType
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import org.tensorflow.lite.task.vision.detector.ObjectDetector as TaskObjectDetector

/**
 * ObjectDetector
 * ──────────────
 * Dual-engine ML detector with YOLOv8n as primary and MobileNet SSD as fallback.
 *
 * YOLOv8n TFLite (Ultralytics export):
 *   Input:  [1, 640, 640, 3] float32, normalized [0, 1]
 *   Output: Shape varies by export version:
 *           - [1, 84, 8400]  → 84 rows (4 bbox + 80 classes), 8400 columns (detections)
 *           - [1, 8400, 84]  → 8400 rows (detections), 84 columns (4 bbox + 80 classes)
 *
 * This implementation dynamically detects the output layout and handles both.
 * NMS is applied manually since YOLOv8 TFLite has no built-in post-processing.
 */
class ObjectDetector(private val context: Context) {

    companion object {
        private const val TAG = "ObjDetector"

        // ── Model files ──
        private const val YOLO_MODEL = "yolov8n.tflite"
        private const val YOLO_INT8_MODEL = "models/yolov8n-int8.tflite" // 🔴 Step 7: INT8 fallback
        private const val MOBILENET_MODEL = "models/mobilenet_ssd.tflite"
        private const val INDOOR_MODEL = "models/indoor_efficientdet.tflite"

        // ── YOLO constants ──
        private const val YOLO_CONF_THRESHOLD = 0.25f // 🔴 Reject low-confidence frames (< 0.25)
        private const val YOLO_IOU_THRESHOLD = 0.45f
        private const val YOLO_NUM_CLASSES = 80
        private const val YOLO_FORCE_RELAXED_MODE = false
        private const val YOLO_DEBUG_WARMUP_FRAMES = 20
        private const val YOLO_DEBUG_MIN_THRESHOLD = 0.35f

        // ── MobileNet constants ──
        private const val MOBILENET_MAX_RESULTS = 10
        private const val MOBILENET_SCORE_THRESH = 0.20f

        // ── COCO 80 class labels (no background, no gaps) ──
        private val COCO_LABELS = arrayOf(
            "person", "bicycle", "car", "motorcycle", "airplane", "bus", "train", "truck", "boat",
            "traffic light", "fire hydrant", "stop sign", "parking meter", "bench", "bird", "cat",
            "dog", "horse", "sheep", "cow", "elephant", "bear", "zebra", "giraffe", "backpack",
            "umbrella", "handbag", "tie", "suitcase", "frisbee", "skis", "snowboard", "sports ball",
            "kite", "baseball bat", "baseball glove", "skateboard", "surfboard", "tennis racket",
            "bottle", "wine glass", "cup", "fork", "knife", "spoon", "bowl", "banana", "apple",
            "sandwich", "orange", "broccoli", "carrot", "hot dog", "pizza", "donut", "cake",
            "chair", "couch", "potted plant", "bed", "dining table", "toilet", "tv", "laptop",
            "mouse", "remote", "keyboard", "cell phone", "microwave", "oven", "toaster", "sink",
            "refrigerator", "book", "clock", "vase", "scissors", "teddy bear", "hair drier", "toothbrush"
        )

        // Labels array logic retained, but strict INDOOR_LABELS filtering removed from MobileNet engine.
    }

    // ── Engine state ──
    private var yoloInterpreter: Interpreter? = null
    private var taskDetector: TaskObjectDetector? = null
    private var isYoloMode = false
    var activeModelName: String = "none"
        private set

    // ── YOLO output shape (detected at load time) ──
    // isTransposed = true  → output is [1, 84, 8400] (features × detections)
    // isTransposed = false → output is [1, 8400, 84] (detections × features)
    private var yoloOutputIsTransposed = false
    private var yoloNumDetections = 8400
    private var yoloNumFeatures = 84
    private var yoloHasObjectness = false
    private var yoloClassStartIndex = 4
    private var yoloParsedClassCount = YOLO_NUM_CLASSES
    private var yoloWarmupFramesRemaining = YOLO_DEBUG_WARMUP_FRAMES

    // ── Dynamic Input Specs ──
    private var yoloInputSize = 640
    private var isYoloFloat32 = true

    // ── Pre-allocated buffers (eliminates ~10MB/frame GC pressure) ──
    private var yoloInputBuffer: ByteBuffer? = null
    private var yoloOutputBuffer: ByteBuffer? = null
    private var yoloPixelArray: IntArray? = null
    private var yoloFloatData: FloatArray? = null
    
    // Persistent drawing canvas to avoid 'createScaledBitmap' per-frame allocation
    private var yoloResizedBitmap: Bitmap? = null
    private var yoloResizedCanvas: android.graphics.Canvas? = null

    init {
        setupDetector()
    }

    // ════════════════════════════════════════════════════════════
    //  MODEL LOADING
    // ════════════════════════════════════════════════════════════

    private fun setupDetector() {
        // Priority 1: YOLOv8n
        if (tryLoadYolo(YOLO_MODEL)) {
            isYoloMode = true
            activeModelName = YOLO_MODEL
            Log.d(TAG, "✅ YOLOv8n loaded. Engine: YOLO (transposed=$yoloOutputIsTransposed)")
            return
        }

        // Priority 2: YOLOv8n-INT8 (Faster fallback) -> 🔴 Step 7
        if (tryLoadYolo(YOLO_INT8_MODEL)) {
            isYoloMode = true
            activeModelName = YOLO_INT8_MODEL
            Log.d(TAG, "✅ YOLOv8n-INT8 loaded (Faster). Engine: YOLO (transposed=$yoloOutputIsTransposed)")
            return
        }

        // Priority 3: Custom indoor EfficientDet
        if (tryLoadTaskModel(INDOOR_MODEL)) {
            isYoloMode = false
            activeModelName = INDOOR_MODEL
            Log.d(TAG, "✅ Indoor EfficientDet loaded. Engine: Task API")
            return
        }

        // Priority 3: MobileNet SSD fallback
        if (tryLoadTaskModel(MOBILENET_MODEL)) {
            isYoloMode = false
            activeModelName = MOBILENET_MODEL
            Log.d(TAG, "✅ MobileNet SSD fallback loaded. Engine: Task API")
            return
        }

        Log.e(TAG, "❌ FATAL: No usable model found! ML pipeline disabled.")
    }

    private fun tryLoadYolo(modelVersionPath: String): Boolean {
        if (!assetExists(modelVersionPath)) {
            Log.w(TAG, "YOLO model not found at: $modelVersionPath")
            return false
        }

        return try {
            val modelBuffer = loadModelFile(modelVersionPath)
            
            // 🔴 Step 3: Enable GPU Delegate Struct
            val compatList = CompatibilityList()
            val options = Interpreter.Options()
            
            try {
                if (compatList.isDelegateSupportedOnThisDevice) {
                    val delegateOptions = compatList.bestOptionsForThisDevice
                    options.addDelegate(GpuDelegate(delegateOptions))
                    Log.d(TAG, "YOLO Engine: GPU Delegate ACTIVATED.")
                } else {
                    options.setNumThreads(4)
                    Log.d(TAG, "YOLO Engine: CPU Fallback (4 Threads).")
                }
            } catch (e: Exception) {
                options.setNumThreads(4)
                Log.e(TAG, "GPU Delegate instantiation crashed, falling back safely to CPU: ${e.message}")
            }
            
            yoloInterpreter = Interpreter(modelBuffer, options)

            // Read actual tensor shapes from model
            val inputTensor = yoloInterpreter!!.getInputTensor(0)
            val outputShape = yoloInterpreter!!.getOutputTensor(0).shape()
            
            val inputShape = inputTensor.shape()
            yoloInputSize = inputShape[1]
            isYoloFloat32 = (inputTensor.dataType() == DataType.FLOAT32)

            Log.d(TAG, "YOLO Input shape:  ${inputShape.contentToString()}, type=${inputTensor.dataType()}")
            Log.d(TAG, "YOLO Output shape: ${outputShape.contentToString()}")

            // Dynamically detect output layout
            // [1, 84, 8400] → dim1=84 (features), dim2=8400 (detections) → transposed
            // [1, 8400, 84] → dim1=8400 (detections), dim2=84 (features) → standard
            val dim1 = outputShape[1]
            val dim2 = outputShape[2]

            if (dim1 < dim2) {
                // dim1=84, dim2=8400 → transposed layout
                yoloOutputIsTransposed = true
                yoloNumFeatures = dim1
                yoloNumDetections = dim2
            } else {
                // dim1=8400, dim2=84 → standard layout
                yoloOutputIsTransposed = false
                yoloNumDetections = dim1
                yoloNumFeatures = dim2
            }

            // PHASE 2 & 3: DYNAMIC PARSER (NO HARDCODING)
            yoloHasObjectness = (yoloNumFeatures == 85)
            yoloClassStartIndex = if (yoloHasObjectness) 5 else 4
            val rawClassCount = yoloNumFeatures - yoloClassStartIndex
            yoloParsedClassCount = rawClassCount.coerceIn(1, COCO_LABELS.size)

            Log.d(TAG, "YOLO Layout: detections=$yoloNumDetections, features=$yoloNumFeatures, transposed=$yoloOutputIsTransposed")
            Log.d(
                TAG,
                "YOLO Decode: hasObjectness=$yoloHasObjectness classStart=$yoloClassStartIndex classes=$yoloParsedClassCount"
            )

            // Pre-allocate reusable buffers (allocated once, reused every frame)
            val bytesPerChannel = if (isYoloFloat32) 4 else 1
            val inputSize = 1 * yoloInputSize * yoloInputSize * 3 * bytesPerChannel
            yoloInputBuffer = ByteBuffer.allocateDirect(inputSize).apply { order(ByteOrder.nativeOrder()) }

            val outputSize = 1 * yoloNumFeatures * yoloNumDetections * 4
            yoloOutputBuffer = ByteBuffer.allocateDirect(outputSize).apply { order(ByteOrder.nativeOrder()) }

            yoloPixelArray = IntArray(yoloInputSize * yoloInputSize)
            yoloFloatData = FloatArray(yoloNumFeatures * yoloNumDetections)

            Log.d(TAG, "YOLO buffers pre-allocated: input=${inputSize/1024}KB, output=${outputSize/1024}KB")
            true
        } catch (e: Exception) {
            Log.e(TAG, "YOLO load failed: ${e.message}")
            yoloInterpreter?.close()
            yoloInterpreter = null
            false
        }
    }

    private fun tryLoadTaskModel(modelPath: String): Boolean {
        if (!assetExists(modelPath)) return false
        return try {
            val baseOpts = BaseOptions.builder().setNumThreads(4).build()
            val opts = TaskObjectDetector.ObjectDetectorOptions.builder()
                .setBaseOptions(baseOpts)
                .setMaxResults(MOBILENET_MAX_RESULTS)
                .setScoreThreshold(MOBILENET_SCORE_THRESH)
                .build()
            taskDetector = TaskObjectDetector.createFromFileAndOptions(context, modelPath, opts)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Task model load failed for $modelPath: ${e.message}")
            false
        }
    }

    private fun loadModelFile(modelPath: String): MappedByteBuffer {
        val fd = context.assets.openFd(modelPath)
        val inputStream = FileInputStream(fd.fileDescriptor)
        val fileChannel = inputStream.channel
        return fileChannel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
    }

    private fun assetExists(path: String): Boolean {
        return try { context.assets.open(path).use { true } }
        catch (e: Exception) { false }
    }

    // ════════════════════════════════════════════════════════════
    //  INFERENCE (PUBLIC API)
    // ════════════════════════════════════════════════════════════

    suspend fun detectObjects(bitmap: Bitmap): List<DetectedObject> = withContext(Dispatchers.Default) {
        return@withContext if (isYoloMode) detectYolo(bitmap) else detectMobileNet(bitmap)
    }

    // ════════════════════════════════════════════════════════════
    //  YOLO v8 INFERENCE ENGINE
    // ════════════════════════════════════════════════════════════

    private fun detectYolo(bitmap: Bitmap): List<DetectedObject> {
        val interpreter = yoloInterpreter ?: return emptyList()
        val inputBuf = yoloInputBuffer ?: return emptyList()
        val outputBuf = yoloOutputBuffer ?: return emptyList()

        try {
            val startTime = System.currentTimeMillis()

            // Step 1: Verify and log model input specs
            val inputTensor = interpreter.getInputTensor(0)
            // Log.d(TAG, "YOLO Interpreter Check: shape=${inputTensor.shape().contentToString()}, type=${inputTensor.dataType()}")

            // Step 2: Manual extraction supporting FLOAT32/UINT8
            val scaledBitmap = Bitmap.createScaledBitmap(bitmap, yoloInputSize, yoloInputSize, true)
            scaledBitmap.getPixels(yoloPixelArray!!, 0, scaledBitmap.width, 0, 0, scaledBitmap.width, scaledBitmap.height)
            
            inputBuf.rewind()
            if (isYoloFloat32) {
                for (pixel in yoloPixelArray!!) {
                    inputBuf.putFloat(((pixel shr 16) and 0xFF) / 255.0f) // R
                    inputBuf.putFloat(((pixel shr 8) and 0xFF) / 255.0f)  // G
                    inputBuf.putFloat((pixel and 0xFF) / 255.0f)          // B
                }

                // DIAG 4 — Input tensor normalization check
                // Reads back the first 30 floats (10 pixels × 3 channels) after fill.
                // Expected: min ≈ 0.0, max ≈ 0.5–1.0 for a normal scene.
                // If min=0 AND max=0 → bitmap was black, getPixels() failed, or wrong format.
                // If max > 1.0 → normalization is broken.
                // Filter: adb logcat -s YOLO_INPUT
                inputBuf.rewind()
                val sampleSize = minOf(30, inputBuf.limit() / 4)
                var inputMin = Float.MAX_VALUE
                var inputMax = Float.MIN_VALUE
                for (i in 0 until sampleSize) {
                    val v = inputBuf.getFloat()
                    if (v < inputMin) inputMin = v
                    if (v > inputMax) inputMax = v
                }
                Log.d("YOLO_INPUT", "Input tensor sample (first ${sampleSize/3} pixels): min=${"%.4f".format(inputMin)} max=${"%.4f".format(inputMax)}")
                if (inputMin == 0f && inputMax == 0f) Log.e("YOLO_INPUT", "ALL ZEROS — black frame going into model. Check bitmap conversion upstream.")
                if (inputMax > 1.01f) Log.e("YOLO_INPUT", "NORMALIZATION BROKEN — max=$inputMax expected ≤1.0")
                inputBuf.rewind()
            } else {
                for (pixel in yoloPixelArray!!) {
                    inputBuf.put(((pixel shr 16) and 0xFF).toByte()) // R
                    inputBuf.put(((pixel shr 8) and 0xFF).toByte())  // G
                    inputBuf.put((pixel and 0xFF).toByte())          // B
                }
            }
            inputBuf.rewind()

            // Step 3: Run inference 
            outputBuf.rewind()
            try {
                interpreter.run(inputBuf, outputBuf)
            } catch (e: Exception) {
                Log.e(TAG, "Critical inference crash: ${e.message}")
                return emptyList()
            }
            outputBuf.rewind()

            val inferenceMs = System.currentTimeMillis() - startTime

            // Step 3: Parse raw output into detections
            val parseResult = parseYoloOutputBuffer(outputBuf)
            val candidates = parseResult.detections

            // PHASE 8: STABILIZE PRODUCTION BUILD
            Log.d(TAG, "YOLO Detections (Pre-NMS): ${candidates.size}")

            // Restore Non-Maximum Suppression to eliminate overlapping boxes
            var filtered = nonMaxSuppression(candidates, YOLO_IOU_THRESHOLD)
            
            // Apply strict confidence threshold and strictly limit to top 5 outputs
            val finalDetections = filtered.filter { it.confidence >= YOLO_CONF_THRESHOLD }
                .sortedByDescending { it.confidence }
                .take(5)

            Log.d(TAG, "YOLO Detections (Post-filter): ${finalDetections.size}")

            // PHASE 6: DEBUG VISUALIZATION SUPPORT
            finalDetections.forEach { det ->
                Log.d(TAG, String.format(java.util.Locale.US, "TOP_DETECTION: label=%s, conf=%.2f, bbox=%s", det.label, det.confidence, det.boundingBox.toString()))
            }

            // 🔴 7. Logging Improvements
            val maxConf = finalDetections.maxOfOrNull { it.confidence } ?: 0f
            Log.d(TAG, "INFERENCE REPORT | Time: ${inferenceMs}ms | Detections: ${finalDetections.size} | Max Confidence: ${maxConf}")

            return finalDetections

        } catch (e: Exception) {
            Log.e(TAG, "YOLO inference failed: ${e.message}", e)
            return emptyList()
        }
    }

    // Preprocessing natively done via ImageProcessor, deleted manual buffer copying loop


    /**
     * Parses the flat output ByteBuffer handling both possible YOLOv8 layouts:
     *
     * Transposed [1, 84, 8400]:
     *   Memory layout: for each feature f (0..83), then for each detection d (0..8399)
     *   Access: value[f][d] = buffer[(f * numDetections + d) * 4]
     *
     * Standard [1, 8400, 84]:
     *   Memory layout: for each detection d (0..8399), then for each feature f (0..83)
     *   Access: value[d][f] = buffer[(d * numFeatures + f) * 4]
     */
    private fun parseYoloOutputBuffer(buffer: ByteBuffer): YoloParseResult {
        val candidates = mutableListOf<DetectedObject>()
        val data = yoloFloatData ?: return YoloParseResult(emptyList(), 0f, 0f, 0f, null)
        val floatBuffer = buffer.asFloatBuffer()
        
        // 🔴 2. Output Validation Failsafe
        if (floatBuffer.capacity() < data.size) {
            Log.e(TAG, "FATAL: Output tensor validation failed! Expected >= ${data.size}, got ${floatBuffer.capacity()}")
            return YoloParseResult(emptyList(), 0f, 0f, 0f, null)
        }
        
        floatBuffer.rewind()
        floatBuffer.get(data)

        // --- FORCE DEBUG OUTPUT ---
        val maxVal = data.maxOrNull() ?: 0f
        Log.d("YOLO_DEBUG", "maxVal=$maxVal")
        Log.d(TAG, "YOLO_RAW_OUTPUT_MAX_VAL: $maxVal")

        // First 20 items to verify normalization worked
        val first20 = data.take(20).joinToString(", ") { "%.4f".format(it) }
        Log.d(TAG, "YOLO_RAW_OUTPUT (first 20): [$first20]")

        var maxObjectness = 0f
        var maxClassProbability = 0f
        var maxFinalConfidence = 0f
        var topDetection: DetectedObject? = null

        for (d in 0 until yoloNumDetections) {
            val cx = readYoloValue(data, d, 0)
            val cy = readYoloValue(data, d, 1)
            val w = readYoloValue(data, d, 2)
            val h = readYoloValue(data, d, 3)

            if (!cx.isFinite() || !cy.isFinite() || !w.isFinite() || !h.isFinite()) continue
            if (w <= 0f || h <= 0f) continue

            // PHASE 3: DYNAMIC PARSER
            val objectness = if (yoloHasObjectness) readYoloValue(data, d, 4).coerceIn(0f, 1f) else 1.0f
            if (objectness > maxObjectness) maxObjectness = objectness

            var maxClassScore = 0f
            var maxClassIdx = 0
            for (c in 0 until yoloParsedClassCount) {
                val score = readYoloValue(data, d, c + yoloClassStartIndex)
                if (score > maxClassScore) {
                    maxClassScore = score
                    maxClassIdx = c
                }
            }
            val classProbability = maxClassScore.coerceIn(0f, 1f)
            if (classProbability > maxClassProbability) maxClassProbability = classProbability

            val confidence = (objectness * classProbability).coerceIn(0f, 1f)
            if (confidence > maxFinalConfidence) maxFinalConfidence = confidence

            // PHASE 5: BOUNDING BOX FIX (Clamp 0-1 and scale properly)
            val isNormalizedOutput = cx <= 1.5f && cy <= 1.5f && w <= 1.5f && h <= 1.5f
            
            var x1 = if (isNormalizedOutput) cx - (w / 2f) else (cx - (w / 2f)) / yoloInputSize
            var y1 = if (isNormalizedOutput) cy - (h / 2f) else (cy - (h / 2f)) / yoloInputSize
            var x2 = if (isNormalizedOutput) cx + (w / 2f) else (cx + (w / 2f)) / yoloInputSize
            var y2 = if (isNormalizedOutput) cy + (h / 2f) else (cy + (h / 2f)) / yoloInputSize

            x1 = x1.coerceIn(0f, 1f)
            y1 = y1.coerceIn(0f, 1f)
            x2 = x2.coerceIn(0f, 1f)
            y2 = y2.coerceIn(0f, 1f)

            if (x2 <= x1 || y2 <= y1) continue
            
            // 4. Filter small bounding boxes (less than 5% of the frame)
            if ((x2 - x1) < 0.05f || (y2 - y1) < 0.05f) continue

            val label = if (maxClassIdx in COCO_LABELS.indices) {
                COCO_LABELS[maxClassIdx]
            } else {
                "class_$maxClassIdx"
            }
            val candidate = DetectedObject(
                id = d,
                label = label,
                confidence = confidence,
                boundingBox = RectF(x1, y1, x2, y2),
                distance = -1f
            )

            candidates.add(candidate)
            if (topDetection == null || candidate.confidence > topDetection.confidence) {
                topDetection = candidate
            }
        }

        // STEP 1: FORCE RAW OUTPUT DEBUG
        Log.d(TAG, String.format(
            java.util.Locale.US,
            "YOLO_DEBUG:\nmaxObj=%.2f\nmaxCls=%.2f\nmaxFinal=%.2f\nrawDetections=%d",
            maxObjectness, maxClassProbability, maxFinalConfidence, yoloNumDetections
        ))

        return YoloParseResult(
            detections = candidates,
            maxObjectness = maxObjectness,
            maxClassProbability = maxClassProbability,
            maxFinalConfidence = maxFinalConfidence,
            topDetection = topDetection
        )
    }

    private fun readYoloValue(data: FloatArray, detectionIndex: Int, featureIndex: Int): Float {
        return if (yoloOutputIsTransposed) {
            data[featureIndex * yoloNumDetections + detectionIndex]
        } else {
            data[detectionIndex * yoloNumFeatures + featureIndex]
        }
    }

    private data class YoloParseResult(
        val detections: List<DetectedObject>,
        val maxObjectness: Float,
        val maxClassProbability: Float,
        val maxFinalConfidence: Float,
        val topDetection: DetectedObject?
    )

    // ════════════════════════════════════════════════════════════
    //  NON-MAXIMUM SUPPRESSION
    // ════════════════════════════════════════════════════════════

    private fun nonMaxSuppression(
        detections: List<DetectedObject>,
        iouThreshold: Float
    ): List<DetectedObject> {
        if (detections.isEmpty()) return emptyList()

        val sorted = detections.sortedByDescending { it.confidence }
        val selected = mutableListOf<DetectedObject>()
        val active = BooleanArray(sorted.size) { true }

        for (i in sorted.indices) {
            if (!active[i]) continue
            selected.add(sorted[i])

            for (j in i + 1 until sorted.size) {
                if (!active[j]) continue
                if (computeIoU(sorted[i].boundingBox, sorted[j].boundingBox) > iouThreshold) {
                    active[j] = false
                }
            }
        }

        return selected
    }

    private fun computeIoU(a: RectF, b: RectF): Float {
        val iLeft   = maxOf(a.left, b.left)
        val iTop    = maxOf(a.top, b.top)
        val iRight  = minOf(a.right, b.right)
        val iBottom = minOf(a.bottom, b.bottom)

        val iArea = maxOf(0f, iRight - iLeft) * maxOf(0f, iBottom - iTop)
        val aArea = (a.right - a.left) * (a.bottom - a.top)
        val bArea = (b.right - b.left) * (b.bottom - b.top)
        val uArea = aArea + bArea - iArea

        return if (uArea > 0f) iArea / uArea else 0f
    }

    // ════════════════════════════════════════════════════════════
    //  MOBILENET FALLBACK ENGINE
    // ════════════════════════════════════════════════════════════

    private fun detectMobileNet(bitmap: Bitmap): List<DetectedObject> {
        val detector = taskDetector ?: return emptyList()

        return try {
            val startTime = System.currentTimeMillis()
            val tensorImage = TensorImage.fromBitmap(bitmap)
            val results = detector.detect(tensorImage)
            val inferenceMs = System.currentTimeMillis() - startTime

            val mapped = results.mapIndexedNotNull { index, detection ->
                val category = detection.categories.firstOrNull()
                val label = category?.label ?: "unknown"
                val score = category?.score ?: 0f

                val normBox = RectF(
                    detection.boundingBox.left / bitmap.width,
                    detection.boundingBox.top / bitmap.height,
                    detection.boundingBox.right / bitmap.width,
                    detection.boundingBox.bottom / bitmap.height
                )
                DetectedObject(id = index, label = label, confidence = score,
                    boundingBox = normBox, distance = -1f)
            }

            Log.d(TAG, "MobileNet: ${inferenceMs}ms | detections=${mapped.size}")
            mapped
        } catch (e: Exception) {
            Log.e(TAG, "MobileNet inference failed: ${e.message}")
            emptyList()
        }
    }

    // ════════════════════════════════════════════════════════════
    //  LIFECYCLE
    // ════════════════════════════════════════════════════════════

    fun close() {
        yoloInterpreter?.close()
        yoloInterpreter = null
        taskDetector?.close()
        taskDetector = null
        Log.d(TAG, "ObjectDetector resources released.")
    }
}
