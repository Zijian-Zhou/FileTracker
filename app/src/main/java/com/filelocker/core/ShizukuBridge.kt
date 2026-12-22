package com.filelocker.core

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.filelocker.BuildConfig
import com.filelocker.IFileService
import com.filelocker.privileged.FileService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

object ShizukuBridge {
    enum class State { NOT_RUNNING, NO_PERMISSION, READY }

    private const val REQ_CODE = 1001

    private val _state = MutableStateFlow(State.NOT_RUNNING)
    val state: StateFlow<State> = _state.asStateFlow()

    private val service = MutableStateFlow<IFileService?>(null)
    @Volatile private var bound = false

    private val args by lazy {
        Shizuku.UserServiceArgs(ComponentName(BuildConfig.APPLICATION_ID, FileService::class.java.name))
            .processNameSuffix("fileservice")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
            .daemon(false)
    }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder != null && binder.pingBinder()) service.value = IFileService.Stub.asInterface(binder)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service.value = null
            bound = false
        }
    }

    fun init(@Suppress("UNUSED_PARAMETER") ctx: Context) {
        Shizuku.addBinderReceivedListenerSticky { refresh() }
        Shizuku.addBinderDeadListener {
            service.value = null
            bound = false
            refresh()
        }
        Shizuku.addRequestPermissionResultListener { _, _ -> refresh() }
        refresh()
    }

    fun refresh() {
        _state.value = try {
            when {
                !Shizuku.pingBinder() -> State.NOT_RUNNING
                Shizuku.isPreV11() || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED ->
                    State.NO_PERMISSION
                else -> State.READY
            }
        } catch (_: Throwable) {
            State.NOT_RUNNING
        }
    }

    fun requestPermission() {
        refresh()
        if (_state.value == State.NO_PERMISSION && !Shizuku.isPreV11()) Shizuku.requestPermission(REQ_CODE)
    }

    /** Returns the connected privileged service, binding it first if needed. Null if unavailable. */
    suspend fun service(): IFileService? {
        refresh()
        if (_state.value != State.READY) return null
        service.value?.takeIf { it.asBinder().pingBinder() }?.let { return it }
        service.value = null
        if (!bound) {
            bound = true
            try {
                Shizuku.bindUserService(args, conn)
            } catch (t: Throwable) {
                bound = false
                return null
            }
        }
        return withTimeoutOrNull(8_000) { service.filterNotNull().first() }
    }
}
