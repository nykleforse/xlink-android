package com.example.p2pcodec2

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateInstallPolicyTest {
    @Test fun resumeRequiresEveryLiveLifecycleCondition() {
        assertTrue(UpdateInstallPolicy.shouldResumeAfterSettings(
            settingsOpen = true,
            activityResumed = true,
            ownerActive = true,
            continuationActive = true
        ))
        assertFalse(UpdateInstallPolicy.shouldResumeAfterSettings(false, true, true, true))
        assertFalse(UpdateInstallPolicy.shouldResumeAfterSettings(true, false, true, true))
        assertFalse(UpdateInstallPolicy.shouldResumeAfterSettings(true, true, false, true))
        assertFalse(UpdateInstallPolicy.shouldResumeAfterSettings(true, true, true, false))
    }

    @Test fun api23UsesPackageInstallerSession() {
        assertTrue(UpdateInstallPolicy.usePackageInstallerSession(23))
        assertFalse(UpdateInstallPolicy.usePackageInstallerSession(24))
        assertFalse(UpdateInstallPolicy.usePackageInstallerSession(34))
    }
}
