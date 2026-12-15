package com.azzahid.jezail.ui.viewmodels

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.azzahid.jezail.core.services.BridgeModel
import com.azzahid.jezail.core.services.BridgeRepository
import com.azzahid.jezail.core.services.HttpServerService
import com.azzahid.jezail.core.utils.getLocalIpAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow

/**
 * The Bridge screen's view model: a thin Android shell around [BridgeRepository], which holds the logic. The saved settings are the
 * truth for the port and the switches; the service's answers arrive on [HttpServerService.reports] and are never written back.
 */
class BridgeViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = BridgeRepository(
        settings = PreferencesBridgeSettings,
        device = AndroidBridgeDevice(application),
        service = ServiceControl(application),
        reports = HttpServerService.reports,
        scope = viewModelScope,
        io = Dispatchers.IO,
        deviceIp = ::getLocalIpAddress,
    )

    val model: StateFlow<BridgeModel> = repository.model

    fun start() = repository.start()
    fun stop() = repository.stop()
    fun restart() = repository.restart()
    fun recheckRoot() = repository.recheckRoot()

    /** Back in the foreground: re-read the saved settings and the device. */
    fun refresh() = repository.refresh()

    /** Returns why the port was refused, or null when it was saved. */
    fun savePort(port: Int): String? = repository.savePort(port)

    /** Returns why the ADB port was refused, or null when it was saved. */
    fun saveAdbPort(port: Int): String? = repository.saveAdbPort(port)
    fun setExposed(on: Boolean) = repository.setExposed(on)
    fun setStartOnBoot(on: Boolean) = repository.setStartOnBoot(on)
    fun regeneratePin() = repository.regeneratePin()
    fun startAdb() = repository.startAdb()
    fun stopAdb() = repository.stopAdb()
}
