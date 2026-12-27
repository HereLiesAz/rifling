package com.azzahid.jezail.ui.model

/** The six top-level screens, in navigation-bar order. [label] is the visible and spoken name. */
enum class Destination(val label: String) {
    Bridge("Bridge"),
    Record("Record"),
    Patch("Patch"),
    Device("Device"),
    Assistant("Assistant"),
    Settings("Settings"),
}

/** A small status shown beside the title: what is true right now (root, bridge). [on] distinguishes the lit state from the quiet one. */
data class StatusChip(val text: String, val on: Boolean)
