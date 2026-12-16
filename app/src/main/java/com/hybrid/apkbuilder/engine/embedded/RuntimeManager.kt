package com.hybrid.apkbuilder.engine.embedded

import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.ArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * Installs the on-device toolchain into <filesDir>/runtime/{jdk,sdk,aapt2}.
 * Two-phase: fetch() downloads and computes SHA-256 (nothing is installed yet), then install().
 * The caller decides whether the hash is trusted (matches a published/pasted value, or user-confirmed).
 * Archive type is detected from magic bytes (zip, tar.gz, tar.xz), not from the URL.
 */
class RuntimeManager(val root: File, private val http: OkHttpClient = OkHttpClient()) {

    data class Fetched(val file: File, val sha256: String, val url: String)

    fun fetch(name: String, url: String, onProgress: (Long, Long) -> Unit = { _, _ -> }): Fetched {
        root.mkdirs()
        val out = File(root, "$name.download"); val md = MessageDigest.getInstance("SHA-256")
        http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            require(r.isSuccessful) { "HTTP ${r.code}" }
            val total = r.body!!.contentLength(); var read = 0L
            r.body!!.byteStream().use { i -> out.outputStream().use { o ->
                val b = ByteArray(65536); var n: Int
                while (i.read(b).also { n = it } > 0) {
                    o.write(b, 0, n); md.update(b, 0, n); read += n
                    onProgress(read, total)
                }
            } }
        }
        return Fetched(out, md.digest().joinToString("") { "%02x".format(it) }, url)
    }

    /** Best effort: some publishers host <url>.sha256. Returns null if none. */
    fun publishedSha(url: String): String? = runCatching {
        http.newCall(Request.Builder().url("$url.sha256").build()).execute().use { r ->
            if (!r.isSuccessful) null else Regex("""\b[0-9a-fA-F]{64}\b""").find(r.body!!.string())?.value?.lowercase()
        }
    }.getOrNull()

    fun discard(f: Fetched) { f.file.delete() }

    fun install(name: String, f: Fetched) {
        if (name == "aapt2") extractSingle(f.file, "aapt2", File(root, "aapt2/aapt2"))
        else extractAll(f.file, File(root, name).also { it.deleteRecursively(); it.mkdirs() })
        f.file.delete()
    }

    private fun openArchive(file: File): ArchiveInputStream<*>? {
        val head = ByteArray(6); file.inputStream().use { it.read(head) }
        fun b(i: Int) = head[i].toInt() and 0xff
        val raw = file.inputStream().buffered()
        return when {
            b(0) == 0x50 && b(1) == 0x4b -> ZipArchiveInputStream(raw)
            b(0) == 0x1f && b(1) == 0x8b -> TarArchiveInputStream(GZIPInputStream(raw))
            b(0) == 0xfd && b(1) == 0x37 && b(2) == 0x7a -> TarArchiveInputStream(XZCompressorInputStream(raw))
            else -> { raw.close(); null }
        }
    }

    private fun extractAll(file: File, dest: File) {
        val base = dest.canonicalPath + File.separator
        val ais = openArchive(file) ?: error("Unsupported archive (need zip, tar.gz or tar.xz)")
        ais.use {
            while (true) {
                val e = ais.nextEntry ?: break
                val f = File(dest, e.name)
                require(f.canonicalPath.startsWith(base) || f.canonicalPath == dest.canonicalPath) { "Unsafe entry ${e.name}" }
                val mode = when (e) { is TarArchiveEntry -> e.mode; is ZipArchiveEntry -> e.unixMode; else -> 0 }
                if (e is TarArchiveEntry && e.isSymbolicLink) {
                    f.parentFile?.mkdirs(); f.delete()
                    runCatching { Files.createSymbolicLink(f.toPath(), java.nio.file.Paths.get(e.linkName)) }
                } else if (e.isDirectory) f.mkdirs() else {
                    f.parentFile?.mkdirs(); f.outputStream().use { o -> ais.copyTo(o) }
                    if (mode and 0b001001001 != 0) f.setExecutable(true, false)
                }
            }
        }
    }

    /** Pulls one file (by base name) out of an archive, or treats the download itself as the raw binary. */
    private fun extractSingle(file: File, baseName: String, dest: File) {
        dest.parentFile?.mkdirs()
        val ais = openArchive(file)
        if (ais == null) { file.copyTo(dest, overwrite = true) }
        else {
            var found = false
            ais.use {
                while (!found) {
                    val e = ais.nextEntry ?: break
                    if (!e.isDirectory && e.name.substringAfterLast('/') == baseName) {
                        dest.outputStream().use { o -> ais.copyTo(o) }; found = true
                    }
                }
            }
            require(found) { "No '$baseName' inside the archive" }
        }
        dest.setExecutable(true, false)
    }

    private fun findWith(dir: File, marker: String): File? {
        if (File(dir, marker).exists()) return dir
        return dir.listFiles()?.filter { it.isDirectory }?.firstOrNull { File(it, marker).exists() }
    }
    fun javaHome(): File? = findWith(File(root, "jdk"), "bin/java")
    fun sdkHome(): File? = findWith(File(root, "sdk"), "platforms")
    fun aapt2(): File? = File(root, "aapt2/aapt2").takeIf { it.exists() }
}
