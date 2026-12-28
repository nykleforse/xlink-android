package com.example.p2pcodec2

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingFlowTest {
    @Test
    fun startsAtFirstPage_andBackDoesNotMoveBeforeIt() {
        val flow = OnboardingFlow(5)

        assertTrue(flow.isFirst)
        assertFalse(flow.back())
        assertTrue(flow.isFirst)
    }

    @Test
    fun nextAndBackMoveWithinThePages() {
        val flow = OnboardingFlow(3)

        assertTrue(flow.next())
        assertTrue(flow.next())
        assertTrue(flow.isLast)
        assertFalse(flow.next())
        assertTrue(flow.back())
        assertFalse(flow.isLast)
    }
}
