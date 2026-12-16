package com.hybrid.apkbuilder.engine

import android.content.Context
import com.hybrid.apkbuilder.data.AppDatabase
import com.hybrid.apkbuilder.data.BuildRecord
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File

/**
 * Process-wide build owner. Builds run in this object's own scope (not a ViewModel / Activity scope),
 * so they survive the UI being closed. BuildService keeps the process alive in the foreground.
 */
object BuildRunner {
    data class RunState(
        val running: Boolean = false,
        val log: List<BuildEvent.Log> = emptyList(),
        val status: String = "Idle",
        val artifacts: List<File> = emptyList(),
    )
    data class Meta(val projectName: String, val projectPath: String, val engineId: String)

    private val _state = MutableStateFlow(RunState())
    val state: StateFlow<RunState> = _state.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var current: BuildEngine? = null

    /** Returns false if a build is already running. Sets running=true synchronously. */
    @Synchronized
    fun start(ctx: Context, engine: BuildEngine, req: BuildRequest, meta: Meta): Boolean {
        if (_state.value.running) return false
        _state.value = RunState(running = true, status = "Building…")
        current = engine
        val dao = AppDatabase.get(ctx.applicationContext).buildHistory()
        scope.launch {
            val startedAt = System.currentTimeMillis()
            var exit = -1; var arts: List<File> = emptyList(); var err: String? = null
            try {
                val av = engine.checkAvailability()
                if (av is Availability.Missing) {
                    _state.update { it.copy(running = false, status = av.reason) }
                    return@launch
                }
                engine.run(req).collect { ev ->
                    when (ev) {
                        is BuildEvent.Log -> {
                            _state.update { it.copy(log = (it.log + ev).takeLast(5000)) }
                            if (ev.isError) err = ((err ?: "") + ev.line.take(200) + "\n").take(2000)
                        }
                        is BuildEvent.Finished -> {
                            exit = ev.exitCode; arts = ev.artifacts
                            _state.update { it.copy(artifacts = ev.artifacts,
                                status = if (ev.exitCode == 0) "Build succeeded" else "Build failed (exit ${ev.exitCode})") }
                        }
                        is BuildEvent.Unsupported -> { exit = -2; err = ev.reason; _state.update { it.copy(status = "Unsupported: ${ev.reason}") } }
                        is BuildEvent.Failed -> { exit = -1; err = ev.message; _state.update { it.copy(status = "Failed: ${ev.message}") } }
                    }
                }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                exit = -1; err = e.message; _state.update { it.copy(status = "Failed: ${e.message}") }
            } finally {
                _state.update { it.copy(running = false) }
                runCatching {
                    withContext(NonCancellable) {
                        dao.insert(BuildRecord(
                            projectName = meta.projectName, projectPath = meta.projectPath,
                            task = req.task.gradleName, module = req.modulePath, engine = meta.engineId,
                            success = exit == 0, exitCode = exit, durationMs = System.currentTimeMillis() - startedAt,
                            artifactCount = arts.size, errorSummary = err?.take(500)))
                    }
                }
            }
        }
        return true
    }

    fun cancel() { val e = current ?: return; scope.launch { e.cancel() } }
}
