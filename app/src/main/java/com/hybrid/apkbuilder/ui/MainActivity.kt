package com.hybrid.apkbuilder.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import android.os.Bundle
import android.content.res.Configuration
import androidx.compose.foundation.isSystemInDarkTheme
import com.hybrid.apkbuilder.engine.BuildTask
import java.io.File

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager())
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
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
    val tabs = listOf("Build", "Gradle", "Runtime", "Artifacts")
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        TabRow(tab) { tabs.forEachIndexed { i, t -> Tab(tab == i, { tab = i }, text = { Text(t) }) } }
        when (tab) {
            0 -> BuildScreen(vm, s)
            1 -> GradleScreen(vm, s)
            2 -> RuntimeScreen(vm, s)
            3 -> ArtifactScreen(s)
        }
    }
}

@Composable
fun BuildScreen(vm: MainViewModel, s: UiState) {
    val ctx = LocalContext.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val name = ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            c.moveToFirst(); c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
        }?.removeSuffix(".zip") ?: "project"
        ctx.contentResolver.openInputStream(uri)?.let { vm.importZip(it, name) }
    }
    val controls: @Composable ColumnScope.() -> Unit = {
        Button({ picker.launch(arrayOf("application/zip", "application/octet-stream")) }) { Text("Import project ZIP") }
        s.project?.let {
            Text("Project: ${it.name}", style = MaterialTheme.typography.titleSmall)
            Text("AGP: ${it.agpVersion ?: "unknown"} · wrapper: ${it.wrapperGradle ?: "none"} · modules: ${it.modules.joinToString().ifEmpty { "none" }}", fontSize = 12.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(s.engineId == "termux", { vm.update { copy(engineId = "termux") } }, { Text("Termux") })
            FilterChip(s.engineId == "embedded", { vm.update { copy(engineId = "embedded") } }, { Text("Embedded") })
            FilterChip(s.offline, { vm.update { copy(offline = !offline) } }, { Text("Offline") })
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            BuildTask.values().forEach { t -> FilterChip(s.task == t, { vm.update { copy(task = t) } }, { Text(t.gradleName, fontSize = 11.sp) }) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            (listOf("wrapper") + s.installedGradle).forEach { g -> FilterChip(s.gradleChoice == g, { vm.update { copy(gradleChoice = g) } }, { Text(g, fontSize = 11.sp) }) }
        }
        OutlinedTextField(s.javaHome, { vm.update { copy(javaHome = it) } }, label = { Text("JAVA_HOME (inside Termux)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(s.jdkMajor, { vm.update { copy(jdkMajor = it.filter(Char::isDigit)) } }, label = { Text("JDK major version") }, singleLine = true)
        if (s.verdict.isNotEmpty()) Text(s.verdict, color = if (s.verdict.startsWith("Compatible")) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ vm.build() }, enabled = s.project != null && !s.running) { Text("Build") }
            OutlinedButton({ vm.cancel() }, enabled = s.running) { Text("Cancel") }
        }
        if (s.running) LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(s.status, style = MaterialTheme.typography.bodyMedium)
    }
    if (landscape) Row(Modifier.fillMaxSize().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(0.45f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp), content = controls)
        LogView(s, Modifier.weight(0.55f).fillMaxHeight())
    } else Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Column(Modifier.weight(0.5f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp), content = controls)
        LogView(s, Modifier.weight(0.5f).fillMaxWidth())
    }
}


@Composable
fun LogView(s: UiState, modifier: Modifier) {
    val list = rememberLazyListState()
    LaunchedEffect(s.log.size) { if (s.log.isNotEmpty()) list.scrollToItem(s.log.lastIndex) }
    LazyColumn(modifier.background(Color(0xFF101010)).padding(6.dp), state = list) {
        items(s.log) { Text(it.line, color = if (it.isError) Color(0xFFFF6B6B) else Color(0xFFD0D0D0), fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
    }
}

@Composable
fun GradleScreen(vm: MainViewModel, s: UiState) {
    var v by remember { mutableStateOf("") }
    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        vm.suggestedGradle()?.let { Text("Minimum Gradle for this project's AGP: $it (tap to use)", color = MaterialTheme.colorScheme.primary) ; TextButton({ v = it }) { Text("Use $it") } }
        OutlinedTextField(v, { v = it }, label = { Text("Gradle version, e.g. 8.7") }, singleLine = true)
        Button({ vm.installGradle(v.trim()) }, enabled = v.isNotBlank()) { Text("Download & verify (SHA-256)") }
        Text("Installed: ${s.installedGradle.joinToString().ifEmpty { "none" }}")
        if (s.pendingKind != null) Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Confirm download: ${s.pendingKind}", style = MaterialTheme.typography.titleSmall)
            Text(s.pendingUrl, fontSize = 11.sp)
            Text("SHA-256 computed on this device:", fontSize = 12.sp)
            Text(s.pendingSha, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            Text("Not checked against any published value. Compare it with the publisher's hash if one exists; install only if you trust the source.", fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ vm.confirmPending() }) { Text("I trust it, install") }
                OutlinedButton({ vm.cancelPending() }) { Text("Cancel") }
            }
        } }
        Text(s.status, fontSize = 12.sp)
    }
}

@Composable
fun ArtifactScreen(s: UiState) {
    val ctx = LocalContext.current
    fun uri(f: File) = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
    LazyColumn(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (s.artifacts.isEmpty()) item { Text("No artifacts yet. Successful builds appear here.") }
        items(s.artifacts) { f ->
            Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(10.dp)) {
                Text(f.name, style = MaterialTheme.typography.titleSmall)
                Text("%.2f MB · ${f.parent}".format(f.length() / 1048576.0), fontSize = 11.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (f.extension == "apk") TextButton({
                        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri(f), "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
                    }) { Text("Install") }
                    TextButton({
                        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/octet-stream").putExtra(Intent.EXTRA_STREAM, uri(f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share / export").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }) { Text("Share / Export") }
                    TextButton({ f.delete() }) { Text("Delete") }
                }
            } }
        }
    }
}

@Composable
fun RuntimeScreen(vm: MainViewModel, s: UiState) {
    Column(Modifier.padding(12.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("On-device toolchain (Embedded engine). Provide your own URLs and SHA-256; nothing installs unverified.", fontSize = 12.sp)
        listOf("jdk" to "Android/aarch64 JDK (.tar.gz / .zip)", "sdk" to "Android SDK tree (.zip / .tar.gz)", "aapt2" to "ARM aapt2 binary").forEach { (k, label) ->
            var url by remember { mutableStateOf("") }; var sha by remember { mutableStateOf("") }
            Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(label, style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(url, { url = it }, label = { Text("URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(sha, { sha = it }, label = { Text("SHA-256 (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Button({ vm.installRuntime(k, url.trim(), sha.trim()) }, enabled = url.isNotBlank() && (sha.isEmpty() || sha.trim().length == 64)) { Text("Download & verify") }
            } }
        }
        Text(s.status, fontSize = 12.sp)
    }
}
