# ── TFLite ───────────────────────────────────────────────
-keep class org.tensorflow.** { *; }
-keep class org.tensorflow.lite.** { *; }
-keep class org.tensorflow.lite.gpu.** { *; }
-dontwarn org.tensorflow.**

# ── ARCore ───────────────────────────────────────────────
-keep class com.google.ar.** { *; }
-dontwarn com.google.ar.**

# ── SceneView ────────────────────────────────────────────
-keep class io.github.sceneview.** { *; }

# ── OpenCV ───────────────────────────────────────────────
-keep class org.opencv.** { *; }

# ── App domain models ────────────────────────────────────
-keep class com.navigationapp.domain.model.** { *; }
-keep class com.navigationapp.data.** { *; }

# ── Kotlin Coroutines ────────────────────────────────────
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}

# ── General Android ──────────────────────────────────────
-keepattributes *Annotation*
-keepattributes SourceFile,LineNumberTable
