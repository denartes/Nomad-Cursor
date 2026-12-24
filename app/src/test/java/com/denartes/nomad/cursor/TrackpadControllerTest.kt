package com.denartes.nomad.cursor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackpadControllerTest {
    @Test
    fun relativeMovementExceedsDisplayDimensionsIndefinitelyInBothDirections() {
        fun cumulativeMovement(start: Float, end: Float): Int {
            val controller = TrackpadController()
            var total = 0
            repeat(1_000) { index ->
                val time = index * 2_000L
                controller.down(start, 0f, time)
                total += controller.move(end, 0f).sumOf {
                    assertEquals(PointerAction.Type.RELATIVE_MOVE, it.type)
                    it.deltaX
                }
                controller.up(time + 1_000L)
            }
            return total
        }

        assertTrue(cumulativeMovement(0f, 100f) > 1080)
        assertTrue(cumulativeMovement(100f, 0f) < -1080)
    }

    @Test
    fun relativeMovementPreservesFractionalDeltas() {
        val controller = TrackpadController(pointerSensitivity = 0.25f)
        controller.down(0f, 0f, 0)
        assertTrue(controller.move(9f, 0f).isEmpty())
        assertTrue(controller.move(10f, 0f).isEmpty())
        assertTrue(controller.move(11f, 0f).isEmpty())
        assertEquals(1, controller.move(12f, 0f).single().deltaX)
    }

    @Test
    fun repositioningFingerDoesNotCreateRelativeMovementJump() {
        val controller = TrackpadController()
        controller.down(500f, 300f, 0)
        controller.move(510f, 300f)
        controller.up(100)

        controller.down(2f, 3f, 200)
        assertTrue(controller.move(3f, 3f).isEmpty())
        assertEquals(13, controller.move(23f, 3f).single().deltaX)
    }

    @Test
    fun tapIsDeferredUntilConfirmedAndDoubleTapProducesTwoClicks() {
        val controller = TrackpadController()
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
        val controller = TrackpadController()
        controller.down(20f, 20f, 0)
        assertEquals(PointerAction.Type.DOWN, controller.beginDrag().single().type)
        assertEquals(PointerAction.Type.RELATIVE_MOVE, controller.move(40f, 20f).single().type)
        assertEquals(PointerAction.Type.UP, controller.up(500).single().type)

        controller.down(20f, 20f, 600)
        controller.beginDrag()
        assertEquals(PointerAction.Type.UP, controller.cancel().single().type)
    }

    @Test
    fun twoFingerTapClicksSecondaryAndMovementScrolls() {
        val controller = TrackpadController()
        controller.down(20f, 20f, 0)
        controller.secondFinger(50f, 10)
        assertEquals(MouseButton.SECONDARY, controller.up(100).first().button)

        controller.down(20f, 20f, 200)
        controller.secondFinger(50f, 210)
        assertEquals(PointerAction.Type.SCROLL, controller.twoFingerMove(30f).single().type)
        assertTrue(controller.up(500).isEmpty())
    }
}
