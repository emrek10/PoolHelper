# 🎱 PoolHelper — Real-Time Computer Vision Trajectory Overlay

![Android](https://img.shields.io/badge/Platform-Android%208.0%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Language-Kotlin-7F52FF?logo=kotlin&logoColor=white)
![OpenCV](https://img.shields.io/badge/CV-OpenCV%204.9.0-5C3EE8?logo=opencv&logoColor=white)
![CI](https://img.shields.io/badge/Build-GitHub%20Actions-2088FF?logo=github-actions&logoColor=white)

**PoolHelper** is a lightweight, non-intrusive Android computer vision tool that captures the screen in real time, detects billiard table geometry, balls, and aim vectors using **OpenCV**, and renders analytical trajectory predictions on a transparent click-through overlay.

Built purely with external screen capture (`MediaProjection`) and Android `WindowManager` APIs—requiring **no root access** and **zero memory/binary modification**.

---

## ✨ Key Features

* **Real-Time Ball & Cue Line Detection:** Uses OpenCV `HoughCircles` and `HoughLinesP` with dynamic resolution scaling to detect the cue ball, target balls, and aim vector.
* **Ghost Ball Collision Physics:** Calculates exact ray-circle intersections to render the ghost ball impact point and the target ball's post-collision trajectory.
* **Cue Ball Deflection (Scratch Prevention):** Computes the 90° tangent deflection line (dashed magenta) to predict where the cue ball will travel after impact.
* **Pocket Lock-On Detection:** Automatically detects when a target ball's trajectory aligns with any of the 6 pockets and highlights the pocket with a lock-on ring.
* **Multi-Bounce Bank Shots:** Simulates up to 2 cushion reflections for bank shots and calculates secondary ball collisions after rebounds.
* **Floating Control Bar & Calibration:** Includes a minimal on-screen toolbar to toggle visibility (`GİZLE`/`AÇ`), display the table ROI calibration box (`KUTU`), or terminate the service (`X`).
* **Automated Cloud Builds:** Configured with GitHub Actions to compile debug APKs automatically on every push.

---

## 🛠️ Tech Stack & Architecture

| Component | Technology | Purpose |
| :--- | :--- | :--- |
| **Core Language** | Kotlin (JVM 17) | Android application & foreground service |
| **Screen Capture** | `MediaProjection` + `ImageReader` | Real-time frame extraction without root |
| **Computer Vision** | OpenCV Android SDK (`4.9.0`) | Ball detection, color masking, line extraction |
| **Rendering** | Android `Canvas` + `WindowManager` | Click-through (`FLAG_NOT_TOUCHABLE`) HUD overlay |
| **CI/CD** | GitHub Actions + Gradle 8.5 | Automated cloud APK compilation |

---

## 🚀 Building & Installation

### Option 1: Download from GitHub Actions (No PC Setup)
1. Go to the **Actions** tab in this repository.
2. Select the latest successful **Android APK Build** workflow run.
3. Download the `PoolHelper-APK` artifact, extract the `.zip`, and install `app-debug.apk` on your Android device (Android 8.0+).

### Option 2: Build Locally
```bash
git clone [https://github.com/emrek10/PoolHelper.git](https://github.com/emrek10/PoolHelper.git)
cd PoolHelper
gradle assembleDebug
The compiled APK will be generated at app/build/outputs/apk/debug/app-debug.apk.

📱 Usage
Open PoolHelper and tap Start.

Grant the "Display over other apps" (SYSTEM_ALERT_WINDOW) permission.

Tap Start again and approve the Screen Capture prompt.

Launch your offline/practice billiard game in landscape mode.

Use the top-left floating bar to toggle the overlay or verify table boundaries with the calibration box.

⚠️ Disclaimer
This project is developed strictly for educational purposes, computer vision research, and offline/practice mode experimentation. It does not read, inject, or modify any game memory or files.
