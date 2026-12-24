package dev.piko.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MouseNavigationGesturesTest {

    @Test
    fun `short movement below threshold returns null`() {
        assertNull(resolveMouseGestureDirection(dx = -20f, dy = 0f, thresholdPx = 28f))
        assertNull(resolveMouseGestureDirection(dx = 27f, dy = 0f, thresholdPx = 28f))
    }

    @Test
    fun `clear horizontal and vertical drags resolve expected directions`() {
        assertEquals(MouseGestureDirection.LEFT, resolveMouseGestureDirection(dx = -64f, dy = 8f, thresholdPx = 28f))
        assertEquals(MouseGestureDirection.RIGHT, resolveMouseGestureDirection(dx = 64f, dy = -10f, thresholdPx = 28f))
        assertEquals(MouseGestureDirection.UP, resolveMouseGestureDirection(dx = 6f, dy = -58f, thresholdPx = 28f))
        assertEquals(MouseGestureDirection.DOWN, resolveMouseGestureDirection(dx = -8f, dy = 58f, thresholdPx = 28f))
    }

    @Test
    fun `ambiguous diagonal drag returns null`() {
        assertNull(resolveMouseGestureDirection(dx = 50f, dy = 48f, thresholdPx = 28f))
        assertNull(resolveMouseGestureDirection(dx = -44f, dy = -40f, thresholdPx = 28f))
    }

    @Test
    fun `horizontal trackpad swipe resolves back and forward`() {
        assertNull(resolveHorizontalSwipeDirection(-2.0f))
        assertEquals(MouseGestureDirection.LEFT, resolveHorizontalSwipeDirection(-3.5f))
        assertEquals(MouseGestureDirection.RIGHT, resolveHorizontalSwipeDirection(3.5f))
    }

    @Test
    fun `registry stack prioritizes latest handler and restores previous on unregister`() {
        val registry = MouseGestureRegistry()
        val rootKey = Any()
        val childKey = Any()
        var lastAction = ""

        registry.register(rootKey, MouseGestureHandlers(canBack = { true }, onBack = { lastAction = "root"; true }))
        registry.register(childKey, MouseGestureHandlers(canBack = { true }, onBack = { lastAction = "child"; true }))

        registry.current().dispatch(MouseGestureDirection.LEFT)
        assertEquals("child", lastAction)

        registry.unregister(childKey)
        registry.current().dispatch(MouseGestureDirection.LEFT)
        assertEquals("root", lastAction)
    }
}
