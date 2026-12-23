package com.filelocker.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.filelocker.core.Tracker
import com.filelocker.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class MainVM(app: Application) : AndroidViewModel(app) {
    private val dao = Db.get(app).dao()
    private val tracker = Tracker(app)

    val folders = dao.folders().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val counts = dao.counts().map { l -> l.associate { it.folderId to it.c } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    val scanning = MutableStateFlow(false)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)

    fun events(folderId: Long) = dao.events(folderId)

    fun addFolder(path: String, privileged: Boolean, backup: Boolean) = viewModelScope.launch(Dispatchers.IO) {
        val p = path.trim().trimEnd('/').ifEmpty { "/" }
        if (folders.value.any { it.path == p }) { messages.emit("该文件夹已存在"); return@launch }
        val id = dao.insertFolder(Folder(path = p, privileged = privileged, backup = backup))
        scan(id)
    }

    fun setEnabled(f: Folder, on: Boolean) = viewModelScope.launch(Dispatchers.IO) { dao.updateFolder(f.copy(enabled = on)) }

    fun delete(f: Folder) = viewModelScope.launch(Dispatchers.IO) { tracker.deleteFolder(f.id) }

    fun scanAll() = viewModelScope.launch {
        scanning.value = true
        val n = runCatching { tracker.scanAll() }.getOrDefault(0)
        scanning.value = false
        messages.emit("扫描完成，新增 $n 条记录")
    }

    private suspend fun scan(id: Long) {
        scanning.value = true
        val n = runCatching { tracker.scanFolder(id) }.getOrDefault(0)
        scanning.value = false
        messages.emit("扫描完成，新增 $n 条记录")
    }

    fun clearBackups(folderId: Long?) = viewModelScope.launch {
        val freed = runCatching { tracker.clearBackups(folderId) }.getOrDefault(0L)
        messages.emit("已清除备份，释放 " + android.text.format.Formatter.formatFileSize(getApplication(), freed))
    }

    fun deleteEvent(e: ChangeEvent) = viewModelScope.launch {
        runCatching { tracker.deleteEvent(e) }
        messages.emit("已删除记录")
    }

    fun backupFile(e: ChangeEvent) = tracker.backupFileOf(e)

    fun restore(e: ChangeEvent) = viewModelScope.launch { messages.emit(tracker.restore(e)) }
}
