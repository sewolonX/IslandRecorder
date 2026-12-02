package com.island.recorder.framework.privileged.core.execution.runtime

data class ScreenShareProtectionSettings(
    val androidDisabled: String?,
    val colorOsEnabled: String?,
    val restoreAndroid: Boolean = false,
    val restoreColorOs: Boolean = false
)
