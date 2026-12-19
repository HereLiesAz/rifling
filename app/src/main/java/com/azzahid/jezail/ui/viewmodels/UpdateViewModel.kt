package com.azzahid.jezail.ui.viewmodels

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.azzahid.jezail.core.data.Audit
import com.azzahid.jezail.core.data.Preferences
import com.azzahid.jezail.core.update.UpdateCheck
import com.azzahid.jezail.core.update.UpdateFetcher
import com.azzahid.jezail.core.update.UpdateOutcome
import com.azzahid.jezail.ui.model.UpdateOfferUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Update checks. When the app opens and checks are on, one request to the project's GitHub releases is made if the last completed check
 * is more than 12 hours old, and a newer build is offered in a dialog ([offer]). "Check now" in Settings always asks and always answers.
 * A version the user skipped is not offered automatically again, a newer one is. Failures are silent for the scheduled check and are
 * reported to the caller of a manual one. The release page is opened by the host; nothing is downloaded or installed here.
 */
class UpdateViewModel(private val app: Application) : AndroidViewModel(app) {
    private val running = AtomicBoolean(false)
    private val _offer = MutableStateFlow<UpdateOfferUi?>(null)
    val offer: StateFlow<UpdateOfferUi?> = _offer.asStateFlow()
    private val _enabled = MutableStateFlow(Preferences.updateChecksEnabled)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    /** The page to open for the offered build, kept out of the UI model. */
    @Volatile
    var offeredPage: String? = null
        private set

    init {
        if (_enabled.value && UpdateCheck.due(Preferences.updateLastCheck, System.currentTimeMillis())) runCheck(manual = false) { _, _ -> }
    }

    @Suppress("DEPRECATION")
    private fun installedVersion(): String? =
        runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull()

    fun setEnabled(on: Boolean) {
        Preferences.updateChecksEnabled = on
        _enabled.value = on
    }

    /**
     * [onResult] gets whether the answer is a problem and a sentence for it ("You have the newest version.", why it failed), always,
     * on the main thread.
     */
    fun checkNow(onResult: (problem: Boolean, text: String) -> Unit) = runCheck(manual = true, onResult)

    private fun runCheck(manual: Boolean, onResult: (Boolean, String) -> Unit) {
        if (!running.compareAndSet(false, true)) {
            if (manual) onResult(false, "A check is already running. Its answer will appear here.")
            return
        }
        _checking.value = true
        viewModelScope.launch {
            var problem = false
            val message = try {
                val outcome = withContext(Dispatchers.IO) { UpdateCheck.decide(installedVersion(), UpdateCheck.parse(UpdateFetcher.fetch())) }
                Preferences.updateLastCheck = System.currentTimeMillis()
                Audit.record("update.check", "success", mapOf("manual" to manual.toString()))
                when (outcome) {
                    is UpdateOutcome.Available -> {
                        val skipped = Preferences.updateSkippedVersion == outcome.release.version.toString()
                        if (manual || !skipped) {
                            offeredPage = outcome.release.pageUrl
                            _offer.value = UpdateOfferUi(outcome.release.version.toString(), outcome.installed, outcome.release.notes, outcome.release.sizeBytes)
                        }
                        "Version ${outcome.release.version} is available."
                    }
                    is UpdateOutcome.UpToDate -> "You have the newest version (${outcome.installed})."
                    is UpdateOutcome.Unknown -> { problem = true; outcome.reason }
                }
            } catch (e: Exception) {
                Audit.record("update.check", "failure", mapOf("manual" to manual.toString(), "error" to (e::class.simpleName ?: "error")))
                problem = true
                "Could not check for updates: ${e.message?.take(120) ?: e::class.simpleName}."
            } finally {
                _checking.value = false
                running.set(false)
            }
            if (manual) onResult(problem, message)
        }
    }

    /** Close the dialog; the next scheduled check offers it again. */
    fun later() {
        _offer.value = null
    }

    /** Close the dialog and do not offer this version automatically again. */
    fun skip() {
        _offer.value?.let { Preferences.updateSkippedVersion = it.version }
        _offer.value = null
    }
}
