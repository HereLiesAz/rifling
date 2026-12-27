package com.azzahid.jezail.ui.viewmodels

import androidx.lifecycle.ViewModel
import com.azzahid.jezail.core.data.Preferences
import com.azzahid.jezail.core.data.models.FridaExtension
import com.azzahid.jezail.ui.model.FridaScriptUi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * The operator's Frida hook script: saved in the app's settings, switched on or off, and appended to the call-capture bundle by
 * [com.azzahid.jezail.core.data.models.FridaExtension.compose] when a recording starts. Nothing is compiled on the phone.
 */
class FridaScriptViewModel : ViewModel() {
    private val _state = MutableStateFlow(FridaScriptUi(Preferences.fridaExtensionOn, Preferences.fridaExtension))
    val state: StateFlow<FridaScriptUi> = _state

    fun setEnabled(on: Boolean) {
        Preferences.fridaExtensionOn = on
        _state.update { it.copy(enabled = on) }
    }

    /** Saves [text] when it is valid; returns whether it was. A refusal keeps the previous script and says why. */
    fun save(text: String): Boolean {
        val problem = FridaExtension.problem(text)
        if (problem != null) {
            _state.update { it.copy(error = problem) }
            return false
        }
        Preferences.fridaExtension = text
        _state.update { it.copy(text = text, error = null) }
        return true
    }

    /** The bundle and the saved script as the injector would run them (without the configuration line), for saving to a file. */
    fun assembled(bundle: String): String = FridaExtension.compose(bundle, _state.value.text, enabled = true)
}
