package com.example.p2pcodec2

import android.content.Context

/** Installation-level onboarding state, intentionally independent from account data. */
internal class OnboardingPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun isCompleted(): Boolean = prefs.getBoolean(KEY_COMPLETED, false)

    fun markCompleted() {
        prefs.edit().putBoolean(KEY_COMPLETED, true).apply()
    }

    private companion object {
        const val NAME = "xlink_onboarding"
        const val KEY_COMPLETED = "completed"
    }
}
