package com.azzahid.jezail.ui.model

/**
 * One message a screen shows in its notice slot, at the top of that screen. Messages are state, not strings printed at the bottom of a
 * section. [text] must say what happened and, where it can, what to do; [action] is the one thing the user can do about it.
 */
data class UiMessage(
    val kind: Kind,
    val text: String,
    val action: Action? = null,
) {
    enum class Kind {
        /** Something unresolved the user can fix (root missing, permission off). */
        Attention,

        /** Work in progress. */
        Working,

        /** Done. */
        Done,

        /** It failed or was refused. */
        Problem,
    }

    data class Action(val label: String, val onInvoke: () -> Unit)
}
