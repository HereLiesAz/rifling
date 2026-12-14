package com.azzahid.jezail.core.data.models

data class ServerUiState(
    val serverStatus: ServerStatus,
    val isRooted: Boolean,
    val isAdbRunning: Boolean,
    val adbVersion: String,
    val adbPort: Int,
    val isAuthEnabled: Boolean = false,
    val isLanExposed: Boolean = false,
    val startOnBoot: Boolean = false,
    val authPin: String = "",
)
