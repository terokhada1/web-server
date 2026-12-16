package com.hybrid.apkbuilder.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore("settings")

enum class ThemeMode { SYSTEM, LIGHT, DARK }

class SettingsRepository(private val ctx: Context) {
    private object Keys {
        val ENGINE = stringPreferencesKey("engine_id")
        val GRADLE_CHOICE = stringPreferencesKey("gradle_choice")
        val JAVA_HOME = stringPreferencesKey("java_home")
        val JDK_MAJOR = stringPreferencesKey("jdk_major")
        val OFFLINE = booleanPreferencesKey("offline")
        val THEME = stringPreferencesKey("theme_mode")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val LAST_MODULE = stringPreferencesKey("last_module")
    }

    data class Settings(
        val engineId: String = "embedded",
        val gradleChoice: String = "wrapper",
        val javaHome: String = "",
        val jdkMajor: String = "17",
        val offline: Boolean = false,
        val themeMode: ThemeMode = ThemeMode.SYSTEM,
        val dynamicColor: Boolean = true,
        val lastModule: String? = null,
    )

    val settings: Flow<Settings> = ctx.dataStore.data.map { p ->
        Settings(
            engineId = p[Keys.ENGINE] ?: "embedded",
            gradleChoice = p[Keys.GRADLE_CHOICE] ?: "wrapper",
            javaHome = p[Keys.JAVA_HOME] ?: "",
            jdkMajor = p[Keys.JDK_MAJOR] ?: "17",
            offline = p[Keys.OFFLINE] ?: false,
            themeMode = runCatching { ThemeMode.valueOf(p[Keys.THEME] ?: "SYSTEM") }.getOrDefault(ThemeMode.SYSTEM),
            dynamicColor = p[Keys.DYNAMIC_COLOR] ?: true,
            lastModule = p[Keys.LAST_MODULE],
        )
    }

    suspend fun update(transform: (Settings) -> Settings) {
        ctx.dataStore.edit { prefs ->
            val cur = Settings(
                engineId = prefs[Keys.ENGINE] ?: "embedded",
                gradleChoice = prefs[Keys.GRADLE_CHOICE] ?: "wrapper",
                javaHome = prefs[Keys.JAVA_HOME] ?: "",
                jdkMajor = prefs[Keys.JDK_MAJOR] ?: "17",
                offline = prefs[Keys.OFFLINE] ?: false,
                themeMode = runCatching { ThemeMode.valueOf(prefs[Keys.THEME] ?: "SYSTEM") }.getOrDefault(ThemeMode.SYSTEM),
                dynamicColor = prefs[Keys.DYNAMIC_COLOR] ?: true,
                lastModule = prefs[Keys.LAST_MODULE],
            )
            val n = transform(cur)
            prefs[Keys.ENGINE] = n.engineId
            prefs[Keys.GRADLE_CHOICE] = n.gradleChoice
            prefs[Keys.JAVA_HOME] = n.javaHome
            prefs[Keys.JDK_MAJOR] = n.jdkMajor
            prefs[Keys.OFFLINE] = n.offline
            prefs[Keys.THEME] = n.themeMode.name
            prefs[Keys.DYNAMIC_COLOR] = n.dynamicColor
            if (n.lastModule != null) prefs[Keys.LAST_MODULE] = n.lastModule
            else prefs.remove(Keys.LAST_MODULE)
        }
    }
}
