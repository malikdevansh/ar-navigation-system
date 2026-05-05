package com.navigationapp.domain.usecases

/**
 * ModelUpdateUseCase
 * ───────────────────
 * Manages switching between TFLite models at runtime.
 *
 * ══════════════════════════════════════════════════════════
 * HOW TO PLUG IN A CUSTOM TRAINED MODEL
 * ══════════════════════════════════════════════════════════
 *
 * STEP 1 — Train your model
 * ─────────────────────────
 *   Option A: TensorFlow Object Detection API (recommended)
 *     - Use EfficientDet-Lite or MobileNetV2 SSD backbone
 *     - Train on your custom dataset (annotate with LabelImg)
 *     - Export: `python export_tflite_graph.py`
 *
 *   Option B: YOLOv8 (Ultralytics)
 *     - `yolo export model=yolov8n.pt format=tflite`
 *     - Produces a quantized INT8 or FP32 .tflite file
 *
 *   Option C: PyTorch → ONNX → TFLite
 *     - `torch.onnx.export(model, ...)`
 *     - `onnx-tf convert`
 *     - `tflite_convert --saved_model_dir=...`
 *
 * STEP 2 — Add model to project
 * ──────────────────────────────
 *   Place your .tflite file in:
 *     app/src/main/assets/models/your_model.tflite
 *
 *   Place your labels file in:
 *     app/src/main/assets/models/your_labels.txt
 *   Format: one label per line, index matching model output
 *
 * STEP 3 — Update ObjectDetector.kt constants
 * ─────────────────────────────────────────────
 *   companion object {
 *       private const val MODEL_FILE  = "models/your_model.tflite"
 *       private const val LABELS_FILE = "models/your_labels.txt"
 *       private const val INPUT_SIZE  = 320  // Match your model's input
 *   }
 *
 *   If your model uses INT8 quantization, update NormalizeOp:
 *     .add(NormalizeOp(127.5f, 127.5f))  // maps [0,255] → [-1,1]
 *
 * STEP 4 — Adjust output tensor parsing
 * ──────────────────────────────────────
 *   Different architectures have different output layouts:
 *
 *   SSD/MobileNet (default):
 *     [locations, classes, scores, num_detections]
 *
 *   YOLOv8 TFLite:
 *     Single tensor [1, 84, N] where 84 = 4 box coords + 80 COCO classes
 *     You must transpose and decode this manually.
 *     See YoloOutputDecoder below.
 *
 *   EfficientDet:
 *     Similar to SSD but may have 5th output for anchors.
 *
 * STEP 5 — Quantization notes
 * ────────────────────────────
 *   INT8 quantized models (~4x smaller, ~2x faster on NNAPI):
 *     options.setUseNNAPI(true)    // Qualcomm/Samsung NPU
 *     options.addDelegate(NnApiDelegate())
 *
 *   FP16 models (balance of size + accuracy):
 *     GPU delegate handles FP16 natively.
 *
 * STEP 6 — Real-world deployment checklist
 * ─────────────────────────────────────────
 *   ✅ Test on target device family (not just emulator)
 *   ✅ Profile with Android Profiler → CPU/GPU timeline
 *   ✅ Verify inference time < 100ms at target FPS
 *   ✅ Check memory usage: model + input buffer + output buffers
 *   ✅ Validate mAP on validation set before shipping
 *   ✅ Handle edge cases: dark corridors, motion blur, glare
 *   ✅ Consider model versioning: store version in assets/model_info.json
 * ══════════════════════════════════════════════════════════
 */
class ModelUpdateUseCase {

    /**
     * Returns info about the currently loaded model.
     * In production: read from assets/model_info.json
     */
    fun getCurrentModelInfo(): ModelInfo {
        return ModelInfo(
            name        = "MobileNet SSD v2 COCO (subset)",
            version     = "1.0.0",
            inputSize   = 300,
            quantized   = false,
            classes     = listOf("person", "chair", "door", "stairs", "wall"),
            mAP50       = 0.72f
        )
    }

    data class ModelInfo(
        val name: String,
        val version: String,
        val inputSize: Int,
        val quantized: Boolean,
        val classes: List<String>,
        val mAP50: Float   // Mean Average Precision at IoU=0.5
    )
}


/**
 * YoloOutputDecoder
 * ─────────────────
 * Example decoder for YOLOv8 TFLite output format.
 * YOLOv8 outputs a single [1, 84, 8400] tensor (for 640×640 input).
 *
 * Columns: [cx, cy, w, h, class0_score, class1_score, ..., class79_score]
 * Rows: 8400 anchor-free grid cells
 *
 * Usage: Replace ObjectDetector.parseDetections() when using YOLO models.
 */
object YoloOutputDecoder {

    fun decode(
        output: Array<Array<FloatArray>>,  // [1, 84, 8400]
        confidenceThreshold: Float = 0.4f,
        imageWidth: Int,
        imageHeight: Int,
        labelNames: List<String>
    ): List<com.navigationapp.domain.model.DetectedObject> {

        val results = mutableListOf<com.navigationapp.domain.model.DetectedObject>()
        val predictions = output[0]  // [84, 8400]

        val numAnchors = predictions[0].size  // 8400

        for (i in 0 until numAnchors) {
            // Find highest-scoring class
            var maxScore = 0f
            var maxClassIdx = 0
            for (c in 4 until predictions.size) {
                if (predictions[c][i] > maxScore) {
                    maxScore = predictions[c][i]
                    maxClassIdx = c - 4
                }
            }

            if (maxScore < confidenceThreshold) continue

            // Decode box: YOLO outputs cx, cy, w, h (normalized 0..1)
            val cx = predictions[0][i]
            val cy = predictions[1][i]
            val bw = predictions[2][i]
            val bh = predictions[3][i]

            val left   = (cx - bw / 2f).coerceIn(0f, 1f)
            val top    = (cy - bh / 2f).coerceIn(0f, 1f)
            val right  = (cx + bw / 2f).coerceIn(0f, 1f)
            val bottom = (cy + bh / 2f).coerceIn(0f, 1f)

            val label = labelNames.getOrElse(maxClassIdx) { "unknown" }

            results.add(
                com.navigationapp.domain.model.DetectedObject(
                    id          = i,
                    label       = label,
                    confidence  = maxScore,
                    boundingBox = android.graphics.RectF(left, top, right, bottom)
                )
            )
        }

        // Apply NMS (Non-Maximum Suppression) to remove duplicate boxes
        return applyNMS(results, iouThreshold = 0.45f)
    }

    /** Simple greedy NMS implementation */
    private fun applyNMS(
        detections: List<com.navigationapp.domain.model.DetectedObject>,
        iouThreshold: Float
    ): List<com.navigationapp.domain.model.DetectedObject> {
        val sorted = detections.sortedByDescending { it.confidence }.toMutableList()
        val kept = mutableListOf<com.navigationapp.domain.model.DetectedObject>()

        while (sorted.isNotEmpty()) {
            val best = sorted.removeFirst()
            kept.add(best)
            sorted.removeAll { iou(best.boundingBox, it.boundingBox) > iouThreshold }
        }
        return kept
    }

    private fun iou(a: android.graphics.RectF, b: android.graphics.RectF): Float {
        val interLeft   = maxOf(a.left,   b.left)
        val interTop    = maxOf(a.top,    b.top)
        val interRight  = minOf(a.right,  b.right)
        val interBottom = minOf(a.bottom, b.bottom)

        val interArea = maxOf(0f, interRight - interLeft) * maxOf(0f, interBottom - interTop)
        if (interArea == 0f) return 0f

        val aArea = (a.right - a.left) * (a.bottom - a.top)
        val bArea = (b.right - b.left) * (b.bottom - b.top)
        return interArea / (aArea + bArea - interArea)
    }
}
