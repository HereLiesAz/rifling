package com.azzahid.jezail.ui.viewmodels

import androidx.lifecycle.ViewModel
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
