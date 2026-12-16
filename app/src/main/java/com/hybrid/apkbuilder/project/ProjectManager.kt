package com.hybrid.apkbuilder.project

import java.io.File
import java.util.zip.ZipInputStream

data class ProjectInfo(
    val dir: File, val name: String, val hasWrapper: Boolean,
    val wrapperGradle: String?, val agpVersion: String?, val modules: List<String>,
)

object ProjectManager {
    /** Extracts ZIP with zip-slip protection and size cap. Returns project root (single top folder is unwrapped). */
    fun importZip(input: java.io.InputStream, destRoot: File, name: String, maxBytes: Long = 4L shl 30): File {
        val dest = File(destRoot, name).also { it.deleteRecursively(); it.mkdirs() }
        val base = dest.canonicalPath + File.separator
        var total = 0L
        ZipInputStream(input.buffered()).use { z ->
            var e = z.nextEntry
            while (e != null) {
                val out = File(dest, e.name)
                require(out.canonicalPath.startsWith(base)) { "Blocked unsafe entry: ${e!!.name}" }
                if (e.isDirectory) out.mkdirs() else {
                    out.parentFile?.mkdirs()
                    out.outputStream().use { o ->
                        val buf = ByteArray(8192); var n: Int
                        while (z.read(buf).also { n = it } > 0) { total += n; require(total <= maxBytes) { "ZIP too large" }; o.write(buf, 0, n) }
                    }
                }
                e = z.nextEntry
            }
        }
        val kids = dest.listFiles()?.filter { !it.name.startsWith("__MACOSX") } ?: emptyList()
        return if (kids.size == 1 && kids[0].isDirectory && findSettings(kids[0]) != null && findSettings(dest) == null) kids[0] else dest
    }

    private fun findSettings(d: File) = listOf("settings.gradle.kts", "settings.gradle").map { File(d, it) }.firstOrNull { it.exists() }

    fun detect(dir: File): ProjectInfo? {
        val settings = findSettings(dir) ?: return null
        val props = File(dir, "gradle/wrapper/gradle-wrapper.properties")
        val wrapperVer = props.takeIf { it.exists() }?.readText()
            ?.let { Regex("""gradle-([\d.]+(?:-rc-\d+)?)-(?:bin|all)\.zip""").find(it)?.groupValues?.get(1) }
        val agp = findAgp(dir)
        val modules = Regex("""include\s*\(?\s*((?:["'][^"']+["']\s*,?\s*)+)""").findAll(settings.readText())
            .flatMap { Regex("""["']:?([^"']+)["']""").findAll(it.groupValues[1]).map { m -> m.groupValues[1].replace(':', '/') } }
            .filter { m -> listOf("build.gradle", "build.gradle.kts").any { File(dir, "$m/$it").let { f -> f.exists() && f.readText().contains("com.android.application") || f.exists() && f.readText().contains("android.application") } } }
            .toList()
        return ProjectInfo(dir, dir.name, File(dir, "gradlew").exists(), wrapperVer, agp, modules)
    }

    private fun findAgp(dir: File): String? {
        val files = listOf("build.gradle", "build.gradle.kts", "gradle/libs.versions.toml", "settings.gradle", "settings.gradle.kts").map { File(dir, it) }.filter { it.exists() }
        val pats = listOf(
            Regex("""com\.android\.tools\.build:gradle:([\d.]+(?:-[\w.]+)?)"""),
            Regex("""com\.android\.(?:application|library)["']\)?\s*(?:version|,)?\s*["']([\d.]+(?:-[\w.]+)?)["']"""),
            Regex("""(?m)^\s*agp\s*=\s*["']([\d.]+(?:-[\w.]+)?)["']"""),
        )
        for (f in files) { val t = f.readText(); for (p in pats) p.find(t)?.let { return it.groupValues[1] } }
        return null
    }

    fun listTasks(info: ProjectInfo) = listOf("assembleDebug", "assembleRelease", "bundleDebug", "bundleRelease", "clean")
}
