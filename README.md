# Hybrid APK Builder (milestone 1 — experimental)

## Build the app
This project uses **JDK 17, Gradle 8.7, Android Gradle Plugin 8.6.1, Kotlin 2.0.20**, and Android SDK 34.

The repository currently does not include the Gradle Wrapper launch scripts. On a machine with Gradle 8.7 installed, build with:

```sh
gradle --version
gradle --no-daemon --stacktrace assembleDebug
```

The debug APK is created at `app/build/outputs/apk/debug/app-debug.apk`.

In Android Studio, open the repository root and allow Gradle sync. Install Android SDK Platform 34 and JDK 17.

## Milestone-1 flow
Import ZIP -> detection -> compatibility verdict -> pick Gradle -> Build -> live log -> artifacts -> Install/Share.

## Known gaps
- Room/DataStore (build history, saved settings), file browser, dependency cache manager, task detection (`gradle tasks`), JDK auto-detection: not implemented yet.
- Embedded engine is experimental and untested. It needs a compatible Android/aarch64 JDK, Android SDK tree and ARM aapt2.
- GitHub Actions builds the debug APK and uploads it as an artifact.
- Compatibility tables are a best-effort guide; verify against official documentation.
- GitHub build engine is not implemented yet.
