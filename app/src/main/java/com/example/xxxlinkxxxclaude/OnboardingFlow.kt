package com.example.p2pcodec2

/** Small, UI-independent navigation model for the onboarding pages. */
internal class OnboardingFlow(private val pageCount: Int) {
    init {
        require(pageCount > 0)
    }

    var page: Int = 0
        private set

    val isFirst: Boolean get() = page == 0
    val isLast: Boolean get() = page == pageCount - 1

    fun next(): Boolean {
        if (isLast) return false
        page += 1
        return true
    }

    fun back(): Boolean {
        if (isFirst) return false
        page -= 1
        return true
    }
}
