package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteOutboundTransitionTest {
    private val proxy = RouteOutboundLabel(0, "Proxy", 1)
    private val direct = RouteOutboundLabel(-1, "Direct", 2)
    private val block = RouteOutboundLabel(-2, "Block", 3)
    private val motion = RouteOutboundTransition()

    private fun frame(label: RouteOutboundLabel, opacity: Float, scale: Float) {
        val frame = checkNotNull(motion.frame)
        assertEquals(label, frame.label)
        assertEquals(opacity, frame.opacity, .001f)
        assertEquals(scale, frame.scale, .001f)
    }

    private fun at(ms: Number) = motion.advance(ms.toFloat()) { it }

    @Test fun oldTextAndColorExitBeforeNewTextAndColorEnter() {
        assertFalse(motion.bind(7, proxy, animate = true))
        assertTrue(motion.bind(7, direct, animate = true))
        frame(proxy, 1f, 1f)
        at(RouteOutboundTransition.EXIT_MS / 2)
        frame(proxy, .5f, .89f)
        at(RouteOutboundTransition.EXIT_MS)
        frame(direct, 0f, .78f)
        at(RouteOutboundTransition.EXIT_MS + RouteOutboundTransition.ENTER_MS / 2)
        frame(direct, .5f, .89f)
        motion.finish()
        frame(direct, 1f, 1f)
        assertFalse(motion.running)
    }

    @Test fun duplicateBindsDoNotRestartAndRapidExitUsesLatestChoice() {
        motion.bind(7, proxy, animate = true)
        assertFalse(motion.bind(7, proxy.copy(), animate = true))
        assertTrue(motion.bind(7, direct, animate = true))
        at(RouteOutboundTransition.EXIT_MS / 2)
        assertFalse(motion.bind(7, direct.copy(), animate = true))
        assertFalse(motion.bind(7, block, animate = true))
        frame(proxy, .5f, .89f)
        at(RouteOutboundTransition.EXIT_MS)
        frame(block, 0f, .78f)
        assertFalse(motion.bind(7, block.copy(), animate = true))
        assertTrue(motion.running)
        motion.finish()
        frame(block, 1f, 1f)
    }

    @Test fun aChangeDuringEntryExitsFromCurrentOpacityWithoutFlashing() {
        motion.bind(7, proxy, animate = true)
        motion.bind(7, direct, animate = true)
        at(RouteOutboundTransition.EXIT_MS + RouteOutboundTransition.ENTER_MS / 2)
        assertTrue(motion.bind(7, block, animate = true))
        at(0)
        frame(direct, .5f, .89f)
        at(RouteOutboundTransition.EXIT_MS / 2)
        frame(direct, .25f, .835f)
        at(RouteOutboundTransition.EXIT_MS)
        frame(block, 0f, .78f)
    }

    @Test fun recycleAndDifferentRuleBindNeverCarryMotionToAnotherRow() {
        motion.bind(7, proxy, animate = true)
        motion.bind(7, direct, animate = true)
        at(RouteOutboundTransition.EXIT_MS / 2)
        assertFalse(motion.bind(8, block, animate = true))
        at(RouteOutboundTransition.EXIT_MS)
        frame(block, 1f, 1f)
        assertTrue(motion.bind(8, direct, animate = true))
        motion.recycle()
        frame(direct, 1f, 1f)
        assertFalse(motion.bind(8, proxy, animate = true))
        frame(proxy, 1f, 1f)
    }

    @Test fun disabledMotionSettlesEvenIfThereIsAPendingAnimation() {
        motion.bind(7, proxy, animate = true)
        motion.bind(7, direct, animate = true)
        at(RouteOutboundTransition.EXIT_MS / 2)
        assertFalse(motion.bind(7, direct, animate = false))
        frame(direct, 1f, 1f)
        assertFalse(motion.running)
        assertFalse(motion.bind(7, block, animate = false))
        frame(block, 1f, 1f)
    }

    @Test fun differentProfilesWithTheSameNameStillAnimate() {
        val first = RouteOutboundLabel(21, "Node", 4)
        val second = first.copy(outbound = 22)
        motion.bind(7, first, animate = true)
        assertTrue(motion.bind(7, second, animate = true))
        at(RouteOutboundTransition.EXIT_MS)
        frame(second, 0f, .78f)
    }
}
