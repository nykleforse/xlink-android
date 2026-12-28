package com.example.p2pcodec2

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingVisibilityPolicyTest {
    @Test
    fun newInstallWithoutAccount_showsAutomatically() {
        assertTrue(OnboardingVisibilityPolicy.shouldShowAutomatically(false, false))
    }

    @Test
    fun completedGuide_doesNotShowAutomatically() {
        assertFalse(OnboardingVisibilityPolicy.shouldShowAutomatically(true, false))
    }

    @Test
    fun existingAccountOnUpgrade_doesNotShowAutomatically() {
        assertFalse(OnboardingVisibilityPolicy.shouldShowAutomatically(false, true))
    }
}
