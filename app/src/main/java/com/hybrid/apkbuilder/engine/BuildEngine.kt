package com.hybrid.apkbuilder.engine

import kotlinx.coroutines.flow.Flow
import java.io.File

enum class BuildTask(val gradleName: String) {
    ASSEMBLE_DEBUG("assembleDebug"), ASSEMBLE_RELEASE("assembleRelease"),
    BUNDLE_DEBUG("bundleDebug"), BUNDLE_RELEASE("bundleRelease"), CLEAN("clean")
}

data class BuildRequest(
    val projectDir: File,
    val task: BuildTask,
    val modulePath: String? = null,   // e.g. "app"
    val gradleHome: File? = null,     // null => use project's gradlew
    val javaHome: String? = null,
    val offline: Boolean = false,
)

sealed interface BuildEvent {
    data class Log(val line: String, val isError: Boolean = false) : BuildEvent
    data class Finished(val exitCode: Int, val artifacts: List<File>) : BuildEvent
    data class Unsupported(val reason: String) : BuildEvent
    data class Failed(val message: String) : BuildEvent
}

sealed interface Availability {
    data object Ready : Availability
    data class Missing(val reason: String) : Availability
}

/** Common contract. embedded/, external/ and (later) github/ each implement it independently. */
interface BuildEngine {
    val id: String
    val displayName: String
    suspend fun checkAvailability(): Availability
    fun run(request: BuildRequest): Flow<BuildEvent>
    suspend fun cancel()
}

internal fun collectArtifacts(req: BuildRequest, sinceMs: Long): List<File> {
    val root = if (req.modulePath != null) File(req.projectDir, req.modulePath) else req.projectDir
    return File(root, "build/outputs").walkTopDown()
        .filter { it.isFile && (it.extension == "apk" || it.extension == "aab") && it.lastModified() >= sinceMs - 2000 }
        .toList()
}
