# Hybrid APK Builder (milestone 1 — WRITTEN, NOT COMPILED OR RUN)
Nothing here has been built or tested; the authoring sandbox has no Android SDK/network.

## Build the app
1. Open in Android Studio (Koala+), let it sync. If no wrapper: run `gradle wrapper --gradle-version 8.3` once (needs a local Gradle; Android Studio can also generate it). This project targets Gradle 8.3 + AGP 8.2.2 + JDK 17.
2. `./gradlew assembleDebug`, install the APK.

## One-time device setup (Termux engine)
1. Install Termux (F-Droid/GitHub build) and run: `pkg install openjdk-17 gradle` and `termux-setup-storage`.
2. `echo "allow-external-apps=true" >> ~/.termux/termux.properties`, then restart Termux.
3. Grant this app "Run commands in Termux environment" permission (App info > Permissions) and "All files access".
4. Android SDK inside Termux is required (ANDROID_HOME, and an ARM-compatible aapt2 — set `android.aapt2FromMavenOverride` in the project's gradle.properties). Stock AGP's aapt2 will fail on-device.

## Milestone-1 flow
Import ZIP -> detection -> compatibility verdict -> pick Gradle (wrapper or downloaded) -> Build -> live log -> artifacts -> Install/Share.

## Known gaps
- Room/DataStore (build history, saved settings), file browser, dependency cache manager, task detection (`gradle tasks`), JDK auto-detection: not implemented yet.
- Embedded engine is implemented but UNTESTED: needs user-supplied aarch64 JDK, SDK tree and ARM aapt2 (Runtime tab; SHA-256 is verified against a pasted or published hash, otherwise shown for your confirmation); targetSdk=28 so exec from app data works (no Play Store). Reports Unsupported if any precondition (incl. executing java) fails.
- Compatibility tables are from memory: verify against official docs.
- GitHub engine: intentionally empty.
