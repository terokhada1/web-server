package com.hybrid.apkbuilder.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.provider.Settings
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.hybrid.apkbuilder.data.ThemeMode
import com.hybrid.apkbuilder.engine.BuildTask
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val s by vm.state.collectAsState()
            val dark = when (s.themeMode) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }
            val colorScheme = when {
                s.dynamicColor && Build.VERSION.SDK_INT >= 31 -> {
                    val ctx = LocalContext.current
                    if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
                }
                dark -> darkColorScheme()
                else -> lightColorScheme()
            }
            MaterialTheme(colorScheme = colorScheme) {
                Surface(Modifier.fillMaxSize()) { App(vm) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App(vm: MainViewModel) {
    val s by vm.state.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    val tabs = listOf("Build", "Gradle", "Runtime", "Artifacts", "History", "Settings")
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        TabRow(tab) {
            tabs.forEachIndexed { i, t ->
                Tab(tab == i, { tab = i }, text = { Text(t, fontSize = 12.sp) })
            }
        }
        when (tab) {
            0 -> BuildScreen(vm, s)
            1 -> GradleScreen(vm, s)
            2 -> RuntimeScreen(vm, s)
            3 -> ArtifactScreen(vm, s)
            4 -> HistoryScreen(vm, s)
            5 -> SettingsScreen(vm, s)
        }
    }
}

@Composable
fun DownloadBar(s: UiState) {
    if (!s.downloading) return
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(s.downloadLabel.ifEmpty { "Downloading…" }, fontSize = 12.sp)
        if (s.downloadProgress < 0f) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(progress = { s.downloadProgress }, modifier = Modifier.fillMaxWidth())
            Text("${(s.downloadProgress * 100).toInt()}%", fontSize = 11.sp)
        }
    }
}

@Composable
fun BuildScreen(vm: MainViewModel, s: UiState) {
    val ctx = LocalContext.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val name = ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            c.moveToFirst(); c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
        }?.removeSuffix(".zip") ?: "project"
        ctx.contentResolver.openInputStream(uri)?.let { vm.importZip(it, name) }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        try {
            ctx.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: SecurityException) { /* some providers refuse persist */ }
        vm.importFolder(uri)
    }

    val controls: @Composable ColumnScope.() -> Unit = {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ zipPicker.launch(arrayOf("application/zip", "application/octet-stream")) }) {
                Text("Import ZIP")
            }
            OutlinedButton({ folderPicker.launch(null) }) {
                Text("Open folder")
            }
        }
        val gradleReady = s.project?.let {
            if (s.gradleChoice == "wrapper") it.hasWrapper else s.gradleChoice in s.installedGradle
        } == true
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = { vm.build() },
                enabled = s.project != null && gradleReady && !s.running && !s.downloading,
                modifier = Modifier.weight(1f).heightIn(min = 52.dp)
            ) { Text(if (s.running) "Building…" else "Build APK") }
            OutlinedButton(onClick = { vm.cancel() }, enabled = s.running, modifier = Modifier.heightIn(min = 52.dp)) { Text("Cancel") }
        }
        if (s.project != null && !gradleReady) {
            Text("Build is locked until Gradle ${vm.suggestedGradle() ?: "required"} is installed. Use the download button below.",
                color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
        }
        s.project?.let {
            Text("Project: ${it.name}", style = MaterialTheme.typography.titleSmall)
            Text(
                "AGP: ${it.agpVersion ?: "unknown"} · wrapper: ${it.wrapperGradle ?: "none"} · modules: ${it.modules.size}",
                fontSize = 12.sp
            )
        }
        val recommendedGradle = vm.suggestedGradle()
        if (s.project != null && !s.project.hasWrapper && recommendedGradle != null &&
            recommendedGradle !in s.installedGradle) {
            Text(
                "This project has no Gradle wrapper. Install the compatible Gradle version first.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.error
            )
            Button(
                onClick = { vm.installGradle(recommendedGradle) },
                enabled = !s.downloading
            ) { Text("Download Gradle $recommendedGradle") }
        }
        // Engine + offline
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(s.offline, { vm.update { copy(offline = !offline) } }, { Text("Offline") })
        }
        // Modules
        if (s.project != null && s.project.modules.isNotEmpty()) {
            Text("Module", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                s.project.modules.forEach { m ->
                    FilterChip(
                        selected = s.selectedModule == m,
                        onClick = { vm.update { copy(selectedModule = m) } },
                        label = { Text(m, fontSize = 11.sp) }
                    )
                }
            }
        }
        // Tasks
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            BuildTask.values().forEach { t ->
                FilterChip(s.task == t, { vm.update { copy(task = t) } }, { Text(t.gradleName, fontSize = 11.sp) })
            }
        }
        // Gradle choice
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            (listOf("wrapper") + s.installedGradle).forEach { g ->
                FilterChip(s.gradleChoice == g, { vm.update { copy(gradleChoice = g) } }, { Text(g, fontSize = 11.sp) })
            }
        }
        Text(
            if (s.jdkMajor.isNotEmpty()) "JDK ${s.jdkMajor} detected (${s.javaHome})" else s.jdkDiagnostic,
            fontSize = 12.sp,
            color = if (s.jdkMajor.isNotEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
        )
        if (s.verdict.isNotEmpty()) {
            Text(
                s.verdict,
                color = if (s.verdict.startsWith("Compatible")) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error,
                fontSize = 12.sp
            )
        }

        if (s.running) LinearProgressIndicator(Modifier.fillMaxWidth())
        DownloadBar(s)
        Text(s.status, style = MaterialTheme.typography.bodyMedium)
    }

    if (landscape) {
        Row(Modifier.fillMaxSize().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(
                Modifier.weight(0.45f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                content = controls
            )
            LogView(vm, s, Modifier.weight(0.55f).fillMaxHeight())
        }
    } else {
        Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(
                Modifier.weight(0.5f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                content = controls
            )
            LogView(vm, s, Modifier.weight(0.5f).fillMaxWidth())
        }
    }
}

@Composable
fun LogView(vm: MainViewModel, s: UiState, modifier: Modifier) {
    val list = rememberLazyListState()
    val ctx = LocalContext.current
    LaunchedEffect(s.log.size) { if (s.log.isNotEmpty()) list.scrollToItem(s.log.lastIndex) }
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().background(Color(0xFF1A1A1A)).padding(horizontal = 6.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Log (${s.log.size})", color = Color(0xFFAAAAAA), fontSize = 11.sp, modifier = Modifier.weight(1f))
            IconButton(
                onClick = {
                    val text = vm.logText()
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("build log", text))
                },
                enabled = s.log.isNotEmpty()
            ) {
                Icon(Icons.Default.ContentCopy, "Copy log", tint = Color(0xFFCCCCCC), modifier = Modifier.size(18.dp))
            }
            IconButton(
                onClick = {
                    val text = vm.logText()
                    ctx.startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text),
                            "Share build log"
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                },
                enabled = s.log.isNotEmpty()
            ) {
                Icon(Icons.Default.Share, "Share log", tint = Color(0xFFCCCCCC), modifier = Modifier.size(18.dp))
            }
        }
        LazyColumn(
            Modifier.weight(1f).background(Color(0xFF101010)).padding(6.dp),
            state = list
        ) {
            items(s.log) {
                Text(
                    it.line,
                    color = if (it.isError) Color(0xFFFF6B6B) else Color(0xFFD0D0D0),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp
                )
            }
        }
    }
}

@Composable
fun GradleScreen(vm: MainViewModel, s: UiState) {
    var v by remember { mutableStateOf("") }
    Column(Modifier.padding(12.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        vm.suggestedGradle()?.let {
            Text("Minimum Gradle for this project's AGP: $it (tap to use)", color = MaterialTheme.colorScheme.primary)
            TextButton({ v = it }) { Text("Use $it") }
        }
        OutlinedTextField(v, { v = it }, label = { Text("Gradle version, e.g. 8.7") }, singleLine = true)
        Button(
            { vm.installGradle(v.trim()) },
            enabled = v.isNotBlank() && !s.downloading
        ) { Text("Download & verify (SHA-256)") }
        DownloadBar(s)
        Text("Installed: ${s.installedGradle.joinToString().ifEmpty { "none" }}")
        Text(s.status, fontSize = 12.sp)
    }
}

@Composable
fun ArtifactScreen(vm: MainViewModel, s: UiState) {
    val ctx = LocalContext.current
    fun uri(f: File) = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
    LazyColumn(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (s.artifacts.isEmpty()) item { Text("No artifacts yet. Successful builds appear here.") }
        items(s.artifacts) { f ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp)) {
                    Text(f.name, style = MaterialTheme.typography.titleSmall)
                    Text("%.2f MB · ${f.parent}".format(f.length() / 1048576.0), fontSize = 11.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (f.extension == "apk") {
                            TextButton({
                                ctx.startActivity(
                                    Intent(Intent.ACTION_VIEW)
                                        .setDataAndType(uri(f), "application/vnd.android.package-archive")
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }) { Text("Install") }
                        }
                        TextButton({
                            ctx.startActivity(
                                Intent.createChooser(
                                    Intent(Intent.ACTION_SEND).setType("application/octet-stream")
                                        .putExtra(Intent.EXTRA_STREAM, uri(f))
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                                    "Share / export"
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }) { Text("Share / Export") }
                        TextButton({ vm.deleteArtifact(f) }) { Text("Delete") }
                    }
                }
            }
        }
    }
}

@Composable
fun RuntimeScreen(vm: MainViewModel, s: UiState) {
    Column(Modifier.padding(12.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "On-device toolchain (Embedded engine). Provide your own URLs and SHA-256; nothing installs unverified.",
            fontSize = 12.sp
        )
        Text(
            s.jdkDiagnostic,
            color = if (s.jdkMajor.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            fontSize = 12.sp
        )
        Text(
            "Important: Linux ARM64 JDK packages (including standard Temurin Linux builds) are not Android JDKs. Use an Android/Bionic-compatible ARM64 JDK.",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        DownloadBar(s)
        listOf(
            "jdk" to "Android/aarch64 JDK (.tar.gz / .zip)",
            "sdk" to "Android SDK tree (.zip / .tar.gz)",
            "aapt2" to "ARM aapt2 binary"
        ).forEach { (k, label) ->
            var url by remember { mutableStateOf("") }
            var sha by remember { mutableStateOf("") }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(label, style = MaterialTheme.typography.titleSmall)
                    OutlinedTextField(url, { url = it }, label = { Text("URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(sha, { sha = it }, label = { Text("SHA-256 (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(
                        { vm.installRuntime(k, url.trim(), sha.trim()) },
                        enabled = url.isNotBlank() && (sha.isEmpty() || sha.trim().length == 64) && !s.downloading
                    ) { Text("Download & verify") }
                }
            }
        }
        if (s.pendingKind != null) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Confirm download: ${s.pendingKind}", style = MaterialTheme.typography.titleSmall)
                    Text(s.pendingUrl, fontSize = 11.sp)
                    Text(s.pendingSha, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button({ vm.confirmPending() }) { Text("I trust it, install") }
                        OutlinedButton({ vm.cancelPending() }) { Text("Cancel") }
                    }
                }
            }
        }
        Text(s.status, fontSize = 12.sp)
    }
}

@Composable
fun HistoryScreen(vm: MainViewModel, s: UiState) {
    val fmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Build history", style = MaterialTheme.typography.titleMedium)
            if (s.history.isNotEmpty()) {
                TextButton({ vm.clearHistory() }) { Text("Clear all") }
            }
        }
        if (s.history.isEmpty()) {
            Text("No builds yet.", modifier = Modifier.padding(top = 16.dp))
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(s.history, key = { it.id }) { r ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(r.projectName, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    if (r.success) "OK" else "FAIL",
                                    color = if (r.success) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error,
                                    fontSize = 12.sp
                                )
                            }
                            Text(
                                "${r.task}${r.module?.let { " · $it" } ?: ""} · ${r.engine} · ${r.durationMs / 1000}s · ${r.artifactCount} artifact(s)",
                                fontSize = 11.sp
                            )
                            Text(fmt.format(Date(r.timestamp)), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (!r.errorSummary.isNullOrBlank()) {
                                Text(r.errorSummary.take(200), fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                            }
                            TextButton({ vm.deleteHistory(r.id) }) { Text("Delete") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsScreen(vm: MainViewModel, s: UiState) {
    Column(Modifier.padding(12.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Appearance", style = MaterialTheme.typography.titleMedium)
        Text("Theme", fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(ThemeMode.SYSTEM to "System", ThemeMode.LIGHT to "Light", ThemeMode.DARK to "Dark").forEach { (mode, label) ->
                FilterChip(
                    selected = s.themeMode == mode,
                    onClick = { vm.update { copy(themeMode = mode) } },
                    label = { Text(label) }
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Dynamic color (Material You)", modifier = Modifier.weight(1f))
            Switch(s.dynamicColor, { vm.update { copy(dynamicColor = it) } })
        }
        if (Build.VERSION.SDK_INT < 31) {
            Text("Dynamic color needs Android 12+", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        HorizontalDivider()
        Text("Defaults", style = MaterialTheme.typography.titleMedium)
        Text("Gradle, module and Offline are saved automatically when you change them on the Build tab.", fontSize = 12.sp)
        Text("Engine: embedded (on-device)", fontSize = 12.sp)
        Text("Gradle: ${s.gradleChoice}", fontSize = 12.sp)
        Text("Offline: ${s.offline}", fontSize = 12.sp)
        HorizontalDivider()
        Text("About", style = MaterialTheme.typography.titleMedium)
        Text("Hybrid APK Builder 0.2.0", fontSize = 12.sp)
        Text("Builds run fully on-device with the embedded toolchain.", fontSize = 12.sp)
    }
}
