package com.azzahid.jezail.ui.model

/** The six top-level screens, in navigation-bar order: the order the work goes. Connect (Bridge), look at the phone (Device), prepare the app (Patch), capture what it does (Record), make sense of it (Assistant), then Settings. [label] is the visible and spoken name. */
enum class Destination(val label: String) {
    Bridge("Bridge"),
    Device("Device"),
    Patch("Patch"),
    Record("Record"),
    Assistant("Assistant"),
    Settings("Settings"),
}

/** A small status shown beside the title: what is true right now (root, bridge). [on] distinguishes the lit state from the quiet one. */
data class StatusChip(val text: String, val on: Boolean)
