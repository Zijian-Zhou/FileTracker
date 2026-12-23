@file:OptIn(ExperimentalMaterial3Api::class)

package com.filelocker.ui

import android.Manifest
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
import androidx.compose.material.icons.filled.ArrowBack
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
    fun label(m: Int = mode) = when (m) { 1 -> "浅色"; 2 -> "深色"; else -> "跟随系统" }
}

class MainActivity : ComponentActivity() {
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
                title = { Text("FileLocker 文件追踪") },
                actions = {
                    TextButton(onClick = {
                        // cycle: system -> light -> dark
                        ThemeController.set(ctx, (ThemeController.mode + 1) % 3)
                    }) { Text(ThemeController.label()) }
                },
            )
        },
        snackbarHost = { SnackbarHost(snack) },
        floatingActionButton = { FloatingActionButton(onClick = { showAdd = true }) { Icon(Icons.Default.Add, "添加") } },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Shizuku", style = MaterialTheme.typography.titleMedium)
                        when (shizuku) {
                            ShizukuBridge.State.READY -> Text("已连接并授权 ✔")
                            ShizukuBridge.State.NO_PERMISSION -> {
                                Text("Shizuku 已运行，尚未授权本应用")
                                Button(onClick = { ShizukuBridge.requestPermission() }) { Text("请求授权") }
                            }
                            ShizukuBridge.State.NOT_RUNNING -> {
                                Text("Shizuku 未运行。请先启动 Shizuku(无线调试或 root)。")
                                OutlinedButton(onClick = {
                                    ctx.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                                        ?.let { ctx.startActivity(it) }
                                }) { Text("打开 Shizuku") }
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
                                Text("持续监控", style = MaterialTheme.typography.titleMedium)
                                Text("每 ${Prefs.intervalSec(ctx)} 秒扫描 · 单文件备份上限 ${Prefs.maxBackupMb(ctx)}MB",
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(checked = monitoring, onCheckedChange = ::setMonitoring)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { vm.scanAll() }, enabled = !scanning) { Text(if (scanning) "扫描中…" else "立即扫描") }
                            OutlinedButton(onClick = { showSettings = true }) { Text("设置") }
                            OutlinedButton(onClick = { openHistory(0) }) { Text("全部记录") }
                        }
                        OutlinedButton(
                            onClick = { clearingAll = true },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        ) { Text("清除所有备份") }
                        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                            TextButton(onClick = {
                                ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    Uri.parse("package:${ctx.packageName}")))
                            }) { Text("授予「所有文件访问」(仅非 Shizuku 模式需要)") }
                        }
                    }
                }
            }
            item { Text("监控的文件夹", style = MaterialTheme.typography.titleSmall) }
            if (folders.isEmpty()) item { Text("点击右下角 + 添加文件夹，如 /data/data/com.example.app/files", style = MaterialTheme.typography.bodySmall) }
            items(folders, key = { it.id }) { f ->
                Card(Modifier.fillMaxWidth().clickable { openHistory(f.id) }) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(f.path, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                (if (f.privileged) "Shizuku" else "本地") + (if (f.backup) " · 备份" else " · 仅记录") +
                                    " · ${counts[f.id] ?: 0} 条记录 · 上次扫描 ${if (f.lastScan == 0L) "-" else fmt(f.lastScan)}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            f.lastError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                            TextButton(onClick = { clearingFolder = f }, contentPadding = PaddingValues(0.dp)) { Text("删除此路径的备份") }
                        }
                        Switch(checked = f.enabled, onCheckedChange = { vm.setEnabled(f, it) })
                        IconButton(onClick = { deleting = f }) { Icon(Icons.Default.Delete, "删除") }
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
        title = { Text("清除所有备份?") },
        text = { Text("将删除所有文件夹的全部备份文件，变更记录会保留但无法再恢复。此操作不可撤销。") },
        confirmButton = { TextButton(onClick = { vm.clearBackups(null); clearingAll = false }) { Text("清除") } },
        dismissButton = { TextButton(onClick = { clearingAll = false }) { Text("取消") } },
    )
    clearingFolder?.let { f ->
        AlertDialog(
            onDismissRequest = { clearingFolder = null },
            title = { Text("删除此路径的备份?") },
            text = { Text("将删除 ${f.path} 的全部备份文件，变更记录会保留但无法再恢复。") },
            confirmButton = { TextButton(onClick = { vm.clearBackups(f.id); clearingFolder = null }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { clearingFolder = null }) { Text("取消") } },
        )
    }
    deleting?.let { f ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除监控?") },
            text = { Text("将同时删除 ${f.path} 的所有变更记录和备份文件(不影响原文件夹)。") },
            confirmButton = { TextButton(onClick = { vm.delete(f); deleting = null }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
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
        title = { Text("添加文件夹") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(path, { path = it }, label = { Text("绝对路径") }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("通过 Shizuku 访问(受限路径必选)", Modifier.weight(1f)); Switch(priv, { priv = it })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("备份每个版本", Modifier.weight(1f)); Switch(backup, { backup = it })
                }
                Text("首次扫描会把现有文件作为基线备份。", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { onOk(path, priv, backup) }, enabled = path.startsWith("/")) { Text("添加") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
fun SettingsDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var interval by remember { mutableStateOf(Prefs.intervalSec(ctx).toString()) }
    var maxMb by remember { mutableStateOf(Prefs.maxBackupMb(ctx).toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("设置") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(interval, { interval = it.filter(Char::isDigit) }, label = { Text("扫描间隔(秒, ≥5)") }, singleLine = true)
                OutlinedTextField(maxMb, { maxMb = it.filter(Char::isDigit) }, label = { Text("单文件备份上限(MB)") }, singleLine = true)
                Text("主题", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (0..2).forEach { m ->
                        FilterChip(ThemeController.mode == m, { ThemeController.set(ctx, m) }, label = { Text(ThemeController.label(m)) })
                    }
                }
                Text("备份保存在: ${Prefs.backupRoot(ctx).path}", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                interval.toIntOrNull()?.let { Prefs.setIntervalSec(ctx, it) }
                maxMb.toIntOrNull()?.let { Prefs.setMaxBackupMb(ctx, it) }
                onDismiss()
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

private val typeColor = mapOf(
    EventType.CREATED to Color(0xFF2E7D32), EventType.MODIFIED to Color(0xFFEF6C00),
    EventType.DELETED to Color(0xFFC62828), EventType.BASELINE to Color(0xFF757575),
)
private val typeLabel = mapOf(
    EventType.CREATED to "新建", EventType.MODIFIED to "修改", EventType.DELETED to "删除", EventType.BASELINE to "基线",
)

private fun fmt(t: Long) = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(t))

@Composable
fun HistoryScreen(vm: MainVM, folderId: Long, snack: SnackbarHostState, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val events by remember(folderId) { vm.events(folderId) }.collectAsStateWithLifecycle(emptyList())
    val folders by vm.folders.collectAsStateWithLifecycle()
    var selected by remember { mutableStateOf<ChangeEvent?>(null) }
    var filter by remember { mutableStateOf<String?>(null) }
    var viewing by remember { mutableStateOf<ChangeEvent?>(null) }
    val title = if (folderId == 0L) "全部记录" else folders.firstOrNull { it.id == folderId }?.path ?: "记录"

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回") } },
            )
        },
        snackbarHost = { SnackbarHost(snack) },
    ) { pad ->
        Column(Modifier.padding(pad)) {
            Row(Modifier.padding(horizontal = 12.dp).verticalScroll(rememberScrollState(), enabled = false),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(filter == null, { filter = null }, label = { Text("全部") })
                typeLabel.forEach { (k, v) -> FilterChip(filter == k, { filter = if (filter == k) null else k }, label = { Text(v) }) }
            }
            val shown = events.filter { filter == null || it.type == filter }
            LazyColumn(Modifier.padding(horizontal = 12.dp)) {
                items(shown, key = { it.id }) { e ->
                    Row(Modifier.fillMaxWidth().clickable { selected = e }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(typeLabel[e.type] ?: e.type, color = typeColor[e.type] ?: Color.Gray,
                            style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(44.dp))
                        Column(Modifier.weight(1f)) {
                            Text(e.rel + if (e.isDir) "/" else "", maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(fmt(e.time) + (if (e.isDir) "" else " · " + Formatter.formatShortFileSize(ctx, e.size)) +
                                (if (e.backupFile != null) " · 已备份" else ""), style = MaterialTheme.typography.bodySmall)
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
            title = { Text("${typeLabel[e.type]}: ${e.rel}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("时间: ${fmt(e.time)}")
                    Text("大小: ${Formatter.formatFileSize(ctx, e.size)}")
                    e.hash?.let { Text("SHA-256: ${it.take(16)}…") }
                    Text(if (e.backupFile != null) "备份: 有(可恢复到原路径)" else "备份: 无")
                    e.note?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = { selected = null }) { Text("关闭") } },
            dismissButton = {
                Row {
                    TextButton(onClick = { vm.deleteEvent(e); selected = null }) {
                        Text("删除记录", color = MaterialTheme.colorScheme.error)
                    }
                    if (e.backupFile != null && !e.isDir) {
                        TextButton(onClick = { viewing = e; selected = null }) { Text("查看备份") }
                        TextButton(onClick = { vm.restore(e); selected = null }) { Text("恢复") }
                    }
                }
            },
        )
    }

    viewing?.let { e ->
        val f = vm.backupFile(e)
        if (f != null) BackupViewer(
            file = f, rel = e.rel,
            onOpenExternal = {
                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(e.rel.substringAfterLast('.', "").lowercase()) ?: "*/*"
                val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                try { ctx.startActivity(Intent.createChooser(i, "打开备份")) } catch (_: ActivityNotFoundException) { }
            },
            onClose = { viewing = null },
        )
    }
}
