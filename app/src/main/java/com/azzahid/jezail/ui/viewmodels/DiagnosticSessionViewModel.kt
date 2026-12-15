package com.azzahid.jezail.ui.viewmodels

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import com.azzahid.jezail.core.services.DiagnosticRecorder

/** Activity facade; recording and recovery state survive Activity recreation. */
class DiagnosticSessionViewModel(application: Application) : AndroidViewModel(application) {
    private val recorder = DiagnosticRecorder.get(application)
    val apps = recorder.apps
    val session = recorder.session
    val message = recorder.message
    val loading = recorder.loading
    val exporting = recorder.exporting
    val exported = recorder.exported
    val exportFailed = recorder.exportFailed
    val importing = recorder.importing
    val importFailed = recorder.importFailed
    val restoring = recorder.restoring
    val restoreFailed = recorder.restoreFailed
    val saving = recorder.saving
    val checkpointFailed = recorder.checkpointFailed
    val starting = recorder.starting
    val serviceActive = recorder.serviceActive
    val accessibilityConnected = recorder.accessibilityConnected

    val archived = recorder.archived

    fun refresh() = recorder.refresh()
    fun deleteArchived(sessionId: String) = recorder.deleteArchived(sessionId)
    fun setArchiveRetention(text: String): Boolean = recorder.setArchiveRetention(text)
    fun setArchiveMaxAgeDays(text: String): Boolean = recorder.setArchiveMaxAgeDays(text)
    val archiveMaxAgeDays: Int get() = com.azzahid.jezail.core.data.Preferences.archiveMaxAgeDays
    val archiveRetention: Int get() = com.azzahid.jezail.core.data.Preferences.archiveRetentionCount
    fun restoreCheckpoint() = recorder.restoreCheckpoint()
    fun retryCheckpoint() = recorder.retryCheckpoint()
    fun start(packageName: String, captureUi: Boolean = false, captureLogcat: Boolean = false) =
        recorder.start(packageName, captureUi, captureLogcat)
    fun stop() = recorder.stop()
    fun addBookmark(label: String) = recorder.addBookmark(label)
    fun claimProfileBuild(text: String) = recorder.claimProfileBuild(text)
    fun importTrace(uri: Uri) = recorder.importTrace(uri)
    fun importFoldedProfile(uri: Uri) = recorder.importFoldedProfile(uri)
    fun importArtifact(uri: Uri) = recorder.importArtifact(uri)
    fun importInstalledApkSet() = recorder.importInstalledApkSet()
    fun importScenario(uri: Uri) = recorder.importScenario(uri)
    fun importComparison(uri: Uri) = recorder.importComparison(uri)
    fun clearComparison() = recorder.clearComparison()
    fun importMapping(uri: Uri) = recorder.importMapping(uri)
    fun export(uri: Uri) = recorder.export(uri)
}
