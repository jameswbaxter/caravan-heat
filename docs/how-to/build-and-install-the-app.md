---
id: AH-HOW-build-and-install-the-app
title: "Build and install the app"
status: current
status_since: 2026-12-26
summary: "Build the Caravan Heat APK on Linux, run its tests, and install it on a phone over wireless adb."
last_verified: 2026-12-26
---

# Build and install the app

## Before you start

- A JDK 21 that includes `javac`, for example a Temurin build under `~/.jdks/`.
- The Android SDK with `platforms;android-35`, for example under `~/Android/Sdk`.
- `adb`, and a phone on Android 12 or later with **Developer options → Wireless debugging** on and paired with this computer.

## Steps

1. Point the build at the SDK:

   ```sh
   cd android
   echo "sdk.dir=$HOME/Android/Sdk" > local.properties
   ```

2. Run the tests and build the APK:

   ```sh
   JAVA_HOME=$(ls -d ~/.jdks/jdk-21*) ./gradlew testDebugUnitTest assembleDebug
   ```

3. Connect, using the IP address and port at the top of the phone's **Wireless debugging** screen. The port changes each time wireless debugging restarts:

   ```sh
   adb connect 192.168.1.50:41234
   ```

4. Install:

   ```sh
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

## How to know it worked

- Step 2 ends with `BUILD SUCCESSFUL`.
- Step 4 prints `Success`, and **Caravan Heat** is in the phone's app list.

Next: [make the first live run](make-the-first-live-run.md).
