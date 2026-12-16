package com.hybrid.apkbuilder.compat

/**
 * Data-driven rules. Values were written from memory of the official AGP/Gradle compatibility tables
 * and MUST be verified against developer.android.com / docs.gradle.org. Edit the tables, not the logic.
 */
object CompatibilityMatrix {
    /** AGP major.minor -> minimum Gradle */
    val agpMinGradle = mapOf(
        "7.0" to "7.0", "7.1" to "7.2", "7.2" to "7.3.3", "7.3" to "7.4", "7.4" to "7.5",
        "8.0" to "8.0", "8.1" to "8.0", "8.2" to "8.2", "8.3" to "8.4", "8.4" to "8.6",
        "8.5" to "8.7", "8.6" to "8.7", "8.7" to "8.9", "8.8" to "8.10.2",
        "8.9" to "8.11.1", "8.10" to "8.11.1", "8.11" to "8.13",
    )
    /** AGP major -> minimum JDK to run it */
    val agpMinJdk = mapOf(7 to 11, 8 to 17)
    /** Gradle version (min) -> highest JDK it can run on. Last entry <= version wins. */
    val gradleMaxJdk = listOf("7.0" to 16, "7.3" to 17, "7.5" to 18, "7.6" to 19, "8.3" to 20,
        "8.5" to 21, "8.8" to 22, "8.10" to 23, "8.14" to 24)

    data class Verdict(val ok: Boolean, val problems: List<String>)

    fun cmp(a: String, b: String): Int {
        val x = a.split('.', '-').map { it.toIntOrNull() ?: 0 }; val y = b.split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) { val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }; if (d != 0) return d }
        return 0
    }

    fun check(agp: String?, gradle: String, jdk: Int?): Verdict {
        val p = mutableListOf<String>()
        if (agp != null) {
            val mm = agp.split('.').take(2).joinToString(".")
            val need = agpMinGradle[mm]
            if (need == null) p += "AGP $agp is not in the compatibility table (unknown)."
            else if (cmp(gradle, need) < 0) p += "AGP $agp needs Gradle >= $need (selected $gradle)."
            val minJdk = agpMinJdk[agp.substringBefore('.').toIntOrNull()]
            if (jdk != null && minJdk != null && jdk < minJdk) p += "AGP $agp needs JDK >= $minJdk (found $jdk)."
        }
        val max = gradleMaxJdk.lastOrNull { cmp(gradle, it.first) >= 0 }?.second
        if (jdk != null && max != null && jdk > max) p += "Gradle $gradle supports up to JDK $max (found $jdk)."
        return Verdict(p.isEmpty(), p)
    }

    /** Lowest Gradle version satisfying the project's AGP; null if AGP unknown. */
    fun suggestGradle(agp: String?): String? =
        agp?.split('.')?.take(2)?.joinToString(".")?.let { agpMinGradle[it] }
}
