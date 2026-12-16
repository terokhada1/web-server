package com.hybrid.apkbuilder.gradle

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** Downloads official Gradle distributions, verifies SHA-256 (published by Gradle), installs under root/<version>. */
class GradleManager(private val root: File, private val http: OkHttpClient = OkHttpClient()) {
    fun installed(): List<String> = root.listFiles()?.filter { File(it, "bin/gradle").exists() }?.map { it.name }?.sorted() ?: emptyList()
    fun homeOf(version: String) = File(root, version).takeIf { File(it, "bin/gradle").exists() }

    /** Version list from the official services endpoint. */
    fun availableVersions(): List<String> {
        val body = http.newCall(Request.Builder().url("https://services.gradle.org/versions/all").build()).execute().use { it.body!!.string() }
        val objs = Regex("""\{[^{}]*\}""").findAll(body).map { it.value }
        return objs.filter { !it.contains("\"snapshot\" : true") && !it.contains("\"nightly\" : true") && !it.contains("\"broken\" : true") && it.contains("\"rcFor\" : \"\"") }
            .mapNotNull { Regex(""""version"\s*:\s*"([\d.]+)"""").find(it)?.groupValues?.get(1) }.distinct().toList()
    }

    fun install(version: String, onProgress: (Long, Long) -> Unit = { _, _ -> }): File {
        homeOf(version)?.let { return it }
        root.mkdirs()
        val url = "https://services.gradle.org/distributions/gradle-$version-bin.zip"
        val expected = http.newCall(Request.Builder().url("$url.sha256").build()).execute().use {
            require(it.isSuccessful) { "No checksum published for $version (HTTP ${it.code})" }; it.body!!.string().trim().lowercase()
        }
        val tmp = File(root, "gradle-$version.zip.part")
        val md = MessageDigest.getInstance("SHA-256")
        http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            require(r.isSuccessful) { "Download failed: HTTP ${r.code}" }
            val total = r.body!!.contentLength(); var read = 0L
            r.body!!.byteStream().use { i -> tmp.outputStream().use { o ->
                val b = ByteArray(65536); var n: Int
                while (i.read(b).also { n = it } > 0) {
                    o.write(b, 0, n); md.update(b, 0, n); read += n
                    onProgress(read, total)
                }
            } }
        }
        val actual = md.digest().joinToString("") { "%02x".format(it) }
        if (actual != expected) { tmp.delete(); error("Checksum mismatch for $version: expected $expected, got $actual") }
        onProgress(-1, -1) // signal extract phase
        val out = File(root, version).also { it.mkdirs() }; val base = out.canonicalPath + File.separator
        ZipInputStream(tmp.inputStream().buffered()).use { z ->
            var e = z.nextEntry
            while (e != null) {
                val rel = e.name.substringAfter('/', "")   // strip top "gradle-x.y/"
                if (rel.isNotEmpty()) {
                    val f = File(out, rel); require(f.canonicalPath.startsWith(base)) { "Unsafe entry ${e!!.name}" }
                    if (e.isDirectory) f.mkdirs() else { f.parentFile?.mkdirs(); f.outputStream().use { z.copyTo(it) } }
                }
                e = z.nextEntry
            }
        }
        tmp.delete()
        return out
    }
    fun remove(version: String) = File(root, version).deleteRecursively()
}
