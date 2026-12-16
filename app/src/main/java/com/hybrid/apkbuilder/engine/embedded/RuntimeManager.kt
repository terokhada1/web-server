package com.hybrid.apkbuilder.engine.embedded

import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.ArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * Installs the on-device toolchain into <filesDir>/runtime/{jdk,sdk,aapt2}.
 * URLs are supplied by the user (an Android/aarch64 JDK, an Android SDK tree, an ARM aapt2).
 * SHA-256 is mandatory: nothing is installed unverified. No URL is hardcoded here.
 */
class RuntimeManager(val root: File, private val http: OkHttpClient = OkHttpClient()) {

    private fun download(url: String, sha256: String, out: File, onProgress: (Long, Long) -> Unit) {
        require(sha256.length == 64) { "SHA-256 (64 hex chars) is required" }
        val md = MessageDigest.getInstance("SHA-256")
        http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            require(r.isSuccessful) { "HTTP ${r.code}" }
            val total = r.body!!.contentLength(); var read = 0L
            r.body!!.byteStream().use { i -> out.outputStream().use { o ->
                val b = ByteArray(65536); var n: Int
                while (i.read(b).also { n = it } > 0) { o.write(b, 0, n); md.update(b, 0, n); read += n; onProgress(read, total) }
            } }
        }
        val got = md.digest().joinToString("") { "%02x".format(it) }
        if (!got.equals(sha256.trim(), ignoreCase = true)) { out.delete(); error("Checksum mismatch: expected $sha256, got $got") }
    }

    /** name = "jdk" or "sdk". Accepts .zip, .tar.gz, .tgz. */
    fun installArchive(name: String, url: String, sha256: String, onProgress: (Long, Long) -> Unit = { _, _ -> }) {
        root.mkdirs()
        val tmp = File(root, "$name.download")
        download(url, sha256, tmp, onProgress)
        val dest = File(root, name).also { it.deleteRecursively(); it.mkdirs() }
        val base = dest.canonicalPath + File.separator
        val raw = tmp.inputStream().buffered()
        val ais: ArchiveInputStream<*> = when {
            url.endsWith(".zip") -> ZipArchiveInputStream(raw)
            url.endsWith(".tar.gz") || url.endsWith(".tgz") -> TarArchiveInputStream(GZIPInputStream(raw))
            else -> { tmp.delete(); error("Unsupported archive type (use .zip, .tar.gz or .tgz)") }
        }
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
        tmp.delete()
    }

    fun installFile(relPath: String, url: String, sha256: String, onProgress: (Long, Long) -> Unit = { _, _ -> }) {
        val out = File(root, relPath); out.parentFile?.mkdirs()
        download(url, sha256, out, onProgress); out.setExecutable(true, false)
    }

    private fun findWith(dir: File, marker: String): File? {
        if (File(dir, marker).exists()) return dir
        return dir.listFiles()?.filter { it.isDirectory }?.firstOrNull { File(it, marker).exists() }
    }
    fun javaHome(): File? = findWith(File(root, "jdk"), "bin/java")
    fun sdkHome(): File? = findWith(File(root, "sdk"), "platforms")
    fun aapt2(): File? = File(root, "aapt2/aapt2").takeIf { it.exists() }
}
