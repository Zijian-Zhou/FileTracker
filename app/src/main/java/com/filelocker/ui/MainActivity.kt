@file:OptIn(ExperimentalMaterial3Api::class)

package com.filelocker.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.ui.res.stringResource
import com.filelocker.R
import com.filelocker.core.Lang
import com.filelocker.core.Msg
import android.content.ActivityNotFoundException
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.filelocker.core.Prefs
import com.filelocker.core.ShizukuBridge
import com.filelocker.data.ChangeEvent
import com.filelocker.data.EventType
import com.filelocker.data.Folder
import com.filelocker.service.WatchService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ThemeController {
    /** 0 = follow system, 1 = light, 2 = dark */
    var mode by mutableStateOf(0)

    fun set(ctx: android.content.Context, m: Int) { mode = m; Prefs.setThemeMode(ctx, m) }
    fun labelRes(m: Int = mode) = when (m) { 1 -> R.string.theme_light; 2 -> R.string.theme_dark; else -> R.string.theme_system }
}

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Lang.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeController.mode = Prefs.themeMode(this)
        setContent {
            val dark = when (ThemeController.mode) { 1 -> false; 2 -> true; else -> isSystemInDarkTheme() }
            val scheme = when {
                Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)
                dark -> darkColorScheme()
                else -> lightColorScheme()
            }
            MaterialTheme(colorScheme = scheme) { Surface(Modifier.fillMaxSize()) { Root() } }
        }
    }

    override fun onResume() {
        super.onResume()
        ShizukuBridge.refresh()
    }
}

@Composable
fun Root(vm: MainVM = viewModel()) {
    var history by rememberSaveable { mutableStateOf<Long?>(null) } // 0 = all folders
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(Unit) { vm.messages.collect { snack.showSnackbar(it) } }
    val h = history
    if (h == null) HomeScreen(vm, snack) { history = it }
    else {
        BackHandler { history = null }
        HistoryScreen(vm, h, snack) { history = null }
    }
}

@Composable
fun HomeScreen(vm: MainVM, snack: SnackbarHostState, openHistory: (Long) -> Unit) {
    val ctx = LocalContext.current
    val folders by vm.folders.collectAsStateWithLifecycle()
    val counts by vm.counts.collectAsStateWithLifecycle()
    val scanning by vm.scanning.collectAsStateWithLifecycle()
    val shizuku by ShizukuBridge.state.collectAsStateWithLifecycle()
    var monitoring by remember { mutableStateOf(Prefs.monitoring(ctx)) }
    var showAdd by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Folder?>(null) }
    var clearingFolder by remember { mutableStateOf<Folder?>(null) }
    var clearingAll by remember { mutableStateOf(false) }

    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun setMonitoring(on: Boolean) {
        monitoring = on
        Prefs.setMonitoring(ctx, on)
        if (on) {
            if (Build.VERSION.SDK_INT >= 33) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
            WatchService.start(ctx)
        } else WatchService.stop(ctx)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.title_home)) },
                actions = {
                    TextButton(onClick = {
                        // cycle: system -> light -> dark
                        ThemeController.set(ctx, (ThemeController.mode + 1) % 3)
                    }) { Text(stringResource(ThemeController.labelRes())) }
                },
            )
        },
        snackbarHost = { SnackbarHost(snack) },
        floatingActionButton = { FloatingActionButton(onClick = { showAdd = true }) { Icon(Icons.Default.Add, stringResource(R.string.add)) } },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Shizuku", style = MaterialTheme.typography.titleMedium)
                        when (shizuku) {
                            ShizukuBridge.State.READY -> Text(stringResource(R.string.shizuku_connected))
                            ShizukuBridge.State.NO_PERMISSION -> {
                                Text(stringResource(R.string.shizuku_no_perm))
                                Button(onClick = { ShizukuBridge.requestPermission() }) { Text(stringResource(R.string.request_perm)) }
                            }
                            ShizukuBridge.State.NOT_RUNNING -> {
                                Text(stringResource(R.string.shizuku_not_running))
                                OutlinedButton(onClick = {
                                    ctx.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                                        ?.let { ctx.startActivity(it) }
                                }) { Text(stringResource(R.string.open_shizuku)) }
                            }
                        }
                    }
                }
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.monitoring), style = MaterialTheme.typography.titleMedium)
                                Text(stringResource(R.string.monitor_desc, Prefs.intervalSec(ctx), Prefs.maxBackupMb(ctx)),
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(checked = monitoring, onCheckedChange = ::setMonitoring)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { vm.scanAll() }, enabled = !scanning) { Text(stringResource(if (scanning) R.string.scanning else R.string.scan_now)) }
                            OutlinedButton(onClick = { showSettings = true }) { Text(stringResource(R.string.settings)) }
                            OutlinedButton(onClick = { openHistory(0) }) { Text(stringResource(R.string.all_records)) }
                        }
                        OutlinedButton(
                            onClick = { clearingAll = true },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        ) { Text(stringResource(R.string.clear_all_backups)) }
                        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                            TextButton(onClick = {
                                ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    Uri.parse("package:${ctx.packageName}")))
                            }) { Text(stringResource(R.string.all_files_access)) }
                        }
                    }
                }
            }
            item { Text(stringResource(R.string.folders_title), style = MaterialTheme.typography.titleSmall) }
            if (folders.isEmpty()) item { Text(stringResource(R.string.folders_empty), style = MaterialTheme.typography.bodySmall) }
            items(folders, key = { it.id }) { f ->
                Card(Modifier.fillMaxWidth().clickable { openHistory(f.id) }) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(f.path, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                stringResource(R.string.folder_info,
                                    stringResource(if (f.privileged) R.string.mode_shizuku else R.string.mode_local),
                                    stringResource(if (f.backup) R.string.backup_on else R.string.backup_off),
                                    counts[f.id] ?: 0, if (f.lastScan == 0L) "-" else fmt(f.lastScan)),
                                style = MaterialTheme.typography.bodySmall
                            )
                            f.lastError?.let { Text(Msg.text(ctx, it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                            TextButton(onClick = { clearingFolder = f }, contentPadding = PaddingValues(0.dp)) { Text(stringResource(R.string.clear_folder_backups)) }
                        }
                        Switch(checked = f.enabled, onCheckedChange = { vm.setEnabled(f, it) })
                        IconButton(onClick = { deleting = f }) { Icon(Icons.Default.Delete, stringResource(R.string.delete)) }
                    }
                }
            }
            item { Spacer(Modifier.height(80.dp)) }
        }
    }

    if (showAdd) AddDialog({ showAdd = false }) { p, priv, b -> vm.addFolder(p, priv, b); showAdd = false }
    if (showSettings) SettingsDialog { showSettings = false }
    if (clearingAll) AlertDialog(
        onDismissRequest = { clearingAll = false },
        title = { Text(stringResource(R.string.dlg_clear_all_title)) },
        text = { Text(stringResource(R.string.dlg_clear_all_text)) },
        confirmButton = { TextButton(onClick = { vm.clearBackups(null); clearingAll = false }) { Text(stringResource(R.string.clear)) } },
        dismissButton = { TextButton(onClick = { clearingAll = false }) { Text(stringResource(R.string.cancel)) } },
    )
    clearingFolder?.let { f ->
        AlertDialog(
            onDismissRequest = { clearingFolder = null },
            title = { Text(stringResource(R.string.dlg_clear_folder_title)) },
            text = { Text(stringResource(R.string.dlg_clear_folder_text, f.path)) },
            confirmButton = { TextButton(onClick = { vm.clearBackups(f.id); clearingFolder = null }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = { clearingFolder = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    deleting?.let { f ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.dlg_delete_folder_title)) },
            text = { Text(stringResource(R.string.dlg_delete_folder_text, f.path)) },
            confirmButton = { TextButton(onClick = { vm.delete(f); deleting = null }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
fun AddDialog(onDismiss: () -> Unit, onOk: (String, Boolean, Boolean) -> Unit) {
    var path by remember { mutableStateOf("/sdcard/") }
    var priv by remember { mutableStateOf(true) }
    var backup by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.add_folder)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(path, { path = it }, label = { Text(stringResource(R.string.abs_path)) }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.via_shizuku), Modifier.weight(1f)); Switch(priv, { priv = it })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.backup_versions), Modifier.weight(1f)); Switch(backup, { backup = it })
                }
                Text(stringResource(R.string.baseline_hint), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { onOk(path, priv, backup) }, enabled = path.startsWith("/")) { Text(stringResource(R.string.add)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
fun SettingsDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var interval by remember { mutableStateOf(Prefs.intervalSec(ctx).toString()) }
    var maxMb by remember { mutableStateOf(Prefs.maxBackupMb(ctx).toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(interval, { interval = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.interval_label)) }, singleLine = true)
                OutlinedTextField(maxMb, { maxMb = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.max_mb_label)) }, singleLine = true)
                Text(stringResource(R.string.theme), style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (0..2).forEach { m ->
                        FilterChip(ThemeController.mode == m, { ThemeController.set(ctx, m) }, label = { Text(stringResource(ThemeController.labelRes(m))) })
                    }
                }
                Text(stringResource(R.string.language), style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0 to R.string.lang_system, 1 to R.string.lang_zh, 2 to R.string.lang_en).forEach { (m, res) ->
                        FilterChip(Prefs.language(ctx) == m, {
                            Prefs.setLanguage(ctx, m)
                            var c: Context = ctx
                            while (c is ContextWrapper && c !is Activity) c = c.baseContext
                            (c as? Activity)?.recreate()
                        }, label = { Text(stringResource(res)) })
                    }
                }
                Text(stringResource(R.string.backup_saved_in, Prefs.backupRoot(ctx).path), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                interval.toIntOrNull()?.let { Prefs.setIntervalSec(ctx, it) }
                maxMb.toIntOrNull()?.let { Prefs.setMaxBackupMb(ctx, it) }
                onDismiss()
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

private val typeColor = mapOf(
    EventType.CREATED to Color(0xFF2E7D32), EventType.MODIFIED to Color(0xFFEF6C00),
    EventType.DELETED to Color(0xFFC62828), EventType.BASELINE to Color(0xFF757575),
)
private val typeRes = mapOf(
    EventType.CREATED to R.string.type_created, EventType.MODIFIED to R.string.type_modified,
    EventType.DELETED to R.string.type_deleted, EventType.BASELINE to R.string.type_baseline,
)

@Composable
private fun typeLabel(t: String): String = typeRes[t]?.let { stringResource(it) } ?: t

private fun fmt(t: Long) = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(t))

@Composable
fun HistoryScreen(vm: MainVM, folderId: Long, snack: SnackbarHostState, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val events by remember(folderId) { vm.events(folderId) }.collectAsStateWithLifecycle(emptyList())
    val folders by vm.folders.collectAsStateWithLifecycle()
    var selected by remember { mutableStateOf<ChangeEvent?>(null) }
    var filter by remember { mutableStateOf<String?>(null) }
    var viewing by remember { mutableStateOf<ChangeEvent?>(null) }
    val title = if (folderId == 0L) stringResource(R.string.all_records) else folders.firstOrNull { it.id == folderId }?.path ?: stringResource(R.string.history_default)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
            )
        },
        snackbarHost = { SnackbarHost(snack) },
    ) { pad ->
        Column(Modifier.padding(pad)) {
            Row(Modifier.padding(horizontal = 12.dp).verticalScroll(rememberScrollState(), enabled = false),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(filter == null, { filter = null }, label = { Text(stringResource(R.string.filter_all)) })
                typeRes.keys.forEach { k -> FilterChip(filter == k, { filter = if (filter == k) null else k }, label = { Text(typeLabel(k)) }) }
            }
            val shown = events.filter { filter == null || it.type == filter }
            LazyColumn(Modifier.padding(horizontal = 12.dp)) {
                items(shown, key = { it.id }) { e ->
                    Row(Modifier.fillMaxWidth().clickable { selected = e }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(typeLabel(e.type), color = typeColor[e.type] ?: Color.Gray,
                            style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(72.dp))
                        Column(Modifier.weight(1f)) {
                            Text(e.rel + if (e.isDir) "/" else "", maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(fmt(e.time) + (if (e.isDir) "" else " · " + Formatter.formatShortFileSize(ctx, e.size)) +
                                (if (e.backupFile != null) stringResource(R.string.backed_up) else ""), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }

    selected?.let { e ->
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text("${typeLabel(e.type)}: ${e.rel}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.detail_time, fmt(e.time)))
                    Text(stringResource(R.string.detail_size, Formatter.formatFileSize(ctx, e.size)))
                    e.hash?.let { Text("SHA-256: ${it.take(16)}…") }
                    Text(stringResource(if (e.backupFile != null) R.string.detail_backup_yes else R.string.detail_backup_no))
                    e.note?.let { Text(Msg.text(ctx, it), color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = { selected = null }) { Text(stringResource(R.string.close)) } },
            dismissButton = {
                Row {
                    TextButton(onClick = { vm.deleteEvent(e); selected = null }) {
                        Text(stringResource(R.string.delete_record), color = MaterialTheme.colorScheme.error)
                    }
                    if (e.backupFile != null && !e.isDir) {
                        TextButton(onClick = { viewing = e; selected = null }) { Text(stringResource(R.string.view_backup)) }
                        TextButton(onClick = { vm.restore(e); selected = null }) { Text(stringResource(R.string.restore)) }
                    }
                }
            },
        )
    }

    viewing?.let { e ->
        val f = vm.backupFile(e)
        val chooserTitle = stringResource(R.string.open_backup)
        if (f != null) BackupViewer(
            file = f, rel = e.rel,
            onOpenExternal = {
                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(e.rel.substringAfterLast('.', "").lowercase()) ?: "*/*"
                val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                try { ctx.startActivity(Intent.createChooser(i, chooserTitle)) } catch (_: ActivityNotFoundException) { }
            },
            onClose = { viewing = null },
        )
    }
}
