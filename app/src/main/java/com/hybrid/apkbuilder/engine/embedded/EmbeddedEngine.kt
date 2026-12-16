package com.hybrid.apkbuilder.engine.embedded

import android.content.Context
import com.hybrid.apkbuilder.engine.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.File

/**
 * FEASIBILITY MODULE. Gradle requires a real HotSpot/OpenJDK (aarch64, Android-built) plus ARM aapt2.
 * Android's ART cannot run Gradle. This class never fakes success: it reports exactly what is missing.
 * Expected layout (provisioned by the user/app later): files/jdk/<name>/bin/java and files/sdk-tools/aapt2.
 * Note: with targetSdk>=29 executing files from app data is blocked by SELinux; a real runtime
 * must ship as native libs (jniLibs) or the app must target API<=28 (no Play Store).
 */
class EmbeddedEngine(private val ctx: Context) : BuildEngine {
    override val id = "embedded"
    override val displayName = "Embedded (experimental)"
    private val jdkRoot get() = File(ctx.filesDir, "jdk")

    private fun findJava(): File? = jdkRoot.listFiles()?.map { File(it, "bin/java") }?.firstOrNull { it.exists() }

    override suspend fun checkAvailability(): Availability {
        findJava() ?: return Availability.Missing("No embedded JDK installed in ${jdkRoot.path}. Not bundled in this milestone.")
        return Availability.Missing("JDK present but execution from app data is untested/blocked on targetSdk>=29.")
    }

    override fun run(request: BuildRequest): Flow<BuildEvent> = flow {
        val a = checkAvailability()
        emit(BuildEvent.Unsupported((a as? Availability.Missing)?.reason ?: "Unsupported"))
    }

    override suspend fun cancel() {}
}
