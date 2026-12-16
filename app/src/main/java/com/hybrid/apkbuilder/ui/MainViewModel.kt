package com.hybrid.apkbuilder.ui

import android.app.Application
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hybrid.apkbuilder.compat.CompatibilityMatrix
import com.hybrid.apkbuilder.data.*
import com.hybrid.apkbuilder.engine.*
import com.hybrid.apkbuilder.engine.embedded.EmbeddedEngine
import com.hybrid.apkbuilder.service.BuildService
import androidx.core.content.ContextCompat
import android.content.Intent
import com.hybrid.apkbuilder.gradle.GradleManager
import com.hybrid.apkbuilder.project.ProjectInfo
import com.hybrid.apkbuilder.project.ProjectManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.io.File

data class UiState(
    val project: ProjectInfo? = null,
    val engineId: String = "embedded",
    val task: BuildTask = BuildTask.ASSEMBLE_DEBUG,
    val selectedModule: String? = null,
    val gradleChoice: String = "wrapper",
    val installedGradle: List<String> = emptyList(),
    val javaHome: String = "",
    val jdkMajor: String = "",
    val jdkDiagnostic: String = "Checking JDK…",
    val offline: Boolean = false,
    val log: List<BuildEvent.Log> = emptyList(),
    val status: String = "Idle",
    val running: Boolean = false,
    val downloading: Boolean = false,
    val downloadProgress: Float = 0f,          // 0..1, or -1 indeterminate
    val downloadLabel: String = "",
    val artifacts: List<File> = emptyList(),
    val verdict: String = "",
    val pendingKind: String? = null,
    val pendingSha: String = "",
    val pendingUrl: String = "",
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val history: List<BuildRecord> = emptyList(),
    val settingsLoaded: Boolean = false,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val workspace = File(app.filesDir, "workspace").also { it.mkdirs() }  // app-private: no storage permission needed
    private val gm = GradleManager(File(workspace, "gradle"))
    private val engines: Map<String, BuildEngine> = listOf(EmbeddedEngine(app)).associateBy { it.id }
    private val settingsRepo = SettingsRepository(app)
    private val historyDao = AppDatabase.get(app).buildHistory()

    private val _s = MutableStateFlow(UiState(installedGradle = gm.installed()))
    val state = _s.asStateFlow()
    private var job: Job? = null
    private var buildStartedAt = 0L

    init {
        // Load persisted settings ONCE. Collecting the flow would overwrite in-progress edits
        // (e.g. typing in JAVA_HOME) with stale values on every DataStore write.
        viewModelScope.launch {
            val s = settingsRepo.settings.first()
            _s.update {
                it.copy(
                    engineId = "embedded", gradleChoice = s.gradleChoice,
                    offline = s.offline, themeMode = s.themeMode,
                    dynamicColor = s.dynamicColor, selectedModule = s.lastModule ?: it.selectedModule,
                    settingsLoaded = true,
                )
            }
            refreshJdk()
        }
        // Mirror the process-wide build state (survives Activity/ViewModel recreation).
        viewModelScope.launch {
            BuildRunner.state.collect { r ->
                _s.update { it.copy(running = r.running, log = r.log, artifacts = r.artifacts,
                    status = if (r.status != "Idle") r.status else it.status) }
            }
        }
        viewModelScope.launch {
            historyDao.recent(50).collect { list -> _s.update { it.copy(history = list) } }
        }
    }

    /** Detect the installed JDK by actually executing it. */
    fun refreshJdk() = viewModelScope.launch(Dispatchers.IO) {
        val emb = engines["embedded"] as EmbeddedEngine
        val major = emb.detectJdkMajor()
        _s.update { it.copy(jdkMajor = major?.toString() ?: "", javaHome = emb.runtime.javaHome()?.path ?: "", jdkDiagnostic = emb.jdkDiagnostic()) }
        recheck()
    }

    fun update(f: UiState.() -> UiState) {
        _s.update(f)
        recheck()
        persistSettings()
    }

    private var persistJob: Job? = null
    private fun persistSettings() {
        val s = _s.value
        persistJob?.cancel()
        persistJob = viewModelScope.launch {
            kotlinx.coroutines.delay(400) // debounce keystrokes
            settingsRepo.update {
                it.copy(
                    engineId = s.engineId,
                    gradleChoice = s.gradleChoice,
                    javaHome = s.javaHome,
                    jdkMajor = s.jdkMajor,
                    offline = s.offline,
                    themeMode = s.themeMode,
                    dynamicColor = s.dynamicColor,
                    lastModule = s.selectedModule,
                )
            }
        }
    }

    private fun recheck() {
        val s = _s.value; val p = s.project ?: return
        val g = if (s.gradleChoice == "wrapper") p.wrapperGradle else s.gradleChoice
        val v = if (g == null) "No Gradle version known (no wrapper). Install and select one."
        else CompatibilityMatrix.check(p.agpVersion, g, s.jdkMajor.toIntOrNull()).let {
            if (it.ok) "Compatible: AGP ${p.agpVersion ?: "?"} / Gradle $g / JDK ${s.jdkMajor.ifEmpty { "?" }}"
            else it.problems.joinToString("\n")
        }
        _s.update { it.copy(verdict = v) }
    }

    fun importZip(stream: java.io.InputStream, name: String) = viewModelScope.launch(Dispatchers.IO) {
        try {
            val dir = ProjectManager.importZip(stream, File(workspace, "projects"), name)
            val info = ProjectManager.detect(dir)
            val mod = info?.modules?.let { modules ->
                val last = _s.value.selectedModule
                if (last != null && last in modules) last else modules.firstOrNull()
            }
            val recommended = info?.let { CompatibilityMatrix.suggestGradle(it.agpVersion) }
            _s.update {
                it.copy(
                    project = info,
                    selectedModule = mod,
                    // Select the AGP-compatible distribution for projects without gradlew.
                    gradleChoice = if (info?.hasWrapper == true) "wrapper" else recommended ?: it.gradleChoice,
                    status = if (info == null) "Not a Gradle project" else
                        "Imported ${info.name} (${info.modules.size} module(s)); " +
                        if (info.hasWrapper) "using project Gradle wrapper"
                        else "Gradle ${recommended ?: "version unknown"} required"
                )
            }
            recheck(); persistSettings()
        } catch (e: Exception) {
            _s.update { it.copy(status = "Import failed: ${e.message}") }
        }
    }

    /** Open a project folder selected via SAF (DocumentTree). Copies into workspace. */
    fun importFolder(treeUri: Uri) = viewModelScope.launch(Dispatchers.IO) {
        try {
            val ctx = getApplication<Application>()
            val name = DocumentsContract.getTreeDocumentId(treeUri).substringAfterLast(':').substringAfterLast('/')
                .ifBlank { "folder_project" }
            val dest = File(workspace, "projects/$name").also { it.deleteRecursively(); it.mkdirs() }
            copyTree(ctx, treeUri, dest)
            val info = ProjectManager.detect(dest)
            val mod = info?.modules?.firstOrNull()
            _s.update {
                it.copy(
                    project = info,
                    selectedModule = mod,
                    status = if (info == null) "Not a Gradle project (no settings.gradle)" else "Copied snapshot of ${info.name} (${info.modules.size} module(s)); later edits to the source folder need a re-open"
                )
            }
            recheck(); persistSettings()
        } catch (e: Exception) {
            _s.update { it.copy(status = "Folder import failed: ${e.message}") }
        }
    }

    private val SKIP_DIRS = setOf("build", ".git", ".gradle", ".idea", "node_modules")

    private fun copyTree(ctx: Application, treeUri: Uri, dest: File) {
        val resolver = ctx.contentResolver
        fun walk(docId: String, target: File) {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            resolver.query(children, arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            ), null, null, null)?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (c.moveToNext()) {
                    val id = c.getString(idIdx); val name = c.getString(nameIdx); val mime = c.getString(mimeIdx)
                    val out = File(target, name)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (name in SKIP_DIRS) continue
                        out.mkdirs(); walk(id, out)
                    } else {
                        out.parentFile?.mkdirs()
                        resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(treeUri, id))?.use { input ->
                            out.outputStream().use { input.copyTo(it) }
                        }
                    }
                }
            }
        }
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        walk(rootId, dest)
    }

    fun installGradle(version: String) = viewModelScope.launch(Dispatchers.IO) {
        _s.update { it.copy(downloading = true, downloadProgress = 0f, downloadLabel = "Gradle $version", status = "Downloading Gradle $version…") }
        try {
            gm.install(version) { read, total ->
                if (read < 0) {
                    _s.update { it.copy(downloadProgress = -1f, status = "Extracting Gradle $version…") }
                } else {
                    val p = if (total > 0) read.toFloat() / total else 0f
                    _s.update { it.copy(downloadProgress = p, status = "Downloading Gradle $version… ${(p * 100).toInt()}%") }
                }
            }
            _s.update {
                it.copy(
                    installedGradle = gm.installed(), gradleChoice = version,
                    downloading = false, downloadProgress = 0f, downloadLabel = "",
                    status = "Gradle $version installed (checksum OK)"
                )
            }
            recheck(); persistSettings()
        } catch (e: Exception) {
            _s.update { it.copy(downloading = false, downloadProgress = 0f, downloadLabel = "", status = "Gradle install failed: ${e.message}") }
        }
    }

    private var pending: com.hybrid.apkbuilder.engine.embedded.RuntimeManager.Fetched? = null
    private fun rt() = (engines["embedded"] as EmbeddedEngine).runtime

    fun installRuntime(kind: String, url: String, expectedSha: String) = viewModelScope.launch(Dispatchers.IO) {
        val rt = rt()
        _s.update { it.copy(downloading = true, downloadProgress = 0f, downloadLabel = kind, status = "Downloading $kind…", pendingKind = null) }
        try {
            val f = rt.fetch(kind, url) { read, total ->
                val p = if (total > 0) read.toFloat() / total else 0f
                _s.update { it.copy(downloadProgress = p, status = "Downloading $kind… ${(p * 100).toInt()}%") }
            }
            val expected = expectedSha.trim().lowercase().ifEmpty { rt.publishedSha(url) }
            when {
                expected == null -> {
                    pending = f
                    _s.update {
                        it.copy(
                            downloading = false, downloadProgress = 0f, downloadLabel = "",
                            pendingKind = kind, pendingSha = f.sha256, pendingUrl = url,
                            status = "Downloaded. No published checksum found: confirm the hash below."
                        )
                    }
                }
                expected == f.sha256 -> {
                    _s.update { it.copy(status = "Extracting $kind…", downloadProgress = -1f) }
                    rt.install(kind, f)
                    _s.update { it.copy(downloading = false, downloadProgress = 0f, downloadLabel = "", status = "$kind installed (SHA-256 matches expected)") }
                    if (kind == "jdk") refreshJdk()
                }
                else -> {
                    rt.discard(f)
                    _s.update {
                        it.copy(
                            downloading = false, downloadProgress = 0f, downloadLabel = "",
                            status = "$kind REJECTED: SHA-256 mismatch.\nexpected $expected\nactual   ${f.sha256}"
                        )
                    }
                }
            }
        } catch (e: Exception) {
            _s.update { it.copy(downloading = false, downloadProgress = 0f, downloadLabel = "", status = "$kind install failed: ${e.message}") }
        }
    }

    fun confirmPending() = viewModelScope.launch(Dispatchers.IO) {
        val f = pending ?: return@launch; val kind = _s.value.pendingKind ?: return@launch
        try {
            _s.update { it.copy(status = "Extracting $kind…", downloadProgress = -1f, downloading = true) }
            rt().install(kind, f)
            _s.update {
                it.copy(
                    pendingKind = null, downloading = false, downloadProgress = 0f,
                    status = "$kind installed (hash confirmed by you: ${f.sha256.take(12)}…)"
                )
            }
            if (kind == "jdk") refreshJdk()
        } catch (e: Exception) {
            _s.update { it.copy(pendingKind = null, downloading = false, downloadProgress = 0f, status = "$kind install failed: ${e.message}") }
        }
        pending = null
    }

    fun cancelPending() {
        pending?.let { rt().discard(it) }; pending = null
        _s.update { it.copy(pendingKind = null, status = "Cancelled, nothing installed.") }
    }

    fun suggestedGradle() = CompatibilityMatrix.suggestGradle(_s.value.project?.agpVersion)

    fun build() {
        val s = _s.value; val p = s.project ?: return
        val engine = engines["embedded"] ?: return
        val gh = if (s.gradleChoice == "wrapper") null else gm.homeOf(s.gradleChoice)
        val module = s.selectedModule ?: p.modules.firstOrNull()
        val req = BuildRequest(p.dir, s.task, module, gh, null, s.offline)
        val started = BuildRunner.start(getApplication(), engine, req, BuildRunner.Meta(p.name, p.dir.absolutePath, "embedded"))
        if (!started) { _s.update { it.copy(status = "A build is already running.") }; return }
        ContextCompat.startForegroundService(getApplication(), Intent(getApplication<Application>(), BuildService::class.java))
    }

    fun cancel() { BuildRunner.cancel() }

    fun deleteArtifact(f: File) {
        f.delete()
        _s.update { st -> st.copy(artifacts = st.artifacts.filter { it.exists() }) }
    }

    fun deleteHistory(id: Long) = viewModelScope.launch { historyDao.delete(id) }
    fun clearHistory() = viewModelScope.launch { historyDao.clearAll() }

    fun logText(): String = _s.value.log.joinToString("\n") { (if (it.isError) "[E] " else "") + it.line }
}
