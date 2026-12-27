package com.azzahid.jezail.ui.viewmodels

import android.net.Uri
import androidx.lifecycle.ViewModel
import com.azzahid.jezail.JezailApp
import com.azzahid.jezail.features.managers.DeviceManager
import androidx.lifecycle.viewModelScope
import com.azzahid.jezail.features.managers.MyPackageManager
import com.azzahid.jezail.ui.model.DeviceRows
import com.azzahid.jezail.ui.model.PackageDetail
import com.azzahid.jezail.ui.model.PackageRow
import com.azzahid.jezail.ui.model.PackageRows
import com.azzahid.jezail.ui.model.PackageScope
import com.azzahid.jezail.ui.model.PackagesUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Packages: the same [MyPackageManager] calls the bridge's `/api/package` routes make. Icons are not loaded: the list is text. */
class PackagesViewModel : ViewModel() {
    private val _state = MutableStateFlow(PackagesUiState())
    val state: StateFlow<PackagesUiState> = _state

    fun setScope(scope: PackageScope) { _state.update { it.copy(scope = scope) }; reload() }
    fun setQuery(q: String) = _state.update { it.copy(query = q.take(80)) }

    fun reload() {
        val scope = _state.value.scope
        _state.update { it.copy(loading = true, problem = null) }
        viewModelScope.launch {
            runCatching {
                when (scope) {
                    PackageScope.User -> MyPackageManager.getUserInstalledApps()
                    PackageScope.System -> MyPackageManager.getSystemInstalledApps()
                    PackageScope.All -> MyPackageManager.getAllInstalledApps()
                }.map { PackageRow(it.packageName, it.name, it.isRunning, it.canLaunch, it.isSystemApp) }
            }.onSuccess { rows -> _state.update { it.copy(all = rows, loading = false) } }
                .onFailure { e -> _state.update { it.copy(loading = false, problem = "Could not list packages: ${e.message ?: e::class.java.simpleName}") } }
        }
    }

    fun open(pkg: String) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    PackageDetail(
                        pkg,
                        MyPackageManager.isAppDebuggable(pkg),
                        PackageRows.permissions(MyPackageManager.getAllPermissions(pkg), MyPackageManager.getGrantedPermissions(pkg)),
                        runCatching { DeviceRows.flatten(MyPackageManager.getAppSignatures(pkg)) }.getOrDefault(emptyList()),
                        DeviceManager.getAppOps(pkg),
                    )
                }
            }.onSuccess { d -> _state.update { it.copy(detail = d, problem = null) } }
                .onFailure { e -> problem("Could not read $pkg: ${e.message ?: e::class.java.simpleName}") }
        }
    }

    fun close() = _state.update { it.copy(detail = null) }

    fun launch(pkg: String) = act("Launched $pkg.", "Could not launch $pkg") { MyPackageManager.tryLaunchApp(pkg) }
    fun stop(pkg: String) = act("Stopped $pkg.", "Could not stop $pkg", reload = true) { MyPackageManager.tryStopApp(pkg) }
    fun clearData(pkg: String) = act("Cleared the data of $pkg.", "Could not clear the data of $pkg") { MyPackageManager.clearAppData(pkg) }
    fun clearCache(pkg: String) = act("Cleared the cache of $pkg.", "Could not clear the cache of $pkg") { MyPackageManager.clearAppCache(pkg) }
    fun uninstall(pkg: String) = act("Uninstalled $pkg.", "Could not uninstall $pkg", reload = true, closeDetail = true) { MyPackageManager.tryUninstallApp(pkg) }
    fun grant(pkg: String, permission: String) = act("Granted $permission.", "Could not grant $permission", reopen = pkg) { MyPackageManager.grantPermission(pkg, permission) }
    fun revoke(pkg: String, permission: String) = act("Revoked $permission.", "Could not revoke $permission", reopen = pkg) { MyPackageManager.revokePermission(pkg, permission) }

    /** Saves the package's APK (or a zip of its splits) or a full backup (APKs, data tarball, manifest) to the chosen document. */
    fun export(pkg: String, backup: Boolean, uri: Uri) {
        viewModelScope.launch {
            _state.update { it.copy(installing = true, problem = null, done = null) }
            val r = runCatching {
                withContext(Dispatchers.IO) {
                    val (file, _) = if (backup) com.azzahid.jezail.features.managers.PackageExport.backup(pkg) else com.azzahid.jezail.features.managers.PackageExport.apks(pkg)
                    try {
                        val out = requireNotNull(JezailApp.appContext.contentResolver.openOutputStream(uri)) { "The destination cannot be written" }
                        file.inputStream().use { i -> out.use { o -> i.copyTo(o) } }
                    } finally {
                        file.delete()
                    }
                }
            }
            _state.update { it.copy(installing = false, done = if (r.isSuccess) "Saved." else null, problem = r.exceptionOrNull()?.let { e -> "Could not save: ${e.message ?: e::class.java.simpleName}" }) }
        }
    }

    fun setAppOp(pkg: String, op: String, mode: String) =
        act("Set $op to $mode.", "Could not set $op", reopen = pkg) { check(DeviceManager.setAppOp(pkg, op.trim(), mode.trim())) { "The system refused it" } }

    fun resetAppOps(pkg: String) =
        act("Reset the app ops of $pkg.", "Could not reset the app ops", reopen = pkg) { check(DeviceManager.resetAppOps(pkg)) { "The system refused it" } }

    /** Copies the chosen file into the app's cache and installs it as the bridge's install route does (APK, XAPK or a zip of splits). */
    fun install(uri: Uri, force: Boolean, grant: Boolean) {
        if (_state.value.installing) return
        _state.update { it.copy(installing = true, problem = null, done = null) }
        viewModelScope.launch {
            val r = runCatching {
                withContext(Dispatchers.IO) {
                    val ctx = JezailApp.appContext
                    val tmp = java.io.File.createTempFile("install_", ".bin", ctx.cacheDir)
                    try {
                        val input = requireNotNull(ctx.contentResolver.openInputStream(uri)) { "The chosen file cannot be read" }
                        input.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                        MyPackageManager.installAny(tmp, force, grant)
                    } finally {
                        tmp.delete()
                    }
                }
            }
            _state.update { it.copy(installing = false, done = if (r.isSuccess) "Installed." else null, problem = r.exceptionOrNull()?.let { e -> "Could not install: ${e.message ?: e::class.java.simpleName}" }) }
            if (r.isSuccess) reload()
        }
    }

    private fun problem(text: String) = _state.update { it.copy(problem = text, done = null) }

    private fun act(ok: String, bad: String, reload: Boolean = false, closeDetail: Boolean = false, reopen: String? = null, block: () -> Unit) {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { block() } }
                .onSuccess {
                    _state.update { it.copy(done = ok, problem = null, detail = if (closeDetail) null else it.detail) }
                    if (reload) reload()
                    reopen?.let(::open)
                }
                .onFailure { e -> problem("$bad: ${e.message ?: e::class.java.simpleName}") }
        }
    }
}
