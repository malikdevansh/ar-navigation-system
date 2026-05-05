# 🧭 AR Navigation System
> Real-Time Assistive Navigation powered by ARCore, YOLOv8, and Predictive AI.

[![Kotlin](https://img.shields.io/badge/Kotlin-1.9.0-blue.svg?logo=kotlin)](https://kotlinlang.org)
[![TensorFlow Lite](https://img.shields.io/badge/TensorFlow%20Lite-YOLOv8-orange.svg?logo=tensorflow)](https://www.tensorflow.org/lite)
[![ARCore](https://img.shields.io/badge/ARCore-SceneView-green.svg?logo=google)](https://developers.google.com/ar)
[![Platform](https://img.shields.io/badge/Platform-Android_8.0+-3DDC84.svg?logo=android)](https://developer.android.com)

---

## 👁️ Visual Overview

Our system continuously ingests real-world camera frames, processes them through a highly optimized YOLOv8 neural network, and dynamically projects augmented reality directional guidance onto the user's physical environment.

**Core Pipeline Flow:**
`CameraX Feed` ➔ `OpenCV Preprocessing` ➔ `YOLOv8 Inference` ➔ `Temporal Stability Engine` ➔ `Predictive Pathing` ➔ `SceneView AR Render`

---

## ✨ Key Features

- **Predictive Navigation Engine:** Shifts from reactive dodging to proactive path generation. It foresees obstructions before the user reaches them.
- **Real-Time Edge Inference:** Optimized INT8/FP32 quantization allows high-speed YOLOv8 execution entirely on-device.
- **Immersive AR Guidance:** Utilizes ARCore's deep environmental understanding to anchor directional arrows firmly to the physical plane.
- **Multimodal Feedback:** Seamlessly merges haptic pulses, voice synthesis, and visual AR markers to ensure absolute user awareness.
- **Safety-First Override:** Hard-coded fail-safes immediately trigger STOP conditions when high-confidence collision vectors are detected.

---

## 🏛️ System Architecture

The architecture enforces a strict unidirectional data flow to guarantee temporal stability and eliminate race conditions in the rendering loop.

```text
[ Sensor Layer ]        [ Intelligence Layer ]            [ Action Layer ]

 CameraX Feed   ─────►  YOLOv8 + OpenCV Filter   ─────►   DecisionEngine
                          │                                 │
                          ▼                                 ▼
                     Frame Queue                       NavigationEngine
                          │                                 │
                          ▼                                 ▼
 ARCore Plane   ─────►  SceneView Anchor         ─────►   Voice & UI
```

- **Single Source of Truth:** The `NavigationEngine` governs all state mutations and trajectory vectors.
- **Temporal Stability:** Applies Kalman-like smoothing across sequential frames to eliminate jitter and flickering AR nodes.
- **Fail-Safe Logic:** Bypasses standard navigation queues to execute immediate system halts when collision parameters are met.

---

## ⚙️ Tech Stack

| Layer | Technology | Purpose |
|-------|------------|---------|
| **Core Language** | Kotlin | Type-safe, concurrent execution |
| **Vision Intake** | CameraX | Low-latency camera lifecycle management |
| **Preprocessing** | OpenCV | Image normalization and tensor preparation |
| **Intelligence** | TensorFlow Lite | Edge-based YOLO model inference |
| **Augmented Reality** | ARCore (SceneView)| Plane detection, tracking, and 3D rendering |
| **State Management**| Coroutines & Flow | Asynchronous signal propagation |

---

## 🚀 Installation Guide

> **Note:** Emulators do not support the required AR hardware layer. A physical Android device is mandatory.

1. **Clone the repository:**
   ```bash
   git clone https://github.com/malikdevansh/ar-navigation-system.git
   cd ar-navigation-system
   ```
2. **Open the project:**
   Launch Android Studio, select **File > Open**, and navigate to the cloned directory.
3. **Sync Dependencies:**
   Allow Gradle to sync and download the required ARCore and TensorFlow Lite binaries.
4. **Deploy:**
   Connect a physical Android device (Android 8.0+) via USB debugging and click **Run**.

---

## 🧠 System Behavior

The intelligence engine handles complex real-world variables autonomously:

- **Obstacle Detection:** Dynamically maps identified objects into a 3D coordinate space relative to the camera matrix.
- **Path Blocking:** Evaluates bounding box intersections against the projected AR trajectory to determine path viability.
- **Scanning Mode:** If the environment loses tracking or feature points, the system safely halts guidance and instructs the user to pan their device.
- **STOP Conditions:** Triggers immediate halt commands if a fast-approaching dynamic object (e.g., person, vehicle) breaches the safety radius.

---

## ⚡ Performance & Optimization

- **Inference Pacing:** Frames are decoupled from the display refresh rate. The ML pipeline operates asynchronously, dropping stale frames to prevent memory bloat.
- **Hardware Acceleration:** TFLite delegates to the GPU/NNAPI whenever supported by the SoC, maintaining an optimal thermal envelope.
- **Memory Pooling:** Reuses Bitmap and Tensor buffers to minimize Garbage Collection (GC) stutters during active navigation.

---

## 🛡️ Reliability Engineering

- **Watchdog Resets:** Automatically restarts the ML inference loop if a timeout exception occurs, preserving the AR session.
- **Tracking Dropout Recovery:** ARCore's concurrent odometry re-establishes plane anchors natively without resetting user progress.
- **Motion Gating:** Aggressive device motion (e.g., sudden shaking) suspends inference temporarily to prevent hallucinated detections from motion blur.

---

## 📁 Project Structure

```text
app/src/main/java/com/navigationapp/
 ├── ar/                  # SceneView configuration, plane visualization, anchoring
 ├── ml/                  # YOLOv8 TFLite initialization, FramePreprocessor, ObjectDetector
 ├── navigation/          # NavigationEngine, IndoorPositioning, temporal smoothing
 ├── domain/              # DecisionEngine, Path generation use-cases
 ├── feedback/            # Haptic and Voice synthesizer orchestrators
 └── ui/                  # Activities, ViewModels, and UI overlay bindings
```

---

## 🔮 Future Improvements

- [ ] **LiDAR Integration:** Enhance depth estimation on supported devices for millimeter accuracy.
- [ ] **Cloud Offloading:** Hybrid architecture to stream dense computation to an edge server when latency permits.
- [ ] **Semantic Segmentation:** Move beyond bounding boxes to full pixel-wise understanding of walkable terrain.

---

## 📝 Author & License

Built with precision by **[Your Name]**.

Released under the [MIT License](LICENSE).
