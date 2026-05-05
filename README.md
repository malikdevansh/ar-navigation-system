# AR Navigation System (Real-Time Assistive Navigation using AR + YOLO)

## Features
- Real-time object detection (YOLOv8)
- AR-based directional guidance
- Predictive obstacle avoidance
- Voice + visual navigation feedback
- Cross-device performance optimizations

## Tech Stack
- Kotlin
- CameraX
- ARCore (SceneView)
- TensorFlow Lite
- OpenCV

## Requirements
- Android 8+
- ARCore supported device
- Camera permission

## Setup Instructions
1. Clone the repository:
   ```bash
   git clone <repo>
   ```
2. Open in Android Studio
3. Sync Gradle
4. Run on a physical device (Emulators do not fully support ARCore or CameraX features)

## Architecture
```
CameraX → Preprocessing → YOLO → DecisionEngine → NavigationEngine → UI/Voice
```
