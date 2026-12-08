package com.seeksky.yourdevice

import android.app.Application
import android.content.pm.PackageManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

internal enum class ConnectionState {
    CHECKING, STOPPED, NEEDS_PERMISSION, PERMISSION_BLOCKED, UNSUPPORTED, READY,
}

internal data class AppsState(
    val connection: ConnectionState = ConnectionState.CHECKING,
    val spaces: List<DeviceSpace> = emptyList(),
    val space: DeviceSpace? = null,
    val apps: List<DeviceApp> = emptyList(),
    val loading: Boolean = false,
    val busy: PackageAction? = null,
    val openingSettings: Boolean = false,
    val installingClone: Boolean = false,
    val loadError: String? = null,
    val actionError: String? = null,
) {
    val working: Boolean get() = busy != null || openingSettings || installingClone
    val ownerClone: DeviceSpace? get() = spaces.singleOrNull { it.cloneParentId == 0 }

    fun canOperate(space: DeviceSpace, app: DeviceApp): Boolean =
        connection == ConnectionState.READY && !loading && !working && loadError == null &&
            this.space == space && app in apps
}

internal class AppsViewModel(application: Application) : AndroidViewModel(application) {
    private val packages = DevicePackages(application)
    private val mutableState = MutableStateFlow(AppsState())
    val state = mutableState.asStateFlow()
    private val messages = Channel<String>(Channel.BUFFERED)
    val notices = messages.receiveAsFlow()
    private var loadJob: Job? = null

    private val connected = Shizuku.OnBinderReceivedListener { viewModelScope.launch { checkConnection() } }
    private val disconnected = Shizuku.OnBinderDeadListener { viewModelScope.launch { checkConnection() } }
    private val permission = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == PERMISSION_REQUEST) {
            viewModelScope.launch {
                checkConnection()
                if (result != PackageManager.PERMISSION_GRANTED) messages.trySend("Shizuku 授权未通过")
            }
        }
    }

    init {
        Shizuku.addBinderDeadListener(disconnected)
        Shizuku.addRequestPermissionResultListener(permission)
        Shizuku.addBinderReceivedListenerSticky(connected)
        checkConnection()
    }

    fun checkConnection() {
        val next = try {
            when {
                !Shizuku.pingBinder() -> ConnectionState.STOPPED
                Shizuku.isPreV11() -> ConnectionState.UNSUPPORTED
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> ConnectionState.READY
                Shizuku.shouldShowRequestPermissionRationale() -> ConnectionState.PERMISSION_BLOCKED
                else -> ConnectionState.NEEDS_PERMISSION
            }
        } catch (_: RuntimeException) {
            ConnectionState.STOPPED
        }
        val current = mutableState.value
        if (next == current.connection) return
        loadJob?.cancel()
        mutableState.value = current.copy(connection = next, loading = false, loadError = null)
        if (next == ConnectionState.READY) refresh()
    }

    fun requestPermission() {
        if (mutableState.value.connection != ConnectionState.NEEDS_PERMISSION) return
        try {
            Shizuku.requestPermission(PERMISSION_REQUEST)
        } catch (failure: RuntimeException) {
            checkConnection()
            messages.trySend(failure.message ?: "无法请求 Shizuku 授权")
        }
    }

    fun refresh() {
        val current = mutableState.value
        if (current.connection != ConnectionState.READY || current.working) return
        loadSpace(current.space, refreshSpaces = true)
    }

    fun selectSpace(space: DeviceSpace) {
        val current = mutableState.value
        if (current.connection != ConnectionState.READY || current.working || current.space == space ||
            space !in current.spaces
        ) return
        loadSpace(space, refreshSpaces = false)
    }

    fun applyAction(space: DeviceSpace, app: DeviceApp, action: PackageAction) {
        val current = mutableState.value
        if (!current.canOperate(space, app)) return
        mutableState.value = current.copy(busy = action, actionError = null)
        viewModelScope.launch {
            try {
                packages.change(space, app.packageName, action)
                messages.trySend("${space.name} · ${app.label}已${action.label}")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                mutableState.value = mutableState.value.copy(actionError = failure.displayMessage())
            } finally {
                mutableState.value = mutableState.value.copy(busy = null)
                refresh()
            }
        }
    }

    fun openAppSettings(space: DeviceSpace, app: DeviceApp) {
        val current = mutableState.value
        if (!current.canOperate(space, app)) return
        mutableState.value = current.copy(openingSettings = true, actionError = null)
        viewModelScope.launch {
            try {
                packages.openAppSettings(space, app.packageName)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                mutableState.value = mutableState.value.copy(actionError = "无法打开系统应用详情\n${failure.displayMessage()}")
            } finally {
                mutableState.value = mutableState.value.copy(openingSettings = false)
            }
        }
    }

    fun installClone(space: DeviceSpace, app: DeviceApp) {
        val current = mutableState.value
        val target = current.ownerClone ?: return
        if (space.id != 0 || !current.canOperate(space, app)) return
        mutableState.value = current.copy(installingClone = true, actionError = null)
        viewModelScope.launch {
            try {
                val installed = packages.installClone(space, target, app.packageName)
                val notice = if (installed) "${app.label}已安装到${target.name}" else "${target.name}已安装${app.label}"
                messages.trySend(notice)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                mutableState.value = mutableState.value.copy(actionError = "无法安装分身\n${failure.displayMessage()}")
            } finally {
                mutableState.value = mutableState.value.copy(installingClone = false)
            }
        }
    }

    fun dismissActionError() {
        mutableState.value = mutableState.value.copy(actionError = null)
    }

    private fun loadSpace(preferred: DeviceSpace?, refreshSpaces: Boolean) {
        loadJob?.cancel()
        val current = mutableState.value
        mutableState.value = current.copy(
            space = preferred,
            apps = current.apps.takeIf { current.space == preferred }.orEmpty(),
            loading = true,
            loadError = null,
        )
        loadJob = viewModelScope.launch {
            try {
                val spaces = if (refreshSpaces) packages.readSpaces() else current.spaces
                val selected = spaces.firstOrNull { it == preferred }
                    ?: spaces.firstOrNull { it.id == packages.currentSpaceId }
                    ?: spaces.first()
                val beforeRead = mutableState.value
                mutableState.value = beforeRead.copy(
                    spaces = spaces,
                    space = selected,
                    apps = beforeRead.apps.takeIf { beforeRead.space == selected }.orEmpty(),
                )
                val apps = packages.readApps(selected)
                mutableState.value = mutableState.value.copy(apps = apps, loading = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                mutableState.value = mutableState.value.copy(loading = false, loadError = failure.displayMessage())
            }
        }
    }

    private fun Exception.displayMessage(): String = message?.takeIf { it.isNotBlank() }?.take(2000)
        ?: "包管理操作失败，请检查 Shizuku 连接后重试"

    override fun onCleared() {
        Shizuku.removeBinderReceivedListener(connected)
        Shizuku.removeBinderDeadListener(disconnected)
        Shizuku.removeRequestPermissionResultListener(permission)
        super.onCleared()
    }

    private companion object {
        const val PERMISSION_REQUEST = 1
    }
}
