package com.hybrid.apkbuilder.ui

import android.app.Application
import android.os.Environment
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hybrid.apkbuilder.compat.CompatibilityMatrix
import com.hybrid.apkbuilder.engine.*
import com.hybrid.apkbuilder.engine.embedded.EmbeddedEngine
import com.hybrid.apkbuilder.engine.embedded.RuntimeManager
import com.hybrid.apkbuilder.engine.external.TermuxEngine
import com.hybrid.apkbuilder.gradle.GradleManager
import com.hybrid.apkbuilder.project.ProjectInfo
import com.hybrid.apkbuilder.project.ProjectManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.io.File

data class UiState(
    val project: ProjectInfo? = null, val engineId: String = "termux", val task: BuildTask = BuildTask.ASSEMBLE_DEBUG,
    val gradleChoice: String = "wrapper", val installedGradle: List<String> = emptyList(),
    val javaHome: String = "/data/data/com.termux/files/usr/lib/jvm/java-17-openjdk", val jdkMajor: String = "17",
    val offline: Boolean = false, val log: List<BuildEvent.Log> = emptyList(), val status: String = "Idle",
    val running: Boolean = false, val artifacts: List<File> = emptyList(), val verdict: String = "", val pendingKind: String? = null, val pendingSha: String = "", val pendingUrl: String = "",
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val workspace = File(Environment.getExternalStorageDirectory(), "HybridApkBuilder").also { it.mkdirs() }
    private val gm = GradleManager(File(workspace, "gradle"))
    private val engines: Map<String, BuildEngine> = listOf(TermuxEngine(app), EmbeddedEngine(app)).associateBy { it.id }
    private val _s = MutableStateFlow(UiState(installedGradle = gm.installed()))
    val state = _s.asStateFlow()
    private var job: Job? = null

    fun update(f: UiState.() -> UiState) { _s.update(f); recheck() }

    private fun recheck() {
        val s = _s.value; val p = s.project ?: return
        val g = if (s.gradleChoice == "wrapper") p.wrapperGradle else s.gradleChoice
        val v = if (g == null) "No Gradle version known (no wrapper). Install and select one."
        else CompatibilityMatrix.check(p.agpVersion, g, s.jdkMajor.toIntOrNull()).let { if (it.ok) "Compatible: AGP ${p.agpVersion ?: "?"} / Gradle $g / JDK ${s.jdkMajor}" else it.problems.joinToString("\n") }
        _s.update { it.copy(verdict = v) }
    }

    fun importZip(stream: java.io.InputStream, name: String) = viewModelScope.launch(Dispatchers.IO) {
        try {
            val dir = ProjectManager.importZip(stream, File(workspace, "projects"), name)
            val info = ProjectManager.detect(dir)
            _s.update { it.copy(project = info, status = if (info == null) "Not a Gradle project" else "Imported ${info.name}") }
            recheck()
        } catch (e: Exception) { _s.update { it.copy(status = "Import failed: ${e.message}") } }
    }

    fun installGradle(version: String) = viewModelScope.launch(Dispatchers.IO) {
        _s.update { it.copy(status = "Downloading Gradle $version…") }
        try { gm.install(version); _s.update { it.copy(installedGradle = gm.installed(), gradleChoice = version, status = "Gradle $version installed (checksum OK)") }; recheck() }
        catch (e: Exception) { _s.update { it.copy(status = "Gradle install failed: ${e.message}") } }
    }

    private var pending: RuntimeManager.Fetched? = null
    private fun rt() = (engines["embedded"] as EmbeddedEngine).runtime

    /** Download, hash, then verify against pasted or published SHA-256; if neither exists, ask the user to confirm the shown hash. */
    fun installRuntime(kind: String, url: String, expectedSha: String) = viewModelScope.launch(Dispatchers.IO) {
        val rt = rt()
        _s.update { it.copy(status = "Downloading $kind…", pendingKind = null) }
        try {
            val f = rt.fetch(kind, url)
            val expected = expectedSha.trim().lowercase().ifEmpty { rt.publishedSha(url) }
            when {
                expected == null -> {
                    pending = f
                    _s.update { it.copy(pendingKind = kind, pendingSha = f.sha256, pendingUrl = url, status = "Downloaded. No published checksum found: confirm the hash below.") }
                }
                expected == f.sha256 -> { rt.install(kind, f); _s.update { it.copy(status = "$kind installed (SHA-256 matches expected)") } }
                else -> { rt.discard(f); _s.update { it.copy(status = "$kind REJECTED: SHA-256 mismatch.\nexpected $expected\nactual   ${f.sha256}") } }
            }
        } catch (e: Exception) { _s.update { it.copy(status = "$kind install failed: ${e.message}") } }
    }

    fun confirmPending() = viewModelScope.launch(Dispatchers.IO) {
        val f = pending ?: return@launch; val kind = _s.value.pendingKind ?: return@launch
        try { rt().install(kind, f); _s.update { it.copy(pendingKind = null, status = "$kind installed (hash confirmed by you: ${f.sha256.take(12)}…)") } }
        catch (e: Exception) { _s.update { it.copy(pendingKind = null, status = "$kind install failed: ${e.message}") } }
        pending = null
    }

    fun cancelPending() { pending?.let { rt().discard(it) }; pending = null; _s.update { it.copy(pendingKind = null, status = "Cancelled, nothing installed.") } }

    fun suggestedGradle() = CompatibilityMatrix.suggestGradle(_s.value.project?.agpVersion)

    fun build() {
        val s = _s.value; val p = s.project ?: return
        val engine = engines[s.engineId] ?: return
        job = viewModelScope.launch(Dispatchers.IO) {
            val ok = engine.checkAvailability()
            if (ok is Availability.Missing) { _s.update { it.copy(status = ok.reason) }; return@launch }
            _s.update { it.copy(running = true, log = emptyList(), artifacts = emptyList(), status = "Building…") }
            val gh = if (s.gradleChoice == "wrapper") null else gm.homeOf(s.gradleChoice)
            val req = BuildRequest(p.dir, s.task, p.modules.firstOrNull(), gh, s.javaHome, s.offline)
            engine.run(req).collect { ev ->
                when (ev) {
                    is BuildEvent.Log -> _s.update { it.copy(log = (it.log + ev).takeLast(5000)) }
                    is BuildEvent.Finished -> _s.update { it.copy(running = false, artifacts = ev.artifacts, status = if (ev.exitCode == 0) "Build succeeded" else "Build failed (exit ${ev.exitCode})") }
                    is BuildEvent.Unsupported -> _s.update { it.copy(running = false, status = "Unsupported: ${ev.reason}") }
                    is BuildEvent.Failed -> _s.update { it.copy(running = false, status = "Failed: ${ev.message}") }
                }
            }
            _s.update { it.copy(running = false) }
        }
    }

    fun cancel() = viewModelScope.launch { engines[_s.value.engineId]?.cancel() }
}
