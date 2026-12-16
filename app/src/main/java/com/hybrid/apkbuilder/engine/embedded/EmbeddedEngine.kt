package com.hybrid.apkbuilder.engine.embedded

import android.content.Context
import com.hybrid.apkbuilder.engine.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import java.io.File

/**
 * Runs Gradle on-device with a user-installed Android/aarch64 JDK, SDK and ARM aapt2.
 * Honest behaviour: every precondition is tested (including actually executing `java -version`);
 * if anything fails the engine reports Unsupported with the reason. It never simulates success.
 */
class EmbeddedEngine(private val ctx: Context) : BuildEngine {
    override val id = "embedded"
    override val displayName = "Embedded (on-device)"
    val runtime = RuntimeManager(File(ctx.filesDir, "runtime"))
    @Volatile private var proc: Process? = null
    private val errRe = Regex("""(?i)\b(error|FAILED|exception)\b|^e: """)

    private fun gradleUserHome() = File(ctx.filesDir, "gradle-user-home").also { it.mkdirs() }

    private fun javaMajor(javaHome: File): Result<Int> = runCatching {
        val p = ProcessBuilder(File(javaHome, "bin/java").path, "-version").redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText(); p.waitFor()
        Regex("""version "(\d+)(?:\.(\d+))?""").find(out)?.let { m ->
            val a = m.groupValues[1].toInt(); if (a == 1) m.groupValues[2].toInt() else a
        } ?: error("Unrecognised java -version output: ${out.take(200)}")
    }

    /** Runs `java -version` for real; null if no JDK or it cannot execute. */
    fun detectJdkMajor(): Int? = runtime.javaHome()?.let { javaMajor(it).getOrNull() }

    /** Human-readable diagnosis shown in the Runtime tab and build screen. */
    fun jdkDiagnostic(): String {
        val home = runtime.javaHome()
            ?: return "No JDK found. Install an Android-compatible ARM64 JDK archive (not a desktop Linux JDK)."
        val java = File(home, "bin/java")
        if (!java.isFile) return "JDK folder found at ${home.path}, but bin/java is missing."
        if (!java.canExecute()) java.setExecutable(true, false)
        return javaMajor(home).fold(
            { "Working JDK $it detected at ${home.path}." },
            { error ->
                val detail = error.message ?: error.javaClass.simpleName
                "JDK files found at ${home.path}, but Android cannot run bin/java: $detail. A Linux ARM64 Temurin archive uses Linux system libraries and is not an Android runtime. Install an Android/Bionic-compatible ARM64 JDK."
            }
        )
    }

    private fun preflight(): String? {
        val jh = runtime.javaHome() ?: return "No JDK installed (Runtime tab)."
        javaMajor(jh).onFailure { return "JDK cannot be executed on this device: ${it.message}" }
        if (runtime.sdkHome() == null) return "No Android SDK (needs platforms/android-XX/android.jar and build-tools) installed."
        if (runtime.aapt2() == null) return "No ARM aapt2 installed. Stock AGP aapt2 (x86) cannot run on-device."
        return null
    }

    override suspend fun checkAvailability(): Availability =
        withContext(Dispatchers.IO) { preflight()?.let { Availability.Missing(it) } ?: Availability.Ready }

    override fun run(request: BuildRequest): Flow<BuildEvent> = channelFlow {
        val problem = withContext(Dispatchers.IO) { preflight() }
        if (problem != null) { send(BuildEvent.Unsupported(problem)); return@channelFlow }
        val jh = runtime.javaHome()!!; val sdk = runtime.sdkHome()!!; val aapt2 = runtime.aapt2()!!
        val java = File(jh, "bin/java").path
        val target = (request.modulePath?.let { ":$it:" } ?: "") + request.task.gradleName

        val launcher: List<String> = if (request.gradleHome != null) {
            val lib = File(request.gradleHome, "lib")
            val launcherJar = lib.listFiles()?.firstOrNull {
                it.name.startsWith("gradle-launcher-") && it.extension == "jar"
            }
            if (launcherJar == null) {
                send(BuildEvent.Failed("gradle-launcher jar not found in ${request.gradleHome}"))
                return@channelFlow
            }
            // GradleMain needs the complete Gradle runtime, not only gradle-launcher.
            val classpath = listOf(File(lib, "*").path, File(lib, "plugins/*").path)
                .joinToString(File.pathSeparator)
            listOf(java, "-cp", classpath, "org.gradle.launcher.GradleMain")
        } else {
            if (!File(request.projectDir, "gradlew").exists()) { send(BuildEvent.Failed("No gradlew and no Gradle distribution selected.")); return@channelFlow }
            listOf("/system/bin/sh", "gradlew")
        }
        val cmd = launcher + listOf(target, "--console=plain", "--no-daemon", "-Pandroid.aapt2FromMavenOverride=${aapt2.path}") +
            (if (request.offline) listOf("--offline") else emptyList())

        val pb = ProcessBuilder(cmd).directory(request.projectDir)
        pb.environment().apply {
            put("JAVA_HOME", jh.path); put("ANDROID_HOME", sdk.path); put("ANDROID_SDK_ROOT", sdk.path)
            put("GRADLE_USER_HOME", gradleUserHome().path); put("PATH", "${jh.path}/bin:" + (get("PATH") ?: ""))
        }
        val started = System.currentTimeMillis()
        val p = try { pb.start() } catch (e: Exception) { send(BuildEvent.Failed("Cannot start process: ${e.message}")); return@channelFlow }
        proc = p
        send(BuildEvent.Log("$ " + cmd.joinToString(" ")))
        val readers = listOf(p.inputStream to false, p.errorStream to true).map { (s, isErr) ->
            launch(Dispatchers.IO) { s.bufferedReader().forEachLine { line -> trySend(BuildEvent.Log(line, isErr || errRe.containsMatchIn(line))) } }
        }
        val code = withContext(Dispatchers.IO) { p.waitFor() }
        readers.joinAll(); proc = null
        send(BuildEvent.Finished(code, if (code == 0) collectArtifacts(request, started) else emptyList()))
    }

    override suspend fun cancel() { proc?.destroyForcibly() }
}
