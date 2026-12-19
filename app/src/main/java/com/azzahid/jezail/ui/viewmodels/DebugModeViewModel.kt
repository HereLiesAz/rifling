package com.azzahid.jezail.ui.viewmodels

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.azzahid.jezail.core.services.DebugModeNotifier
import com.azzahid.jezail.features.managers.DebugModeResult
import com.azzahid.jezail.features.managers.DebugModeState
import com.azzahid.jezail.ui.model.DebugModeUi
import com.azzahid.jezail.ui.model.DebugPhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/** Debuggable device mode for the Bridge screen: a thin shell over [com.azzahid.jezail.features.managers.DebugMode]. Everything blocks, so it runs on IO. */
class DebugModeViewModel(private val app: Application) : AndroidViewModel(app) {
    private val mode = DebugModeNotifier.mode(app)
    private val running = AtomicBoolean(false)
    private val _state = MutableStateFlow(DebugModeUi())
    val state: StateFlow<DebugModeUi> = _state.asStateFlow()

    init {
        refresh()
    }

    private fun DebugModeState.ui() = when (this) {
        DebugModeState.Off -> DebugPhase.Off
        DebugModeState.EnablePending -> DebugPhase.EnablePending
        DebugModeState.Active -> DebugPhase.Active
        DebugModeState.DisablePending -> DebugPhase.DisablePending
    }

    /** Read the system again (the property changes only across a restart) and bring the reminder in line. */
    fun refresh() {
        viewModelScope.launch(Dispatchers.IO) {
            val phase = mode.state().ui()
            DebugModeNotifier.sync(app)
            _state.update { it.copy(phase = phase) }
        }
    }

    /** [onResult] gets the reason a request was refused, or null when it went through. It is called on the main thread. */
    fun enable(onResult: (String?) -> Unit) = change(onResult) { mode.enable() }

    fun disable(onResult: (String?) -> Unit) = change(onResult) { mode.disable() }

    fun reboot(onResult: (String?) -> Unit) = change(onResult) { mode.reboot() }

    private fun change(onResult: (String?) -> Unit, action: () -> DebugModeResult) {
        if (!running.compareAndSet(false, true)) return
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    val outcome = action()
                    val phase = mode.state().ui()
                    DebugModeNotifier.sync(app)
                    _state.update { it.copy(phase = phase) }
                    outcome
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugModeResult.Refused(e.message?.takeIf { it.isNotBlank() } ?: "The step failed.")
            } finally {
                _state.update { it.copy(busy = false) }
                running.set(false)
            }
            onResult((result as? DebugModeResult.Refused)?.reason)
        }
    }
}
