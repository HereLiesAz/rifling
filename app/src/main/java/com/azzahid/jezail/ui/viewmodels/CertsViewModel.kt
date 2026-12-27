package com.azzahid.jezail.ui.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.azzahid.jezail.features.managers.CertificateManager
import com.azzahid.jezail.ui.model.CertRows
import com.azzahid.jezail.ui.model.CertsUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Trusted certificates, through [CertificateManager], as the bridge's `/api/certs` routes do. */
class CertsViewModel : ViewModel() {
    private val _state = MutableStateFlow(CertsUiState())
    val state: StateFlow<CertsUiState> = _state

    fun setSystem(system: Boolean) { _state.update { it.copy(system = system) }; reload() }

    fun reload() {
        val system = _state.value.system
        _state.update { it.copy(loading = true, problem = null) }
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { CertRows.rows(if (system) CertificateManager.listSystemCerts() else CertificateManager.listUserCerts()) } }
                .onSuccess { rows -> _state.update { it.copy(rows = rows, loading = false) } }
                .onFailure { e -> _state.update { it.copy(loading = false, problem = "Could not list certificates: ${e.message ?: e::class.java.simpleName}") } }
        }
    }

    fun install(bytes: ByteArray) = act("Certificate installed.", "Could not install the certificate") { CertificateManager.installUserCert(bytes) }

    fun remove(hash: String) {
        val system = _state.value.system
        act("Removed $hash.", "Could not remove $hash") {
            check(if (system) CertificateManager.removeSystemCert(hash) else CertificateManager.removeUserCert(hash)) { "Nothing was removed" }
        }
    }

    private fun act(ok: String, bad: String, block: () -> Unit) {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { block() } }
                .onSuccess { _state.update { it.copy(done = ok, problem = null) }; reload() }
                .onFailure { e -> _state.update { it.copy(problem = "$bad: ${e.message ?: e::class.java.simpleName}", done = null) } }
        }
    }
}
