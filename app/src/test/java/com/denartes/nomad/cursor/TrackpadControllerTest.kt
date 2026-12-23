package com.denartes.nomad.cursor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackpadControllerTest {
    @Test
    fun movementProducesRelativeHoverAndClampsCursor() {
        val controller = TrackpadController(100, 100)
        controller.down(20f, 20f, 0)
        val movement = controller.move(80f, 20f, 100f, 100f)
        assertEquals(PointerAction.Type.HOVER, movement.single().type)
        assertEquals(99f, controller.cursorX)
        assertTrue(controller.up(100).isEmpty())
    }

    @Test
    fun tapIsDeferredUntilConfirmedAndDoubleTapProducesTwoClicks() {
        val controller = TrackpadController(100, 100)
        controller.down(20f, 20f, 0)
        controller.up(50)
        assertEquals(2, controller.confirmTap().size)

        controller.down(20f, 20f, 100)
        val doubleClick = controller.doubleClick()
        assertEquals(4, doubleClick.size)
        assertTrue(doubleClick.all { it.button == MouseButton.PRIMARY })
    }

    @Test
    fun longPressDragReleasesButtonOnUpAndCancel() {
        val controller = TrackpadController(100, 100)
        controller.down(20f, 20f, 0)
        assertEquals(PointerAction.Type.DOWN, controller.beginDrag().single().type)
        assertEquals(PointerAction.Type.MOVE, controller.move(40f, 20f, 100f, 100f).single().type)
        assertEquals(PointerAction.Type.UP, controller.up(500).single().type)

        controller.down(20f, 20f, 600)
        controller.beginDrag()
        assertEquals(PointerAction.Type.UP, controller.cancel().single().type)
    }

    @Test
    fun twoFingerTapClicksSecondaryAndMovementScrolls() {
        val controller = TrackpadController(100, 100)
        controller.down(20f, 20f, 0)
        controller.secondFinger(50f, 10)
        assertEquals(MouseButton.SECONDARY, controller.up(100).first().button)

        controller.down(20f, 20f, 200)
        controller.secondFinger(50f, 210)
        assertEquals(PointerAction.Type.SCROLL, controller.twoFingerMove(30f).single().type)
        assertTrue(controller.up(500).isEmpty())
    }
}
