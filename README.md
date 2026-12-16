# Hybrid APK Builder (v0.3.0)

On-device APK/AAB builder for Android. Nothing here has been built or tested in this sandbox (no Android SDK).

## Features (v0.2)

- **Import ZIP** or **Open folder** (SAF DocumentTree)
- Project detection: AGP version, Gradle wrapper, multi-module list
- **Module selector** — pick which app module to build
- Compatibility verdict (AGP ↔ Gradle ↔ JDK)
- Engine: **Embedded** (on-device JDK/SDK/aapt2). Termux support was removed in v0.3.0
- Gradle download + SHA-256 verify, with **progress bar**
- Runtime (JDK/SDK/aapt2) download + hash verify, with **progress bar**
- Live build log with **Copy** and **Share** buttons
- Artifacts: Install / Share / Delete
- **Build history** (Room) — success/fail, duration, errors
- **Settings persistence** (DataStore) — engine, Gradle, JAVA_HOME, offline, theme
- **Theme**: System / Light / Dark + Material You dynamic color (API 31+)

## Tabs

Build · Gradle · Runtime · Artifacts · History · Settings

## Build the app

1. Open in Android Studio (Koala+), let it sync. If no wrapper: run `gradle wrapper --gradle-version 8.3` once.
2. Project targets Gradle 8.7 + AGP 8.5.2 + JDK 17 + Android SDK Platform 34 + Build Tools 34.0.0 + KSP for Room.
3. `./gradlew assembleDebug`, install the APK.

## On-device setup (no Termux needed)
1. Open the **Runtime** tab and install, with URL + SHA-256: an Android/aarch64 JDK 17, an Android SDK tree (platforms + build-tools), and an ARM aapt2.
2. The JDK is executed once to detect its version (shown on the Build tab).
3. Import a project ZIP / folder, pick module + task, tap Build.
Projects, Gradle and the toolchain live in app-private storage: no storage permission is needed.

## Foreground build service
Builds are owned by `BuildRunner` (process-wide) and kept alive by `BuildService` (foreground notification with Cancel, partial wake lock up to 3 h). Closing the UI does not stop a build.

## Known gaps / next

- Dependency cache manager
- `gradle tasks` live detection
- JDK auto-detection
- GitHub remote engine (empty stub)
- Embedded engine still untested on device
- Compatibility tables from memory — verify against official docs

## v0.2.1 fixes
- Settings load once at start (no more overwrite while typing); writes are debounced.
- Artifact delete now refreshes the list.
- Download-confirm card only on the Runtime tab.
- RUN_COMMAND permission requested at runtime; Termux engine reports it clearly if missing.
- Folder import is a snapshot copy; skips build/, .git, .gradle, .idea.
- CI installs Android SDK Platform 34 + Build Tools 34.0.0 explicitly and uses Gradle 8.7 / AGP 8.5.2.

## v0.3.0
- Added foreground service + process-wide BuildRunner (builds survive closing the UI).
- Removed the Termux engine, permission and UI; workspace moved to app-private storage (no All-files-access).
- JDK auto-detected by executing it; manual JAVA_HOME/JDK fields removed.
- Not yet verified on a device: everything above is untested.
