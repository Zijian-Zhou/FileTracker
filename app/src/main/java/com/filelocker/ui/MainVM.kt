package com.filelocker.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.filelocker.R
import com.filelocker.core.Lang
import com.filelocker.core.Msg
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

    private fun str(id: Int, vararg a: Any): String = Lang.wrap(getApplication()).getString(id, *a)

    fun events(folderId: Long) = dao.events(folderId)

    fun addFolder(path: String, privileged: Boolean, backup: Boolean) = viewModelScope.launch(Dispatchers.IO) {
        val p = path.trim().trimEnd('/').ifEmpty { "/" }
        if (folders.value.any { it.path == p }) { messages.emit(str(R.string.msg_exists)); return@launch }
        val id = dao.insertFolder(Folder(path = p, privileged = privileged, backup = backup))
        scan(id)
    }

    fun setEnabled(f: Folder, on: Boolean) = viewModelScope.launch(Dispatchers.IO) { dao.updateFolder(f.copy(enabled = on)) }

    fun delete(f: Folder) = viewModelScope.launch(Dispatchers.IO) { tracker.deleteFolder(f.id) }

    fun scanAll() = viewModelScope.launch {
        scanning.value = true
        val n = runCatching { tracker.scanAll() }.getOrDefault(0)
        scanning.value = false
        messages.emit(str(R.string.msg_scan_done, n))
    }

    private suspend fun scan(id: Long) {
        scanning.value = true
        val n = runCatching { tracker.scanFolder(id) }.getOrDefault(0)
        scanning.value = false
        messages.emit(str(R.string.msg_scan_done, n))
    }

    fun clearBackups(folderId: Long?) = viewModelScope.launch {
        val freed = runCatching { tracker.clearBackups(folderId) }.getOrDefault(0L)
        messages.emit(str(R.string.msg_cleared, android.text.format.Formatter.formatFileSize(getApplication(), freed)))
    }

    fun deleteEvent(e: ChangeEvent) = viewModelScope.launch {
        runCatching { tracker.deleteEvent(e) }
        messages.emit(str(R.string.msg_deleted_record))
    }

    fun backupFile(e: ChangeEvent) = tracker.backupFileOf(e)

    fun restore(e: ChangeEvent) = viewModelScope.launch { messages.emit(Msg.text(getApplication(), tracker.restore(e))) }
}
