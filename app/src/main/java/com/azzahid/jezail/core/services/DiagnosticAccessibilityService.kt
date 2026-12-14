package com.azzahid.jezail.core.services

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.content.Intent
import kotlinx.coroutines.Job
import com.azzahid.jezail.core.data.models.DiagnosticUiKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Optional, content-free observer of click, scroll and window events in an explicitly
 * selected debug target. Never inspects nodes, text, input, gestures or window contents.
 */
class DiagnosticAccessibilityService : AccessibilityService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val recorder by lazy { DiagnosticRecorder.get(application) }
    private var observation: Job? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        recorder.setAccessibilityConnected(true)
        observation?.cancel()
        observation = scope.launch {
            recorder.session.map { session ->
                session?.takeIf { !it.stopped && it.uiEvents != null }?.packageName
            }.distinctUntilChanged().collect { target ->
                val info = serviceInfo ?: return@collect
                serviceInfo = info.apply {
                    packageNames = arrayOf(target ?: packageName)
                    eventTypes = if (target == null) 0 else
                        AccessibilityEvent.TYPE_VIEW_CLICKED or
                        AccessibilityEvent.TYPE_VIEW_SCROLLED or
                        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.isPassword) return
        val kind = when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED -> DiagnosticUiKind.CLICK
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> DiagnosticUiKind.SCROLL
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> DiagnosticUiKind.WINDOW_TRANSITION
            else -> return
        }
        val target = event.packageName?.toString() ?: return
        recorder.observeUi(target, kind)
    }

    override fun onInterrupt() {
        if (recorder.session.value?.let { !it.stopped && it.uiEvents != null } == true) {
            recorder.stop()
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        observation?.cancel()
        recorder.setAccessibilityConnected(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        recorder.setAccessibilityConnected(false)
        scope.cancel()
        super.onDestroy()
    }
}
