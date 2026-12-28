package com.example.p2pcodec2

internal object UpdateInstallPolicy {
    fun shouldResumeAfterSettings(
        settingsOpen: Boolean,
        activityResumed: Boolean,
        ownerActive: Boolean,
        continuationActive: Boolean
    ): Boolean = settingsOpen && activityResumed && ownerActive && continuationActive

    fun usePackageInstallerSession(sdkInt: Int): Boolean = sdkInt < 24
}
