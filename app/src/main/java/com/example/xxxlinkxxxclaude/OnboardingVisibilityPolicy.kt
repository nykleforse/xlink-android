package com.example.p2pcodec2

internal object OnboardingVisibilityPolicy {
    /** Show automatically only for an uncompleted guide with no pre-existing account. */
    fun shouldShowAutomatically(completed: Boolean, hasExistingAccount: Boolean): Boolean =
        !completed && !hasExistingAccount
}
