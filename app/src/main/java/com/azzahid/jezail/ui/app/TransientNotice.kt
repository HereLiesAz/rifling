package com.azzahid.jezail.ui.app

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.azzahid.jezail.ui.model.UiMessage
import kotlinx.coroutines.delay

/**
 * A message that is true for a moment: "Copied", a refused value. A screen's lasting messages come from its state; this one goes on its
 * own after [Entry.millis] and is replaced by the next.
 */
@Stable
class TransientNotice {
    class Entry(val serial: Int, val message: UiMessage, val millis: Long)

    private var serial = 0

    var entry: Entry? by mutableStateOf(null)
        private set

    val message: UiMessage? get() = entry?.message

    fun show(message: UiMessage, millis: Long = if (message.kind == UiMessage.Kind.Problem) PROBLEM_MILLIS else DONE_MILLIS) {
        entry = Entry(++serial, message, millis)
    }

    fun done(text: String) = show(UiMessage(UiMessage.Kind.Done, text))

    fun problem(text: String) = show(UiMessage(UiMessage.Kind.Problem, text))

    internal fun clear(serial: Int) {
        if (entry?.serial == serial) entry = null
    }

    companion object {
        const val DONE_MILLIS = 2_500L
        const val PROBLEM_MILLIS = 6_000L
    }
}

@Composable
fun rememberTransientNotice(): TransientNotice {
    val notice = remember { TransientNotice() }
    val entry = notice.entry
    LaunchedEffect(entry?.serial) {
        if (entry != null) {
            delay(entry.millis)
            notice.clear(entry.serial)
        }
    }
    return notice
}

/** What identifies a message to the shell; the action's lambda is not part of it, so a new lambda alone does not republish. */
private data class MessageKey(val kind: UiMessage.Kind, val text: String, val action: String?)

/**
 * Hand a screen's [message] to the shell's notice slot whenever it changes, and clear the slot when the screen leaves. Keyed on what the
 * user would read, not on the message object, which carries a fresh lambda on every recomposition.
 */
@Composable
fun PublishMessage(message: UiMessage?, onMessage: (UiMessage?) -> Unit) {
    val latest by rememberUpdatedState(message)
    val sink by rememberUpdatedState(onMessage)
    val key = message?.let { MessageKey(it.kind, it.text, it.action?.label) }
    LaunchedEffect(key) { sink(latest) }
    DisposableEffect(Unit) { onDispose { sink(null) } }
}

/**
 * Put [text] on the clipboard and say so in [notice]. [sensitive] asks Android 13 and later to keep the value out of its clipboard
 * preview (the PIN). Copying can be refused by the system; that is reported, not swallowed.
 */
fun copyAndNotify(context: Context, notice: TransientNotice, label: String, text: String, sensitive: Boolean = false) {
    val copied = runCatching {
        val clip = ClipData.newPlainText(label, text)
        if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }
        val manager = context.getSystemService(ClipboardManager::class.java) ?: return@runCatching false
        manager.setPrimaryClip(clip)
        true
    }.getOrDefault(false)
    if (copied) notice.done("Copied: $label.") else notice.problem("Could not copy $label. Android refused access to the clipboard.")
}
