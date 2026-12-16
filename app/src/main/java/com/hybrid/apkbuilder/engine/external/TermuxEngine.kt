package com.hybrid.apkbuilder.engine.external

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.hybrid.apkbuilder.engine.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.File
import java.io.RandomAccessFile

/**
 * Runs the real build inside Termux via the RUN_COMMAND intent.
 * Requirements (user side): Termux installed, `allow-external-apps=true` in
 * ~/.termux/termux.properties, RUN_COMMAND permission granted, `termux-setup-storage` run,
 * and the project directory located in shared storage (Termux cannot read this app's private dir).
 * Logs: the build writes to <project>/.hab.log which we tail; exit code goes to .hab.done.
 */
class TermuxEngine(private val ctx: Context) : BuildEngine {
    override val id = "termux"
    override val displayName = "External (Termux)"
    private var activeDir: File? = null

    private val bash = "/data/data/com.termux/files/usr/bin/bash"
    private val home = "/data/data/com.termux/files/home"

    override suspend fun checkAvailability(): Availability = try {
        ctx.packageManager.getPackageInfo("com.termux", 0); Availability.Ready
    } catch (e: Exception) { Availability.Missing("Termux is not installed (use the F-Droid/GitHub build).") }

    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

    private fun runInTermux(script: String) {
        val i = Intent("com.termux.RUN_COMMAND").apply {
            setClassName("com.termux", "com.termux.app.RunCommandService")
            putExtra("com.termux.RUN_COMMAND_PATH", bash)
            putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-c", script))
            putExtra("com.termux.RUN_COMMAND_WORKDIR", home)
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
        }
        ContextCompat.startForegroundService(ctx, i)
    }

    override fun run(request: BuildRequest): Flow<BuildEvent> = flow {
        val dir = request.projectDir.also { activeDir = it }
        val log = File(dir, ".hab.log"); val done = File(dir, ".hab.done")
        log.delete(); done.delete(); File(dir, ".hab.pid").delete()
        val started = System.currentTimeMillis()

        val target = (request.modulePath?.let { ":$it:" } ?: "") + request.task.gradleName
        val launcher = if (request.gradleHome != null) "bash ${q(request.gradleHome.path + "/bin/gradle")}"
                       else if (File(dir, "gradlew").exists()) "sh ./gradlew"
                       else { emit(BuildEvent.Failed("No gradlew in project and no Gradle distribution selected.")); return@flow }
        val cmd = "$launcher $target --console=plain" + if (request.offline) " --offline" else ""
        val env = request.javaHome?.let { "export JAVA_HOME=${q(it)}; export PATH=\"\$JAVA_HOME/bin:\$PATH\"; " } ?: ""
        val script = "${env}cd ${q(dir.path)} || exit 1; echo \$\$ > .hab.pid; $cmd > .hab.log 2>&1; echo \$? > .hab.done"

        try { runInTermux(script) }
        catch (e: SecurityException) {
            emit(BuildEvent.Failed("Termux refused the command. Enable allow-external-apps=true and grant the RUN_COMMAND permission.")); return@flow
        }

        var offset = 0L; var waited = 0
        suspend fun drain() {
            if (!log.exists() || log.length() <= offset) return
            RandomAccessFile(log, "r").use { f ->
                f.seek(offset); val buf = ByteArray((log.length() - offset).toInt()); f.readFully(buf); offset += buf.size
                String(buf).lines().filter { it.isNotEmpty() }.forEach {
                    emit(BuildEvent.Log(it, Regex("""(?i)\b(error|FAILED|exception)\b|^e: """).containsMatchIn(it)))
                }
            }
        }
        while (!done.exists()) {
            drain(); delay(500)
            if (!log.exists() && ++waited > 120) {
                emit(BuildEvent.Failed("No output from Termux after 60s. Check Termux permissions and that the project is in shared storage.")); return@flow
            }
        }
        delay(300); drain()
        val code = done.readText().trim().toIntOrNull() ?: -1
        emit(BuildEvent.Finished(code, if (code == 0) collectArtifacts(request, started) else emptyList()))
    }

    override suspend fun cancel() {
        val d = activeDir ?: return
        runInTermux("P=\$(cat ${q(d.path + "/.hab.pid")} 2>/dev/null); [ -n \"\$P\" ] && { pkill -TERM -P \$P; kill -TERM \$P; }; echo 130 > ${q(d.path + "/.hab.done")}")
    }
}
